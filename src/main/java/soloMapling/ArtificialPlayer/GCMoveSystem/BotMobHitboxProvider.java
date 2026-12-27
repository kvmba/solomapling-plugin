package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.gms.provider.wz.WZFiles;
import org.gms.server.life.Monster;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static soloMapling.ArtificialPlayer.GCMoveSystem.BotWzXml.findNamedChild;
import static soloMapling.ArtificialPlayer.GCMoveSystem.BotWzXml.getIntAttribute;
import static soloMapling.ArtificialPlayer.GCMoveSystem.BotWzXml.getIntValue;

// Read body and attack geometry together, once per WZ monster template.
// Extracted from GreenCatMS and converted from a getInstance() singleton to all-static. Credit: NutNNut.
final class BotMobHitboxProvider {
    private static final Logger log = LoggerFactory.getLogger(BotMobHitboxProvider.class);

    private record Model(Rectangle body, Attack[] attacks) {}
    private static final Model MISSING = new Model(null, new Attack[0]);

    record Attack(int delayMs, boolean magic, int power, int left, int top, int right, int bottom, int radius) {
        // WZ attack ranges face left. Test the bot's vertical body segment at impact.
        boolean hits(int x, int y, int height, boolean facingLeft) {
            if (!facingLeft) x = -x;
            if (radius > 0) {
                int dx = x - left;
                int dy = Math.clamp(top, y - height, y) - top;
                return (long) dx * dx + (long) dy * dy <= (long) radius * radius;
            }
            return x >= left && x <= right && y >= top && y - height <= bottom;
        }

        int attackPower(Monster mob) {
            if (power > 0) return power;
            return magic ? mob.getStats().getMADamage() : mob.getPADamage();
        }
    }

    // Body-pose frame groups only. Attack/hit frames can embed weapon-swing extents that would
    // inflate the body rect; flying mobs expose fly/0 instead of stand/0.
    private static final String[] FRAME_GROUP_FALLBACK = {"stand", "move", "fly"};

    private static final Map<Integer, Model> models = new ConcurrentHashMap<>();
    // The WZ mob root, resolved once per process. WZ files are immutable while the server runs
    // (no runtime add/remove), and WZFiles.getFile() reads a Spring-bound config property that is
    // only set at startup, so this value cannot change under us. Resolving it is expensive -
    // a Spring getBean(), two Path.of allocations and a Files.exists() stat syscall (measured
    // ~1.9us) - and getMobBounds() used to pay that on EVERY call, i.e. per candidate mob per
    // contact tick. Resolved lazily under MOB_ROOT_LOCK, which is never held across a
    // models update.
    private static volatile Path mobRoot = null;
    /** Guards {@link #mobRoot} only; never held while a mapping function runs. */
    private static final Object MOB_ROOT_LOCK = new Object();

    private BotMobHitboxProvider() {
    }

    static Rectangle getMobBounds(Monster mob) {
        if (mob == null) {
            return null;
        }

        return getMobBounds(mob.getId(), mob.getPosition(), mob.isFacingLeft());
    }

    static Rectangle getMobBounds(int mobId, Point position, boolean facingLeft) {
        Rectangle bounds = model(mobId).body();
        return bounds == null ? null : calculateWorldBounds(bounds, position, facingLeft);
    }

    static Attack attack(int mobId, int index) {
        Attack[] attacks = model(mobId).attacks();
        return index < attacks.length ? attacks[index] : null;
    }

    private static Model model(int mobId) {
        mobRoot();
        return models.computeIfAbsent(mobId, BotMobHitboxProvider::loadModel);
    }

    /**
     * The WZ mob root, resolved once per process (see the field note).
     *
     * <p>Called before {@code models.computeIfAbsent} on purpose: the mapping function
     * ({@code loadModel}) reads this too, and ConcurrentHashMap forbids re-entering its own
     * update path from a mapping function. Resolving first keeps the two locks disjoint.
     */
    private static Path mobRoot() {
        Path root = mobRoot;
        if (root != null) {
            return root;
        }
        synchronized (MOB_ROOT_LOCK) {
            if (mobRoot == null) {
                mobRoot = WZFiles.MOB.getFile();
            }
            return mobRoot;
        }
    }

