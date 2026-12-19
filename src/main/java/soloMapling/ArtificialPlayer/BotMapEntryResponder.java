package soloMapling.ArtificialPlayer;

import org.gms.client.Character;
import org.gms.server.maps.MapleMap;
import org.gms.util.PacketCreator;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffEffects;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQBot;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.server.BotTiming;
import soloMapling.server.ExecutorServiceManager;
import soloMapling.server.EventMessageSystem.EventBus;
import soloMapling.server.EventMessageSystem.EventSubscriber;
import soloMapling.server.EventMessageSystem.EventType;
import soloMapling.server.EventMessageSystem.GameEvent;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

import static soloMapling.ArtificialPlayer.BotHelpers.isBot;

// Makes bots feel instantly alive when a real player and a bot come to share a map. Two directions,
// one nudge:
//   A) a player enters a map that has bots - onEvent(MAP_ENTERED): mark the map observed now (instant
//      FULL movement/combat for the GC LOD) and nudge every running bot on it to re-evaluate promptly
//      instead of on its slow 2-6s/10s wheel.
//   B) a bot enters a map a real player is already on - onBotArrivedObserved(): nudge just the arriving
//      bot. Its movement is already made instant in GCMovementDriver.onMapChange; this wakes its macro
//      brain too.
// Reuses the already-published MAP_ENTERED event - no base Cosmic file is touched.
public final class BotMapEntryResponder implements EventSubscriber {

    private static final BotMapEntryResponder INSTANCE = new BotMapEntryResponder();
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    // Stagger window: each nudged bot's next tick fires somewhere in here, so bots don't all react on
    // the same frame (organic, and spreads the reschedule cost across the burst).
    private static final long NUDGE_MIN_MS = 150;
    private static final long NUDGE_MAX_MS = 700;

    private BotMapEntryResponder() {
    }

    // Subscribe once at startup (idempotent). Called from EnvironmentManager.environmentLoadStartup.
    public static void register() {
        if (REGISTERED.compareAndSet(false, true)) {
            EventBus.getInstance().subscribe(EventType.MAP_ENTERED, INSTANCE);
        }
    }

    @Override
    public boolean matchesFilter(GameEvent event) {
        return event != null && event.getType() == EventType.MAP_ENTERED;
    }

    // Direction A. Runs synchronously on the player's map-change thread (EventBus.publish has no
    // try/catch and does no offloading), so keep it cheap: do the O(1) observe inline, hand the bot
    // sweep to a virtual thread, and swallow everything - an uncaught throw here would break the
    // player's map entry.
    @Override
    public void onEvent(GameEvent event) {
        try {
            MapleMap map = event.getMap();
            if (map == null) {
                return;
            }
            GCMovement.markObservedNow(map); // instant FULL for this map instance
            ExecutorServiceManager.runAsync(() -> nudgeBotsOnMap(map, event.getMapleCharacter()));
        } catch (Throwable ignored) {
            // never let a responder failure propagate into MapleMap.addPlayer
        }
    }

