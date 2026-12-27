package soloMapling.ArtificialPlayer.BotBuffRequestSystem;

import org.gms.client.Character;
import org.gms.constants.skills.Assassin;
import org.gms.constants.skills.Bandit;
import org.gms.constants.skills.Bishop;
import org.gms.constants.skills.Bowmaster;
import org.gms.constants.skills.Buccaneer;
import org.gms.constants.skills.Cleric;
import org.gms.constants.skills.Corsair;
import org.gms.constants.skills.DarkKnight;
import org.gms.constants.skills.FPArchMage;
import org.gms.constants.skills.FPWizard;
import org.gms.constants.skills.Fighter;
import org.gms.constants.skills.Hero;
import org.gms.constants.skills.ILArchMage;
import org.gms.constants.skills.ILWizard;
import org.gms.constants.skills.Marksman;
import org.gms.constants.skills.NightLord;
import org.gms.constants.skills.Paladin;
import org.gms.constants.skills.Priest;
import org.gms.constants.skills.Shadower;
import org.gms.constants.skills.Spearman;
import org.gms.net.server.Server;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.net.server.world.World;
import org.gms.server.maps.MapleMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffConfig;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffEffects;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.GCMoveSystem.LodCounts;
import soloMapling.Environment.SoloMaplingLanguageConfig;
import soloMapling.server.ExecutorServiceManager;
import soloMapling.server.MethodScheduler;

import java.awt.Point;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;

/**
 * Bots periodically offer support buffs to nearby party members that are missing them.
 * When a real player says "buff", "加buff", "+++" or similar, every
 * nearby bot that is in the player's party and has usable support buffs reacts - after a short
 * delay it faces the player, emotes, maybe says a line, and hands over a version of
 * <b>every support buff its job owns</b>, each at the skill's natural WZ duration (a Bishop gives
 * Maple Warrior + Holy Symbol + Bless, a Spearman gives Hyper Body + Iron Will, ...). The bot is a
 * puppet here: it never reads chat, this handler drives it, so it just looks like the bot reacting
 * to you.
 *
 * <p>Only party members respond - a stranger bot ignores the request. Named requests ("hs", "mw")
 * are intentionally not supported: the ask is always "give me everything you've got".
 */
public final class BotBuffRequestHandler {

    private static final Logger log = LoggerFactory.getLogger(BotBuffRequestHandler.class);

    private BotBuffRequestHandler() {}

    // ---- tunables ----
    private static final long AUTO_CHECK_SECONDS = 5;
    private static final int PROXIMITY_X = 300;          // "nearby" horizontal reach (px)
    private static final int PROXIMITY_Y = 200;          // vertical reach (px)
    private static final long COOLDOWN_MIN_MS = 30_000;  // per-bot cooldown floor
    private static final long COOLDOWN_MAX_MS = 60_000;  // per-bot cooldown ceiling
    private static final long MIN_DELAY_MS = 3_000;      // reaction delay window (realness)
    private static final long MAX_DELAY_MS = 5_000;
    private static final double SPEAK_CHANCE = 0.85;     // otherwise the bot just grants in silence
    private static final int[] REACT_EMOTES = {1, 2, 5, 6};

    // Generic "give me a buff" triggers. ASCII tokens are matched whole ("buff", "buffs"); a token
    // that is a run of '+' / '＋' and nothing else ("+", "++", "＋＋＋"), or that run followed by a
    // "buff" word ("+buff", "++buffs"), also fires; the CJK phrases are matched as substrings so
    // "给我加buff" / "加个buff" still work.
    private static final Set<String> GENERIC_TOKENS = Set.of("buff", "buffs", "加buff");
    private static final String[] GENERIC_PHRASES = {
            "加buff", "加个buff", "加個buff", "上buff", "上个buff", "来个buff", "来個buff",
            "给个buff", "給個buff", "buff一下", "加一个buff"
    };

    // botId -> epoch ms the bot may buff again. Per-bot; covers all buffs and all players.
    private static final Map<Integer, Long> cooldownUntil = new ConcurrentHashMap<>();
    private static volatile long autoBuffGeneration;
    private static ScheduledFuture<?> autoBuffTask;
    private static Future<?> autoBuffWorker;

