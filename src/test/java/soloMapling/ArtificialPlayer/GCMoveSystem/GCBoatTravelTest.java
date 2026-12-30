package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.net.server.channel.Channel;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;

import java.awt.Point;
import java.lang.reflect.Method;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class GCBoatTravelTest {
    private static final int BOT_ID = 4818;
    private static Method poll;
    private static Method tick;
    private final MockedStatic<BotWanderSystem> wander = mockStatic(BotWanderSystem.class);
    private final MockedStatic<SocialCommands> speech = mockStatic(SocialCommands.class);
    private MapleMap deck;
    private MapleMap cabin;
    private MapleMap current;
    private Point feet;
    private Character bot;
    private BotMovementState state;
    private Object trip;
    private boolean warning;
    private boolean boardingOpen;
    private Monster balrog;
    private int destination;
    private int warpTo;
    private Object arrivalPortal;

    @BeforeAll
    static void setUp() throws Exception {
        TowerMazeExecutionSimTest.stubHostEnvironment();
        poll = GCTravel.class.getDeclaredMethod("tick", Class.forName(GCTravel.class.getName() + "$Trip"));
        poll.setAccessible(true);
        tick = GCMovementDriver.class.getDeclaredMethod("tick", BotMovementState.class);
        tick.setAccessible(true);
    }

    @AfterAll
    static void restoreClock() {
        MovementClock.reset();
    }

    @AfterEach
    void stop() {
        GCFidget.cancel(bot);
        DriverlessMovementState.remove(BOT_ID);
        wander.close();
        speech.close();
    }

    private void board(int deckId) throws Exception {
        deck = spy(BotNavigationMapLoader.loadMapGeometry(deckId));
        cabin = BotNavigationMapLoader.loadMapGeometry(deckId + 1);
        destination = deckId == 200090000 ? 101000300 : 200000100;
        var channel = mock(Channel.class, RETURNS_DEEP_STUBS);
        doReturn(channel).when(deck).getChannelServer();
        var boats = channel.getEventSM().getEventManager("Boats");
        when(boats.getProperty("haveBalrog")).thenAnswer(inv -> Boolean.toString(warning));
        when(boats.getProperty("entry")).thenAnswer(inv -> Boolean.toString(boardingOpen));
        doAnswer(inv -> balrog).when(deck).getMonsterById(8150000);
        var world = mock(EventInstanceManager.class);
        when(world.getMapInstance(deckId)).thenReturn(deck);
        when(world.getMapInstance(deckId + 1)).thenReturn(cabin);
        BotNavigationGraphProvider.getGraph(deck);
        BotNavigationGraphProvider.getGraph(cabin);
        current = deck;
        feet = deck.getPortal(3).getPosition();
        bot = new CharacterDouble(BOT_ID, deck, () -> feet, p -> feet = p) {
            @Override public EventInstanceManager getEventInstance() { return world; }
            @Override public MapleMap getMap() { return current; }
            @Override public int getMapId() { return current.getId(); }
            @Override public void changeMap(int id) { warpTo = id; }
            @Override public void changeMap(int id, Object portal) {
                warpTo = id;
                arrivalPortal = portal;
            }
            @Override public void changeMap(MapleMap to, Portal landing) {
                assertEquals(to == cabin ? "st01" : "in00", landing.getName());
                current = to;
                feet = landing.getPosition();
            }
        };
        DriverlessMovementState.inject(bot);
        state = GCMovement.stateOf(bot);
        state.lastProfileRefreshMs = Long.MAX_VALUE / 4;
        var ctor = poll.getParameterTypes()[0].getDeclaredConstructor(Character.class, int.class, Consumer.class);
        ctor.setAccessible(true);
        trip = ctor.newInstance(bot, destination, null);
        poll.invoke(null, trip);
        wander.clearInvocations();
    }

    @ParameterizedTest
    @CsvSource({"200090000,1", "200090010,0"})
    void leavingTheCabinBetweenTheTwoLandingPassesStillReachesPort(int deckId, int portal) throws Exception {
        board(deckId);
        MovementClock.advance(90_000);
        walkTo(cabin, false);
        // Boats.js has already taken the deck passenger list when this bot climbs out.
        MovementClock.advance(90_000);
        walkTo(deck, false);
        boardingOpen = true;
        poll.invoke(null, trip);
        assertEquals(destination, warpTo);
        assertEquals(portal, arrivalPortal);
    }

    @ParameterizedTest
    @CsvSource({"200090000,true", "200090010,false"})
    void aQuietSailingVisitsTheCabinAndClimbsBackToTheDeck(int deckId, boolean observed) throws Exception {
        board(deckId);
        long boarding = MovementClock.nowMs();
        MovementClock.advance(90_000);
        walkTo(cabin, observed);
        wander.verify(() -> BotWanderSystem.start(bot), atLeastOnce());
        // The bottom floor has its own exit to a ledge under the hull. Climb to the main deck.
        BotPhysicsEngine.teleportTo(state, bot, new Point(225, 214));
        BotMovementManager.resetEntryStateAfterTeleport(state);
        MovementClock.advance(90_000);
        walkTo(deck, observed);
        MovementClock.advance(boarding + 25 * 60_000 - MovementClock.nowMs());
        poll.invoke(null, trip);
        assertEquals(destination, warpTo, "cabin visits must not extend the sailing indefinitely");
    }

    @Test
    void alarmInterruptsTheCurrentWalkAndHoldsUntilTheLastBalrogIsGone() throws Exception {
        board(200090010);
        GCMovement.moveForTravel(bot, 500, 135);
        warning = true;
        poll.invoke(null, trip);
        assertEquals(deck.getPortal("in00").getPosition(), state.moveTarget);
        walkTo(cabin, true);
        wander.verify(() -> BotWanderSystem.start(bot), atLeastOnce());
        balrog = mock(Monster.class);
        MovementClock.advance(90_000);
        poll.invoke(null, trip);
        assertNull(state.moveTarget);
        MovementClock.advance(90_000);
        poll.invoke(null, trip);
        assertNull(state.moveTarget);
        balrog = null;
        poll.invoke(null, trip);
        MovementClock.advance(90_000);
        walkTo(deck, true);
    }

    @Test
    void warningCancelsAnExitEvenBeforeTheMonstersSpawn() throws Exception {
        board(200090000);
        MovementClock.advance(90_000);
        walkTo(cabin, true);
        MovementClock.advance(90_000);
        poll.invoke(null, trip);
        assertTrue(state.moveTargetOnRope);
        warning = true;
        poll.invoke(null, trip);
        assertNull(state.moveTarget);
        assertSame(cabin, current);
    }

    private void walkTo(MapleMap to, boolean observed) throws Exception {
        long nextTick = 0;
        for (int ms = 0; ms < 20_000; ms += BotPhysicsEngine.cfg.TICK_MS) {
            if (ms % 300 == 0) {
                if (observed) ObserverTracker.markObservedNow(current);
                poll.invoke(null, trip);
                assertEquals(0, warpTo, "must use a portal");
            }
            if (ms >= nextTick) {
                tick.invoke(null, state);
                nextTick = ms + (state.coarseActive
                        ? GCMovementDriver.nextCadenceMs(state) : BotPhysicsEngine.cfg.TICK_MS);
            }
            MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
            if (current == to) {
                poll.invoke(null, trip);
                return;
            }
        }
        fail("Still on " + current.getId() + " at " + feet + ", target " + state.moveTarget
                + ", decision " + state.lastNavDecision);
    }
}