    /**
     * Re-publishes every party-member bot's HP to the entering player.
     *
     * <p>The client only renders a teammate's HP bar once it receives UPDATE_PARTYMEMBER_HP;
     * a freshly built HUD (login / channel switch) starts empty. The host's own pull
     * ({@code Character.receivePartyMemberHP}) goes through
     * {@code getPartyMembersOnSameMap()}, whose {@code isLoggedInWorld()} gate is
     * {@code isLoggedIn() && !isAwayFromWorld()} — and a template-cloned bot's
     * {@code loggedIn} is never set (only {@code newClient} and
     * {@code loadCharFromDB(channelServer=true)} set it, and clones take the
     * {@code channelServer=false} early return). So the bot is filtered out of the
     * pull and the bar stays empty until the bot's next HP change pushes it.
     *
     * <p>Deliberately scans the map and asks each bot whether the player is on its
     * roster, rather than asking the player for its party members: that direction is
     * the very gate that drops bots. Deferred a little because on login the client
     * only learns its party roster at {@code PlayerLoggedinHandler} LOG_ONOFF, well
     * after this event fires from {@code addPlayer} — an eager packet would be dropped.
     */
    private void pushPartyHpSoon(MapleMap map, Character player) {
        if (player == null || player.getParty() == null) {
            return;
        }
        BotTiming.afterRandom(NUDGE_MIN_MS, NUDGE_MAX_MS, () -> {
            try {
                for (Character chr : map.getAllPlayers()) { // snapshot copy - safe off-thread
                    if (chr == null || !isBot(chr)) {
                        continue;
                    }
                    if (!chr.isPartyMember(player.getId())) {
                        continue;
                    }
                    player.sendPacket(PacketCreator.updatePartyMemberHP(
                            chr.getId(), chr.getHp(), chr.getCurrentMaxHp()));
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Replays every bot's still-shown cosmetic auras to the entering player - the plugin's
     * stand-in for the host's per-observer spawn semantics ({@code writeForeignBuffs} rebuilds a
     * real player's MORPH / DARKSIGHT / COMBO / SOULARROW / dash / MONSTER_RIDING look inside
     * every spawn packet; a bot's aura is a one-shot map broadcast, so a viewer who arrives after
     * it simply never sees it). The replay is unicast, once per entering player, so observers
     * already on the map are never re-sent an aura they are rendering.
     *
     * <p>Like the HP push this is deferred into the 150-700ms jitter window: on login the client
     * drops eager field packets sent around the spawn burst, and the MAP_ENTERED event itself
     * fires from {@code addPlayer} BEFORE {@code sendObjectPlacement} has even run - an eager
     * replay would arrive before the bot's spawn packet, be dropped, and the auras would be lost
     * until the next periodic re-show.</p>
     *
     * <p>This is what closes the "bot 未变身却在放 Shockwave / 舰炮" mismatch for a fresh
     * observer: the transform look now reaches them, while the attack gate in
     * {@code BotAuraState} keeps enforcing the same window it always did.</p>
     */
    private void replayAurasSoon(MapleMap map, Character entering) {
        if (entering == null) {
            return;
        }
        BotTiming.afterRandom(NUDGE_MIN_MS, NUDGE_MAX_MS, () -> {
            try {
                if (entering.getMap() == null || entering.getMapId() != map.getId()) {
                    return; // the player already left before the replay was due
                }
                for (Character chr : map.getAllPlayers()) { // snapshot copy - safe off-thread
                    if (chr == null || !isBot(chr)) {
                        continue;
                    }
                    BotBuffEffects.replayAurasTo(entering, chr, BotAuraState.visibleAurasFor(chr));
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void nudgeBotsOnMap(MapleMap map, Character entering) {
        try {
            for (Character chr : map.getAllPlayers()) { // snapshot copy - safe to iterate off-thread
                if (chr != null && isBot(chr)) {
                    nudge(chr, entering);
                }
            }
            if (entering != null) {
                PartyQuestBot.wakeForLeaderEntry(entering, map);
            }
            pushPartyHpSoon(map, entering);
            replayAurasSoon(map, entering);
        } catch (Throwable ignored) {
        }
    }

    // Direction B. A bot just entered a map a real player is already on; wake its macro brain. Called
    // from the movement driver while it holds the bot's movement monitor, so the nudge is dispatched
    // instead of inlined: nudgeSoon takes the macro monitor, and taking it from under the movement
    // monitor would close an AB-BA cycle with the stop path (stopScheduledTask holds the macro monitor
    // and waits for the movement monitor via GCMovement.disable). Off the driver, no order to invert.
    public static void onBotArrivedObserved(Character bot) {
        MapleMap map = bot == null ? null : bot.getMap();
        if (map == null) return;
        try {
            ExecutorServiceManager.runAsync(() -> {
                INSTANCE.nudge(bot, bot);
                var auras = BotAuraState.visibleAurasFor(bot);
                if (auras.isEmpty()) return;
                // A bot spawn has no host buff holders. Restore its look after placement without
                // refreshing any buff or changing when the bot can next cast it.
                BotTiming.afterRandom(NUDGE_MIN_MS, NUDGE_MAX_MS, () -> {
                    if (bot.getMap() != map || map.getMapObject(bot.getId()) != bot || !bot.isAlive()) return;
                    for (Character observer : map.getRealPlayers()) {
                        if (observer.getMap() == map) {
                            BotBuffEffects.replayAurasTo(observer, bot, auras);
                        }
                    }
                });
            });
        } catch (Throwable ignored) {
        }
    }

    private void nudge(Character botChr, Character entering) {
        GCMovement.wake(botChr);
        BotSM bot = CharacterStorage.getAllBots().get(botChr.getId());
        if (bot == null || bot.getChr() != botChr || !bot.getRunning()) {
            return;
        }
        long jitter = ThreadLocalRandom.current().nextLong(NUDGE_MIN_MS, NUDGE_MAX_MS + 1);
        if ((bot instanceof PartyQuestBot || bot instanceof OPQBot) && entering != null) {
            var party = botChr.getParty();
            if (party != null && (entering == botChr || entering.getPartyId() == party.getId())) {
                // A room change or a new run can land inside the previous entry's social debounce.
                var state = bot.getState();
                if (state != BotSM.BotState.TRADING && state != BotSM.BotState.FINISHED
                        && state != BotSM.BotState.PAUSE && !bot.death().isCorpse()) {
                    bot.requestTickWithin(jitter);
                }
                return;
            }
        }
        bot.nudgeSoon(jitter);
    }
}
