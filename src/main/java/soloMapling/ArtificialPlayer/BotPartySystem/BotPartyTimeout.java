package soloMapling.ArtificialPlayer.BotPartySystem;

import org.gms.client.Character;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotTypes.FollowerBot;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQBot;
import soloMapling.ArtificialPlayer.BotTypes.SocialBot;
import soloMapling.ArtificialPlayer.BotTypes.TrainingBot;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.server.ExecutorServiceManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static soloMapling.ArtificialPlayer.BotHelpers.isBot;

/** Samples party presence independently of bot ticks, which can be minutes apart. */
public final class BotPartyTimeout {
    private static final Logger log = LoggerFactory.getLogger(BotPartyTimeout.class);
    private static final long CHECK_INTERVAL_SECONDS = 60;
    private static final long DEPARTURE_RETRY_MS = 1_000;
    private static final BotPartyTimeout INSTANCE = new BotPartyTimeout();

    private final Set<PartyKey> partiesLeaving = ConcurrentHashMap.newKeySet();
    private volatile Poll poll = new Poll();
    private ScheduledFuture<?> task;

    // Each scheduled task owns its state. A stopped task cannot publish into a restarted poll.
    private static final class Poll {
        Map<Party, Watch> watched = Map.of();
        volatile ConcurrentMap<BotSM, Watch> pending = new ConcurrentHashMap<>();
    }

    private record PartyKey(int world, int id) {}

    private record Watch(Party party, List<PartyCharacter> offlineHumans, Set<Character> bots, boolean ready) {}

    BotPartyTimeout() {
    }

    public static BotPartyTimeout getInstance() {
        return INSTANCE;
    }

    public synchronized void start() {
        if (task == null) {
            Poll active = poll;
            task = ExecutorServiceManager.getScheduledExecutorService()
                    .scheduleWithFixedDelay(() -> sweepActiveBots(active),
                            CHECK_INTERVAL_SECONDS, CHECK_INTERVAL_SECONDS, TimeUnit.SECONDS);
        }
    }

    public synchronized void stop() {
        poll = new Poll();
        if (task != null) {
            task.cancel(false);
            task = null;
        }
    }

    private void sweepActiveBots(Poll active) {
        try {
            sweep(active, CharacterStorage.getAllBots().values());
        } catch (RuntimeException e) {
            log.warn("Failed to check bot party timeouts", e);
        }
    }

    void sweep(Iterable<BotSM> bots) {
        sweep(poll, bots);
    }

    private void sweep(Poll active, Iterable<BotSM> bots) {
        Map<Party, Watch> previous = active.watched;
        Map<Party, Watch> next = new IdentityHashMap<>();
        ConcurrentMap<BotSM, Watch> pending = new ConcurrentHashMap<>();
        for (BotSM bot : bots) {
            boolean eligible = bot instanceof FollowerBot || bot instanceof TrainingBot
                    || bot instanceof PartyQuestBot || bot instanceof OPQBot;
            if (!eligible && (previous.isEmpty() || !(bot instanceof SocialBot))) {
                continue;
            }
            Character chr = bot.getChr();
            Party party = chr.getParty();
            if (party == null) {
                continue;
            }
            Watch old = previous.get(party);
            // A follower can return to town before the next sweep.
            // Keep watching that same membership after it becomes a SocialBot again.
            if (!eligible && (old == null || !old.bots.contains(chr))) {
                continue;
            }
            Watch watch = next.computeIfAbsent(party, key -> {
                List<PartyCharacter> offline = offlineHumans(key);
                // Two consecutive offline samples give a 60–120 second window after logout.
                boolean ready = !offline.isEmpty() && old != null && sameMembers(old.offlineHumans, offline);
                return new Watch(key, offline, Collections.newSetFromMap(new IdentityHashMap<>()), ready);
            });
            watch.bots.add(chr);
            if (watch.ready && bot.getRunning()) {
                pending.put(bot, watch);
            }
        }
        active.watched = next;
        active.pending = pending;
        if (poll != active) {
            return;
        }
        // Leave on the bot's normal action thread so it cannot overlap a quest step or a warp.
        for (BotSM bot : pending.keySet()) {
            bot.requestTickWithin(0);
        }
    }

    public boolean leaveIfExpired(BotSM bot) {
        Poll active = poll;
        ConcurrentMap<BotSM, Watch> pending = active.pending;
        Watch watch = pending.get(bot);
        if (watch == null) {
            return false;
        }
        Character chr = bot.getChr();
        Party party = watch.party;
        PartyKey key = new PartyKey(chr.getWorld(), party.getId());
        // Claim one departure per party without holding a monitor across host calls or scripts.
        if (!partiesLeaving.add(key)) {
            bot.requestTickWithin(DEPARTURE_RETRY_MS);
            return false;
        }
        try {
            // Consume this wakeup even if the host has changed, so macro ticks don't keep polling.
            if (poll != active || active.pending != pending || pending.remove(bot) == null || !bot.getRunning()
                    || chr.getParty() != party || party.getMemberById(chr.getId()) == null
                    || !sameMembers(watch.offlineHumans, offlineHumans(party))
                    || chr.getWorldServer().getParty(key.id()) != party) {
                return false;
            }
            BotPartyCommands.botLeaveParty(chr, party);
            return chr.getParty() == null;
        } finally {
            partiesLeaving.remove(key);
        }
    }

    private static List<PartyCharacter> offlineHumans(Party party) {
        List<PartyCharacter> offline = new ArrayList<>();
        for (PartyCharacter member : party.getMembers()) {
            if (!isBot(member.getId())) {
                if (member.isOnline()) {
                    return List.of();
                }
                offline.add(member);
            }
        }
        return offline;
    }

    private static boolean sameMembers(List<PartyCharacter> previous, List<PartyCharacter> current) {
        if (previous.size() != current.size()) {
            return false;
        }
        // The host replaces the member record on logout, even after a relog between two sweeps.
        for (int i = 0; i < current.size(); i++) {
            if (previous.get(i) != current.get(i)) {
                return false;
            }
        }
        return true;
    }
}
