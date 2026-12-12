package soloMapling.ArtificialPlayer.BotChatterSystem;

import com.esotericsoftware.yamlbeans.YamlReader;
import soloMapling.ArtificialPlayer.DialoguePackPaths;
import soloMapling.ArtificialPlayer.DialogueRotation;
import soloMapling.Environment.SoloMaplingLanguageConfig;

import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Loads TownChatterDialogue.yaml: ordered bot-to-bot small-talk exchanges. Unlike the single-line dialogue
// nodes served by BotDialogueHandler (one random line from a node), an exchange is an ORDERED list of
// alternating turns (A,B,A,B...), which is exactly what two-party chatter needs. YAML-first with a
// defensive fail-soft parse (bad edit -> empty list, BotChatter then falls back to its hardcoded exchange),
// same pattern as TownPresenceConfig. Our own creation (not a GreenCat extraction).
//
// Two scene sections share the file, published as ONE snapshot (a single volatile Pack, like
// BotMessages) so a first read parses the file once, not once per section:
//   exchanges: town small-talk — BotChatter's participants (SocialBot / TownWandererBot) run these on
//              ordinary town maps. Must stay town-agnostic (no vehicle nouns), see TownChatterSceneTest.
//   vehicle:   crossing small-talk — played only while a participant is aboard a vehicle map (see
//              BotChatter.pickExchange + GCTransit.isVehicleMap). Kept agnostic to the specific ride:
//              one pool serves boats, trains, planes, subways, the genie carpet and the elevator, so a
//              line must not name a vehicle/its crew/scene (a boat line must not play in a subway).
public final class TownChatterLines {

    private TownChatterLines() {
    }

    private static final String YAML_FILE = "TownChatterDialogue.yaml";
    private static final String TOWN_KEY = "exchanges";
    private static final String VEHICLE_KEY = "vehicle";

    private record Pack(String language, List<List<String>> town, List<List<String>> vehicle,
                        DialogueRotation<List<String>> townRotation, DialogueRotation<List<String>> vehicleRotation) {
        Pack(String language, List<List<String>> town, List<List<String>> vehicle) {
            this(language, town, vehicle, new DialogueRotation<>(town), new DialogueRotation<>(vehicle));
        }
    }

    private static volatile Pack pack;

    // Town exchanges (≥ 2 turns each). Empty list on any parse/IO failure.
    public static List<List<String>> exchanges() {
        return pack().town();
    }

    // Vehicle-aboard exchanges (≥ 2 turns each). Empty list when the file has no vehicle section.
    public static List<List<String>> vehicleExchanges() {
        return pack().vehicle();
    }

    // Force a re-read from disk (used by the live-tuning !env chatter command so edits apply without a restart).
    public static synchronized List<List<String>> reload() {
        Pack parsed = parse(SoloMaplingLanguageConfig.languageTag());
        pack = parsed;
        return parsed.town();
    }

    // A random town exchange (>= 2 turns), or null if none are loaded.
    public static List<String> randomExchange() {
        return pack().townRotation().next();
    }

    // A random vehicle-aboard exchange (>= 2 turns), or null if none are loaded.
    public static List<String> randomVehicleExchange() {
        return pack().vehicleRotation().next();
    }

    private static Pack pack() {
        String language = SoloMaplingLanguageConfig.languageTag();
        Pack current = pack;
        if (current != null && current.language().equals(language)) {
            return current;
        }
        synchronized (TownChatterLines.class) {
            if (pack == null || !pack.language().equals(language)) {
                pack = parse(language);
            }
            return pack;
        }
    }

    @SuppressWarnings("unchecked")
    private static Pack parse(String language) {
        Set<List<String>> town = new LinkedHashSet<>();
        Set<List<String>> vehicle = new LinkedHashSet<>();
        try (Reader fileReader = DialoguePackPaths.openDialogueReader(YAML_FILE)) {
            YamlReader reader = new YamlReader(fileReader);
            Map<String, Object> root = (Map<String, Object>) reader.read();
            if (root != null) {
                parseSection(root.get(TOWN_KEY), town);
                parseSection(root.get(VEHICLE_KEY), vehicle);
            }
        } catch (Exception e) {
            System.out.println("[TownChatterLines] failed to load " + YAML_FILE + ": " + e.getMessage());
        }
        return new Pack(language, List.copyOf(town), List.copyOf(vehicle));
    }

    // Reject a broken exchange as a whole: dropping one turn would switch who asks and answers.
    private static void parseSection(Object node, Set<List<String>> out) {
        if (!(node instanceof List<?> list)) {
            return;
        }
        for (Object ex : list) {
            if (!(ex instanceof List<?> turns) || turns.size() < 2) {
                continue;
            }
            List<String> lines = new ArrayList<>(turns.size());
            for (Object turn : turns) {
                if (!(turn instanceof String text) || text.isBlank()) {
                    break;
                }
                lines.add(text.strip());
            }
            if (lines.size() == turns.size()) {
                out.add(List.copyOf(lines));
            }
        }
    }
}