    /** A grantable support buff and the per-branch skill ids that count as "this buff". */
    private record BuffConcept(int[] skillIds) {
        boolean isAppliedTo(Character player) {
            for (int skillId : skillIds) {
                if (player.hasBuffFromSourceid(skillId)) return true;
            }
            return false;
        }
    }

    // Every support buff a bot may hand over, best first. A generic request grants ALL of these
    // that the bot's job actually owns (not just the first). Self-only buffs a kit also contains
    // (Dragon Blood, Shadow Partner, Berserk, boosters, ...) are deliberately absent - they can't
    // be given to another player.
    private static final List<BuffConcept> SUPPORT_BUFFS = new ArrayList<>();

    static {
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{
                Hero.MAPLE_WARRIOR, Paladin.MAPLE_WARRIOR, DarkKnight.MAPLE_WARRIOR,
                FPArchMage.MAPLE_WARRIOR, ILArchMage.MAPLE_WARRIOR, Bishop.MAPLE_WARRIOR,
                Bowmaster.MAPLE_WARRIOR, Marksman.MAPLE_WARRIOR, NightLord.MAPLE_WARRIOR, Shadower.MAPLE_WARRIOR,
                Buccaneer.MAPLE_WARRIOR, Corsair.MAPLE_WARRIOR}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{Bowmaster.SHARP_EYES, Marksman.SHARP_EYES}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{Buccaneer.SPEED_INFUSION}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{Priest.HOLY_SYMBOL}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{Spearman.HYPER_BODY}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{Fighter.RAGE}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{Cleric.BLESS}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{Assassin.HASTE, Bandit.HASTE}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{FPWizard.MEDITATION, ILWizard.MEDITATION}));
        SUPPORT_BUFFS.add(new BuffConcept(new int[]{Spearman.IRON_WILL}));
    }

    /** A concrete buff a specific bot will cast, identified by its resolved skill id. */
    private record Grant(int skillId, BuffConcept concept) {}

    public static synchronized void startAutoBuffs() {
        if (autoBuffTask == null) {
            long generation = autoBuffGeneration;
            autoBuffTask = ExecutorServiceManager.getScheduledExecutorService().scheduleWithFixedDelay(
                    () -> scheduleAutoBuffSweep(generation), AUTO_CHECK_SECONDS, AUTO_CHECK_SECONDS, TimeUnit.SECONDS);
        }
    }

    public static synchronized void stopAutoBuffs() {
        if (autoBuffTask != null) {
            autoBuffGeneration++;
            autoBuffTask.cancel(false);
            autoBuffTask = null;
        }
    }

    private static synchronized void scheduleAutoBuffSweep(long generation) {
        // Keep potentially blocking host calls off the shared timer. Skip ticks while the worker is busy.
        if (generation == autoBuffGeneration && (autoBuffWorker == null || autoBuffWorker.isDone())) {
            autoBuffWorker = ExecutorServiceManager.getVirtualThreadExecutorService()
                    .submit(() -> buffOnlineParties(() -> generation == autoBuffGeneration));
        }
    }

    private static void buffOnlineParties(BooleanSupplier active) {
        if (!active.getAsBoolean()) return;
        try {
            long now = System.currentTimeMillis();
            var isBot = BotHelpers.botClassifierSnapshot();
            List<Character> players = LodCounts.observedPlayers();
            if (players != null) {
                buffParties(players, now, isBot, active);
            } else {
                // Manually spawned bots can have no movement observer running.
                for (World world : Server.getInstance().getWorlds()) {
                    if (!active.getAsBoolean()) return;
                    buffParties(world.getPlayerStorage().getAllCharacters(), now, isBot, active);
                }
            }
        } catch (RuntimeException e) {
            log.warn("Failed to check automatic bot party buffs", e);
        }
    }

    private static void buffParties(Iterable<Character> players, long now, IntPredicate isBot, BooleanSupplier active) {
        // Party IDs are local to a world. The observer scan can contain players from different worlds.
        Set<Party> checkedParties = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Character player : players) {
            if (!active.getAsBoolean()) return;
            if (isBot.test(player.getId()) || !player.isLoggedInWorld()) continue;
            Party party = player.getParty();
            if (party == null || !checkedParties.add(party)) continue;

            for (PartyCharacter member : party.getMembers()) {
                Character bot = member.getPlayer();
                if (bot == null || !isBot.test(member.getId())) continue;
                try {
                    tryAutoBuff(bot, party, now, isBot, active);
                } catch (RuntimeException e) {
                    log.warn("Failed to cast automatic party buffs for bot {}", member.getId(), e);
                }
            }
        }
    }

    static void tryAutoBuff(Character bot, Party party, long now, IntPredicate isBot, BooleanSupplier active) {
        int botId = bot.getId();
        if (!active.getAsBoolean() || isCoolingDown(botId, now) || bot.getParty() != party) return;

        BotSM behavior = CharacterStorage.getBotById(botId);
        if (!canAutoCast(behavior)) return;

        MapleMap map = bot.getMap();
        if (map == null || !bot.isAlive() || map.getMapObject(botId) != bot) return;

        Point pos = bot.getPosition();
        List<Character> teammates = new ArrayList<>();
        for (PartyCharacter member : party.getMembers()) {
            int id = member.getId();
            if (!isBot.test(id) && map.getMapObject(id) instanceof Character player
                    && player.isLoggedInWorld() && !player.isChangingMaps() && isNearbyTeammate(player, map, party, pos)) {
                teammates.add(player);
            }
        }
        if (teammates.isEmpty()) return;

        List<Grant> grants = grantsFor(bot);
        if (grants.isEmpty()) return;
        long claim = 0;
        boolean cast = false;
        List<Character> targets = new ArrayList<>(teammates.size());
        for (Grant grant : grants) {
            if (!active.getAsBoolean()) break;
            targets.clear();
            for (Character player : teammates) {
                if (!grant.concept().isAppliedTo(player)) {
                    targets.add(player);
                }
            }
            if (targets.isEmpty() || BotBuffEffects.durationOf(grant.skillId()) <= 0) continue;
            if (!active.getAsBoolean() || !canAutoCast(behavior) || !isCasterPresent(bot, map, party)) break;
            if (claim == 0) {
                claim = claimCooldown(botId, now);
                if (claim == 0) return;
            }
            cast |= BotBuffEffects.givePartySupportBuff(bot, grant.skillId(), targets, player ->
                    active.getAsBoolean() && !grant.concept().isAppliedTo(player)
                            && isCasterPresent(bot, map, party)
                            && map.getMapObject(player.getId()) == player
                            && isNearbyTeammate(player, map, party, bot.getPosition())
                            && player.isLoggedInWorld() && !player.isChangingMaps()
                            && canAutoCast(behavior) && active.getAsBoolean());
        }
        if (!cast && claim != 0) cooldownUntil.remove(botId, claim);
    }

    private static boolean canAutoCast(BotSM behavior) {
        return behavior == null || (behavior.getRunning() && behavior.getState() != BotSM.BotState.TRADING
                && !behavior.status().blocksSkills());
    }

    private static boolean isCasterPresent(Character bot, MapleMap map, Party party) {
        return bot.getMap() == map && bot.getParty() == party && bot.isAlive() && map.getMapObject(bot.getId()) == bot;
    }

    /**
     * Inspect a real player's chat line; if it's a buff request, schedule every nearby party-member
     * bot that can serve it to grant it. No-op for anything that isn't a request. Cheap and safe to
     * call on every general-chat message.
     */
    public static void tryHandle(Character player, String message) {
        if (player == null || BotHelpers.isBot(player)) {
            return; // real players only - bot chat must never feed this
        }
        if (message == null || message.isBlank()) {
            return;
        }
        if (!isBuffRequest(message.trim().toLowerCase())) {
            return;
        }

        // Snapshot where the player asked from - the bot search is anchored here.
        MapleMap map = player.getMap();
        Point pos = player.getPosition();
        if (map == null || pos == null) {
            return;
        }

        for (Character bot : findEligibleBots(map, pos, player)) {
            long delay = ThreadLocalRandom.current().nextLong(MIN_DELAY_MS, MAX_DELAY_MS + 1);
            MethodScheduler.runAfterDelay(() -> grant(bot, player), delay);
        }
    }

    /** A line is a buff request if it carries a generic "buff" word or a plus token ("+", "+++", "+buff"). */
    static boolean isBuffRequest(String message) {
        String[] tokens = message.split("\\s+");
        for (String token : tokens) {
            if (GENERIC_TOKENS.contains(token) || isPlusToken(token)) {
                return true;
            }
        }
        for (String phrase : GENERIC_PHRASES) {
            if (message.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True for a token that starts with a run of '+' / '＋' and is then either bare (any count, so
     * "+", "++", "＋＋＋") or a "buff" word ("+buff", "++buffs", "＋加buff").
     */
    private static boolean isPlusToken(String token) {
        int i = 0;
        while (i < token.length() && (token.charAt(i) == '+' || token.charAt(i) == '＋')) {
            i++;
        }
        if (i == 0) {
            return false; // no leading plus
        }
        String rest = token.substring(i);
        return rest.isEmpty() || rest.equals("buff") || rest.equals("buffs") || rest.equals("加buff");
    }

    private static List<Character> findEligibleBots(MapleMap map, Point pos, Character player) {
        long now = System.currentTimeMillis();
        Party party = player.getParty();
        List<Character> result = new ArrayList<>();
        if (party == null) {
            return result; // must be in a party - nobody's a teammate, nobody answers
        }

        for (PartyCharacter member : party.getMembers()) {
            int id = member.getId();
            if (!BotHelpers.isBot(id) || isCoolingDown(id, now)
                    || !(map.getMapObject(id) instanceof Character chr) || !isNearbyTeammate(chr, map, party, pos)) {
                continue;
            }
            BotSM bot = CharacterStorage.getBotById(id);
            if (bot != null && bot.getState() == BotSM.BotState.TRADING) {
                continue; // trading is the only "busy" - attacking / OPQ / idle are all fine
            }
            if (grantsFor(chr).isEmpty()) {
                continue; // job has no support buff to give
            }
            result.add(chr);
        }
        return result;
    }

    private static boolean isNearbyTeammate(Character chr, MapleMap map, Party party, Point origin) {
        if (chr.getMap() != map || chr.getParty() != party || !chr.isAlive()) return false;
        Point pos = chr.getPosition();
        return pos != null && Math.abs(pos.x - origin.x) <= PROXIMITY_X && Math.abs(pos.y - origin.y) <= PROXIMITY_Y;
    }

    /** Every unlocked support buff this bot may cast, in priority order. */
    private static List<Grant> grantsFor(Character bot) {
        List<Integer> kit = BotBuffConfig.buffsFor(bot.getJob(), bot.getLevel());
        List<Grant> grants = new ArrayList<>();
        for (BuffConcept concept : SUPPORT_BUFFS) {
            for (int id : concept.skillIds()) {
                if (kit.contains(id)) {
                    grants.add(new Grant(id, concept));
                    break;
                }
            }
        }
        return grants;
    }

    private static boolean isCoolingDown(int botId, long now) {
        Long until = cooldownUntil.get(botId);
        return until != null && now < until;
    }

    // Reserve the batch before casting. Release only our own deadline if no cast was accepted.
    private static long claimCooldown(int botId, long now) {
        synchronized (cooldownUntil) {
            if (isCoolingDown(botId, now)) return 0;
            long until = now + ThreadLocalRandom.current().nextLong(COOLDOWN_MIN_MS, COOLDOWN_MAX_MS + 1);
            cooldownUntil.put(botId, until);
            return until;
        }
    }

    private static void grant(Character chr, Character player) {
        MapleMap map = player.getMap();
        Party party = player.getParty();
        Point pos = player.getPosition();
        if (map == null || party == null || pos == null || !player.isAlive() || !player.isLoggedInWorld()
                || map.getMapObject(player.getId()) != player || map.getMapObject(chr.getId()) != chr
                || !isNearbyTeammate(chr, map, party, pos)) return;

        BotSM bot = CharacterStorage.getBotById(chr.getId());
        if (bot != null && bot.getState() == BotSM.BotState.TRADING) return;

        List<Grant> grants = grantsFor(chr);
        if (grants.isEmpty()) return;
        long claim = claimCooldown(chr.getId(), System.currentTimeMillis());
        if (claim == 0) return;

        MovementCommands.botFaceTowardsPoint(chr, pos);
        SocialCommands.BotEmote(chr, REACT_EMOTES[ThreadLocalRandom.current().nextInt(REACT_EMOTES.length)]);
        // Not every grant gets a line - sometimes the bot just does it, which reads as natural.
        if (ThreadLocalRandom.current().nextDouble() < SPEAK_CHANCE) {
            SocialCommands.BotFullChat(chr, reactLine());
        }
        List<Character> targets = List.of(player);
        boolean cast = false;
        for (Grant grant : grants) {
            int durationMs = BotBuffEffects.durationOf(grant.skillId(), chr);
            if (durationMs > 0) {
                cast |= BotBuffEffects.giveExtendedBuff(chr, grant.skillId(), targets, durationMs);
            }
        }
        if (!cast) cooldownUntil.remove(chr.getId(), claim);
    }

    // Reply pools. The generic "got it" lines are deliberately buff-agnostic, so the whole bundle
    // reads naturally; Chinese and English each carry 24 (>= the 20 asked for).
    private static final String[] REACT_LINES_ZH = {
            "好了！", "没问题~", "搞定！", "来嘞~", "给你加好了", "拿去用吧",
            "收到！", "这就安排~", "好了，收好", "buff来咯", "加好了，冲吧", "嗯，给你了",
            "行，拿好~", "有了！", "妥了", "拿去吧，加油", "好嘞~", "给你满上",
            "OK，加好了", "搞定，走起", "拿好了哈", "已加，注意时间", "来，加好了", "给你挂上了",
            "看下右上角，有了吧", "补好啦，开刷", "赶上了没？", "加上了，别跑太快哈", "给你续了下", "有啦，去吧",
            "趁热多刷两波", "这下舒服了吧", "蹭到了没", "齐活，走你", "刚给你补上", "好了，祝爆好东西",
            "看见图标没？", "加过啦，放心冲", "顺手给你也补了", "趁状态还在快去练", "这波应该吃到了", "好了哈，练级愉快",
            "看下状态栏", "加完咯，我也去练了", "没蹭到再喊我", "这就有了嘿嘿", "补了一手，走吧", "吃到没兄弟"
    };

    private static final String[] REACT_LINES_EN = {
            "Done!", "No problem~", "All set!", "There you go~", "Here you go!", "Got it!",
            "Sure thing~", "All yours!", "Consider it done!", "Buffed up!", "Enjoy!", "That's you sorted~",
            "Ready to go!", "All done~", "Here's a little something", "Take it~", "You're good to go!",
            "Done and dusted", "Popped it on~", "Happy grinding!", "There we are~", "You got it!",
            "Sorted!", "Have at it!",
            "did you get it?", "check top right", "fresh buff for ya", "go get that level",
            "got you too", "that reach you?", "topped you up", "should be on now",
            "go make it count", "there, try that", "good for another round", "hope it helps!",
            "buff's up, gl", "caught you just in time", "go grind while it's fresh", "got the icon?",
            "one for you too", "lemme know if it missed", "you're covered", "ok go go",
            "back to grinding we go", "that should do it", "check your buffs real quick", "go get those drops"
    };

    private static String reactLine() {
        String[] pool = SoloMaplingLanguageConfig.isChinese() ? REACT_LINES_ZH : REACT_LINES_EN;
        return pool[ThreadLocalRandom.current().nextInt(pool.length)];
    }

    /** Drop a despawned bot's cooldown entry so the map doesn't grow unbounded. */
    public static void clearBot(int botId) {
        cooldownUntil.remove(botId);
    }
}