    private static Model loadModel(int mobId) {
        Path mobFile = resolveMobFile(mobId);
        if (mobFile == null) {
            log.debug("Bot mob hitbox: no WZ file for mob {} - caching miss", mobId);
            return MISSING;
        }

        Document document = parseXmlDocument(mobFile);
        if (document == null) {
            return MISSING;
        }

        Element root = document.getDocumentElement();
        Element linked = resolveLinkedRoot(root);
        var attacks = new ArrayList<Attack>();
        for (int n = 1; ; n++) {
            String name = "attack" + n;
            Element action = findNamedChild(root, name);
            if (action == null && linked != root) action = findNamedChild(linked, name);
            if (action == null) break;
            attacks.add(readAttack(findNamedChild(action, "info")));
        }
        return new Model(loadFrameBounds(linked), attacks.toArray(Attack[]::new));
    }

    private static Attack readAttack(Element info) {
        Element range = findNamedChild(info, "range");
        int delay = getIntValue(findNamedChild(info, "attackAfter"), 0);
        boolean magic = getIntValue(findNamedChild(info, "magic"), 0) != 0;
        int power = getIntValue(findNamedChild(info, magic ? "MADamage" : "PADamage"), 0);
        Rectangle box = toBounds(findNamedChild(range, "lt"), findNamedChild(range, "rb"));
        if (box != null) {
            return new Attack(delay, magic, power, box.x, box.y, box.x + box.width, box.y + box.height, 0);
        }
        Element center = findNamedChild(range, "sp");
        int radius = getIntValue(findNamedChild(range, "r"), 0);
        if (center == null || radius <= 0) return null;
        return new Attack(delay, magic, power, getIntAttribute(center, "x", 0),
                getIntAttribute(center, "y", 0), 0, 0, radius);
    }

    private static Rectangle loadFrameBounds(Element linkedRoot) {
        for (String frameGroup : FRAME_GROUP_FALLBACK) {
            Element group = findNamedChild(linkedRoot, frameGroup);
            if (group == null) {
                continue;
            }
            Element frame = findNamedChild(group, "0");
            if (frame == null) {
                continue;
            }
            Rectangle bounds = toBounds(findNamedChild(frame, "lt"), findNamedChild(frame, "rb"));
            if (bounds != null) {
                return bounds;
            }
        }
        return null;
    }

    private static Element resolveLinkedRoot(Element root) {
        Element info = findNamedChild(root, "info");
        int linkedMobId = getIntValue(findNamedChild(info, "link"), 0);
        if (linkedMobId <= 0) {
            return root;
        }

        Path linkedFile = resolveMobFile(linkedMobId);
        if (linkedFile == null) {
            return root;
        }

        Document linkedDocument = parseXmlDocument(linkedFile);
        return linkedDocument != null ? linkedDocument.getDocumentElement() : root;
    }

    private static Path resolveMobFile(int mobId) {
        String fileName = String.format("%07d.img.xml", mobId);
        Path preferred = mobRoot().resolve(fileName);
        if (Files.isRegularFile(preferred)) {
            return preferred;
        }

        // Localized WZ directories are intentionally sparse overlays. WZFiles.getFile()
        // selects the overlay directory when it exists, so assets absent from that overlay
        // must fall back to the complete base WZ rather than becoming unresolvable.
        Path base = WZFiles.MOB.getBaseFile().resolve(fileName);
        return Files.isRegularFile(base) ? base : null;
    }

    private static Rectangle calculateWorldBounds(Rectangle modelBounds, Point origin, boolean facingLeft) {
        int left = modelBounds.x;
        int right = modelBounds.x + modelBounds.width;
        if (facingLeft) {
            int originalLeft = left;
            left = -right;
            right = -originalLeft;
        }

        return new Rectangle(origin.x + left, origin.y + modelBounds.y, right - left, modelBounds.height);
    }

    private static Rectangle toBounds(Element lt, Element rb) {
        if (lt == null || rb == null) {
            return null;
        }

        int left = Math.min(getIntAttribute(lt, "x", 0), getIntAttribute(rb, "x", 0));
        int right = Math.max(getIntAttribute(lt, "x", 0), getIntAttribute(rb, "x", 0));
        int top = Math.min(getIntAttribute(lt, "y", 0), getIntAttribute(rb, "y", 0));
        int bottom = Math.max(getIntAttribute(lt, "y", 0), getIntAttribute(rb, "y", 0));
        if (left >= right || top >= bottom) {
            return null;
        }

        return new Rectangle(left, top, right - left, bottom - top);
    }

    private static Document parseXmlDocument(Path path) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(path.toFile());
        } catch (ParserConfigurationException | SAXException | IOException e) {
            log.warn("Failed to load bot mob hitbox data from {}", path, e);
            return null;
        }
    }

}
