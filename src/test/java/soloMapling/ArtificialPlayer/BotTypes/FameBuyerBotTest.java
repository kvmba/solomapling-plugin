package soloMapling.ArtificialPlayer.BotTypes;

import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.inventory.Inventory;
import org.gms.client.inventory.InventoryType;
import org.gms.client.processor.npc.DueyProcessor;
import org.gms.config.GameConfig;
import org.gms.extension.event.CharacterFameEvent;
import org.gms.extension.runtime.HostHooks;
import org.gms.manager.ServerManager;
import org.gms.net.packet.Packet;
import org.gms.net.server.PlayerStorage;
import org.gms.net.server.coordinator.world.InviteCoordinator;
import org.gms.net.server.world.World;
import org.gms.property.ServiceProperty;
import org.gms.server.ItemInformationProvider;
import org.gms.server.Trade;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapleMap;
import org.gms.service.ConfigService;
import org.gms.util.PacketCreator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import soloMapling.ArtificialPlayer.BotTypeManager;
import soloMapling.ArtificialPlayer.BotChatterSystem.BotChatter;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.Environment.BotMessages;
import soloMapling.Environment.EnvironmentManager;
import soloMapling.Environment.PlatformPlacement;
import soloMapling.FreeMarket.FMEconomyManager;
import soloMapling.server.BotTickService;

import javax.sql.DataSource;
import java.awt.Point;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static java.util.concurrent.TimeUnit.HOURS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FameBuyerBotTest {
    private static final int BOT_ID = 28_072;
    private static final int PLAYER_ID = 398;
    private static final int PRICE = 120_000;
    private final List<MockedStatic<?>> mocks = new ArrayList<>();
    private final Clock clock = mock(Clock.class);
    private MockedStatic<DueyProcessor> duey;
    private MockedStatic<GCMovement> movement;
    private MockedStatic<HostHooks> hooks;
    private MockedStatic<PacketCreator> packets;
    private MockedStatic<SocialCommands> chat;
    private MockedStatic<BotWanderSystem> wander;
    private Character buyer;
    private Character player;
    private PlayerStorage players;
    private MapleMap map;
    private FameBuyerBot bot;

    private <T> MockedStatic<T> stub(Class<T> type) {
        MockedStatic<T> result = mockStatic(type);
        mocks.add(result);
        return result;
    }

    @BeforeEach
    void setUp() {
        ApplicationContext context = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        when(context.getBean(ConfigService.class)).thenReturn(mock(ConfigService.class));
        when(context.getBean(DataSource.class)).thenReturn(mock(DataSource.class, RETURNS_DEEP_STUBS));
        ServiceProperty properties = mock(ServiceProperty.class);
        when(properties.getLanguage()).thenReturn("en-US");
        when(context.getBean(ServiceProperty.class)).thenReturn(properties);
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        when(context.getBean(anyString(), eq(MessageSource.class))).thenReturn(messages);
        stub(ServerManager.class).when(ServerManager::getApplicationContext).thenReturn(context);
        stub(GameConfig.class);
        packets = stub(PacketCreator.class);
        stub(ItemInformationProvider.class);
        movement = stub(GCMovement.class);
        wander = stub(BotWanderSystem.class);
        stub(BotChatter.class);
        chat = stub(SocialCommands.class);
        duey = stub(DueyProcessor.class);
        hooks = stub(HostHooks.class);
        hooks.when(() -> HostHooks.tradeOnExchangeSuccess(BOT_ID)).thenReturn(true);

        map = mock(MapleMap.class);
        players = mock(PlayerStorage.class);
        World world = mock(World.class);
        when(world.getPlayerStorage()).thenReturn(players);
        buyer = character(BOT_ID, "Buyer");
        when(buyer.getWorldServer()).thenReturn(world);
        Inventory equipment = mock(Inventory.class);
        when(buyer.getInventory(InventoryType.EQUIPPED)).thenReturn(equipment);
        player = character(PLAYER_ID, "Seller");
        when(players.getCharacterById(PLAYER_ID)).thenReturn(player);
        duey.when(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE)).thenReturn(true);
        bot = new FameBuyerBot(buyer, PRICE, clock);
        CharacterStorage.addActiveBot(BOT_ID, bot);
        bot.setRunning(true);
    }

    private Character character(int id, String name) {
        Character chr = mock(Character.class);
        Client client = mock(Client.class);
        when(client.getChannel()).thenReturn(1);
        when(client.tryacquireClient()).thenReturn(true);
        when(chr.getId()).thenReturn(id);
        when(chr.getName()).thenReturn(name);
        when(chr.getClient()).thenReturn(client);
        when(chr.getMap()).thenReturn(map);
        when(chr.getMapId()).thenReturn(100_000_000);
        when(chr.getPosition()).thenReturn(new Point());
        when(chr.isLoggedInWorld()).thenReturn(true);
        when(chr.isAlive()).thenReturn(true);
        when(chr.getLevel()).thenReturn(25);
        when(chr.getMeso()).thenReturn(1_000);
        when(chr.canHoldMeso(anyInt())).thenReturn(true);
        AtomicReference<Trade> trade = new AtomicReference<>();
        when(chr.getTrade()).thenAnswer(call -> trade.get());
        doAnswer(call -> {
            trade.set(call.getArgument(0));
            return null;
        }).when(chr).setTrade(any());
        return chr;
    }

    @AfterEach
    void tearDown() {
        CharacterStorage.removeActiveBot(BOT_ID);
        InviteCoordinator.removeInvite(InviteCoordinator.InviteType.TRADE, PLAYER_ID);
        mocks.forEach(MockedStatic::close);
    }

    private void giveFame() {
        FameBuyerBot.onFameGiven(new CharacterFameEvent(player, buyer, 1));
    }

    private Character giveFameFromNearbyPlayer() {
        Character nearby = character(81, "Nearby");
        when(players.getCharacterById(81)).thenReturn(nearby);
        when(map.spawnOwnerOnlyMesoDrop(buyer, nearby, PRICE, new Point())).thenReturn(mock(MapItem.class));
        FameBuyerBot.onFameGiven(new CharacterFameEvent(nearby, buyer, 1));
        return nearby;
    }

    private void inviteAcrossMaps() {
        giveFame();
        when(player.getMap()).thenReturn(mock(MapleMap.class));
        bot.updateState();
        assertSame(buyer.getTrade(), player.getTrade().getPartner());
        assertTrue(InviteCoordinator.hasInvite(InviteCoordinator.InviteType.TRADE, PLAYER_ID));
        assertFalse(buyer.getTrade().isFullTrade());
        assertEquals(0, buyer.getTrade().getMeso());
    }

    @Test
    void quotesOnlySellerPricePointsDiscountedByFiveToTwentyPercent() {
        var valid = new HashSet<Integer>();
        for (int base = 100_000; base <= 150_000; base += 10_000) {
            for (int percent = 80; percent <= 95; percent++) {
                valid.add(base * percent / 100);
            }
        }
        for (int i = 0; i < 500; i++) {
            assertTrue(valid.contains(FameBuyerBot.buyingPrice()));
        }
    }

    @Test
    void whispersTheLockedAmountImmediatelyAndThePickupNoticeOnlyAfterTheDrop() {
        chat.when(() -> SocialCommands.BotReplyWhisper(any(), any(), anyString())).thenCallRealMethod();
        Packet received = mock(Packet.class);
        Packet dropped = mock(Packet.class);
        packets.when(() -> PacketCreator.getWhisperReceive("Buyer", 0, false,
                BotMessages.get("fame_buyer.received", PRICE))).thenReturn(received);
        packets.when(() -> PacketCreator.getWhisperReceive("Buyer", 0, false,
                BotMessages.get("fame_buyer.dropped", PRICE))).thenReturn(dropped);
        Point position = new Point(120, 0);
        when(map.spawnOwnerOnlyMesoDrop(buyer, player, PRICE, position)).thenReturn(mock(MapItem.class));

        giveFame();
        verify(player).sendPacket(received);
        bot.updateState();
        when(clock.millis()).thenReturn(2_999L);
        bot.updateState();
        verify(player, never()).sendPacket(dropped);
        verify(map, never()).spawnOwnerOnlyMesoDrop(any(), any(), anyInt(), any());

        when(player.getPosition()).thenReturn(position);
        when(clock.millis()).thenReturn(5_000L);
        bot.updateState();
        bot.updateState();
        verify(map).spawnOwnerOnlyMesoDrop(buyer, player, PRICE, position);
        verify(player).sendPacket(received);
        verify(player).sendPacket(dropped);
        duey.verifyNoInteractions();
    }

    @Test
    void dropsInFameOrderWithAFreshDelayAfterALateTick() {
        when(map.spawnOwnerOnlyMesoDrop(buyer, player, PRICE, new Point())).thenReturn(mock(MapItem.class));
        giveFame();
        Character second = giveFameFromNearbyPlayer();
        var ticks = stub(BotTickService.class);
        bot.updateState();
        verifyDropDelay(ticks);

        when(clock.millis()).thenReturn(20_000L);
        bot.updateState();
        verify(map).spawnOwnerOnlyMesoDrop(buyer, player, PRICE, new Point());
        long secondDue = 20_000L + verifyDropDelay(ticks);
        when(clock.millis()).thenReturn(secondDue - 1);
        bot.updateState();
        verify(map, never()).spawnOwnerOnlyMesoDrop(eq(buyer), eq(second), anyInt(), any());
        String pickup = BotMessages.get("fame_buyer.dropped", PRICE);
        chat.verify(() -> SocialCommands.BotReplyWhisper(buyer, second, BotMessages.get("fame_buyer.received", PRICE)));
        chat.verify(() -> SocialCommands.BotReplyWhisper(buyer, second, pickup), never());

        when(clock.millis()).thenReturn(secondDue);
        bot.updateState();
        verify(map).spawnOwnerOnlyMesoDrop(buyer, second, PRICE, new Point());
        chat.verify(() -> SocialCommands.BotReplyWhisper(buyer, second, pickup));
        duey.verifyNoInteractions();
    }

    private long verifyDropDelay(MockedStatic<BotTickService> ticks) {
        var delay = ArgumentCaptor.forClass(Long.class);
        ticks.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), delay.capture()));
        ticks.clearInvocations();
        long ms = delay.getValue();
        assertTrue(ms >= 3_000 && ms <= 5_000, "Drop delay: " + ms);
        return ms;
    }

    @Test
    void staysWithinReachUntilTheLastBagIsDroppedThenResumesWandering() {
        bot.updateState();
        wander.verify(() -> BotWanderSystem.start(buyer));
        wander.clearInvocations();
        when(map.spawnOwnerOnlyMesoDrop(buyer, player, PRICE, new Point())).thenReturn(mock(MapItem.class));
        giveFame();
        Character second = giveFameFromNearbyPlayer();
        bot.updateState();
        wander.verify(() -> BotWanderSystem.stop(buyer));
        movement.verify(() -> GCMovement.disable(buyer));

        when(clock.millis()).thenReturn(5_000L);
        bot.updateState();
        verify(map).spawnOwnerOnlyMesoDrop(buyer, player, PRICE, new Point());
        wander.verify(() -> BotWanderSystem.start(buyer), never());
        when(clock.millis()).thenReturn(10_000L);
        bot.updateState();
        verify(map).spawnOwnerOnlyMesoDrop(buyer, second, PRICE, new Point());
        wander.verify(() -> BotWanderSystem.start(buyer));
    }

    @Test
    void waitsFiveSecondsFromBroadcastBeforeRoamingAndTenBeforeAdvertisingAgain() {
        when(map.hasRealPlayers()).thenReturn(true);
        chat.when(() -> SocialCommands.BotFullChat(eq(buyer), anyString())).thenAnswer(invocation -> {
            long sentAt = clock.millis() + 100;
            when(clock.millis()).thenReturn(sentAt);
            return null;
        });
        bot.updateState();
        wander.verify(() -> BotWanderSystem.stop(buyer));
        movement.verify(() -> GCMovement.disable(buyer));

        when(clock.millis()).thenReturn(5_099L);
        bot.updateState();
        wander.verify(() -> BotWanderSystem.start(buyer), never());
        when(clock.millis()).thenReturn(5_100L);
        bot.updateState();
        wander.verify(() -> BotWanderSystem.start(buyer));

        when(clock.millis()).thenReturn(10_099L);
        bot.updateState();
        chat.verify(() -> SocialCommands.BotFullChat(eq(buyer), anyString()));
        when(clock.millis()).thenReturn(10_100L);
        bot.updateState();
        chat.verify(() -> SocialCommands.BotFullChat(eq(buyer), anyString()), times(2));
    }

    @Test
    void dropsOnceAtTheInclusiveBoundaryAndKeepsThePriceWhenTheQuoteRefreshes() {
        Point position = new Point(180, 240);
        when(player.getPosition()).thenReturn(position);
        when(map.spawnOwnerOnlyMesoDrop(buyer, player, PRICE, position)).thenReturn(mock(MapItem.class));
        when(map.hasRealPlayers()).thenReturn(true);
        giveFame();
        when(clock.millis()).thenReturn(HOURS.toMillis(2));
        bot.updateState();
        bot.updateState();
        verify(map).spawnOwnerOnlyMesoDrop(buyer, player, PRICE, position);
        assertNull(buyer.getTrade());
        duey.verifyNoInteractions();
        ArgumentCaptor<String> line = ArgumentCaptor.forClass(String.class);
        chat.verify(() -> SocialCommands.BotFullChat(eq(buyer), line.capture()));
        String before = FMEconomyManager.formatPriceToShorthand(PRICE);
        assertFalse(line.getValue().startsWith("fame_buyer."));
        assertFalse(IntStream.rangeClosed(1, FameBuyerBot.ADVERTISEMENT_VARIANTS)
                .anyMatch(i -> BotMessages.get("fame_buyer.advertise_" + i, before).equals(line.getValue())));
    }

    @Test
    void ignoresDefameArtificialGiversAndUnrelatedTargets() {
        FameBuyerBot.onFameGiven(new CharacterFameEvent(player, buyer, -1));
        FameBuyerBot.onFameGiven(new CharacterFameEvent(buyer, buyer, 1));
        FameBuyerBot.onFameGiven(new CharacterFameEvent(player, character(BOT_ID, "Other"), 1));
        bot.updateState();
        verifyNoInteractions(players);
        chat.verify(() -> SocialCommands.BotReplyWhisper(any(), any(), anyString()), never());
        duey.verifyNoInteractions();
    }

    @Test
    void paysOtherPlayersIndependentlyDuringAnOpenOffer() {
        inviteAcrossMaps();
        Character nearby = giveFameFromNearbyPlayer();
        Character away = character(82, "Away");
        when(players.getCharacterById(82)).thenReturn(away);
        when(away.getClient().getChannel()).thenReturn(2);
        duey.when(() -> DueyProcessor.sendMesoPayment(buyer, 82, PRICE)).thenReturn(true);
        FameBuyerBot.onFameGiven(new CharacterFameEvent(away, buyer, 1));
        bot.updateState();
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, 82, PRICE));
        when(clock.millis()).thenReturn(5_000L);
        bot.updateState();
        verify(map).spawnOwnerOnlyMesoDrop(buyer, nearby, PRICE, new Point());
        assertSame(player, buyer.getTrade().getPartner().getChr());
        bot.stopScheduledTask();
        assertNull(player.getTrade());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
        duey.verifyNoMoreInteractions();
    }

    @Test
    void changingMapsWhileWaitingStartsATradeWithoutAPickupWhisper() {
        giveFame();
        bot.updateState();
        when(player.getMap()).thenReturn(mock(MapleMap.class));
        when(clock.millis()).thenReturn(5_000L);
        bot.updateState();
        assertSame(buyer.getTrade(), player.getTrade().getPartner());
        verify(map, never()).spawnOwnerOnlyMesoDrop(any(), any(), anyInt(), any());
        chat.verify(() -> SocialCommands.BotReplyWhisper(buyer, player,
                BotMessages.get("fame_buyer.dropped", PRICE)), never());
        duey.verifyNoInteractions();
    }

    @Test
    void changingChannelsWhileWaitingMailsOnceAndDoesNotDelayTheNextBag() {
        giveFame();
        Character second = giveFameFromNearbyPlayer();
        bot.updateState();
        when(player.getClient().getChannel()).thenReturn(2);
        when(clock.millis()).thenReturn(5_000L);
        bot.updateState();
        bot.stopScheduledTask();
        verify(map, never()).spawnOwnerOnlyMesoDrop(any(), eq(player), anyInt(), any());
        verify(map).spawnOwnerOnlyMesoDrop(buyer, second, PRICE, new Point());
        assertNull(player.getTrade());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
        duey.verifyNoMoreInteractions();
    }

    @Test
    void failedDropOffersATradeWithoutAnnouncingAPickup() {
        giveFame();
        when(clock.millis()).thenReturn(5_000L);
        bot.updateState();
        verify(map).spawnOwnerOnlyMesoDrop(buyer, player, PRICE, new Point());
        assertSame(buyer.getTrade(), player.getTrade().getPartner());
        chat.verify(() -> SocialCommands.BotReplyWhisper(buyer, player,
                BotMessages.get("fame_buyer.dropped", PRICE)), never());
        duey.verifyNoInteractions();
    }

    @Test
    void stoppingWhileWaitingMailsTheUndroppedBagOnce() {
        giveFame();
        bot.updateState();
        bot.stopScheduledTask();
        bot.stopScheduledTask();
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
        verify(map, never()).spawnOwnerOnlyMesoDrop(any(), any(), anyInt(), any());
    }

    @Test
    void reloadingTownFillersLeavesTheFameBuyerInPlace() {
        bot.updateState();
        assertTrue(bot.isAvailableForAmbientActions());
        int town = buyer.getMapId();
        stub(PlatformPlacement.class).when(() -> PlatformPlacement.getAllCharsOnMap(town)).thenReturn(List.of(buyer));
        var types = stub(BotTypeManager.class);
        EnvironmentManager.convertRandomIdleBotsToScrollBots(town, 1);
        types.verifyNoInteractions();
    }

    @Test
    void realHostTradePaysTheLockedQuoteLessTaxOnlyOnceAcrossMaps() {
        inviteAcrossMaps();
        Trade.visitTrade(player, buyer);
        when(clock.millis()).thenReturn(1_000L);
        bot.updateState();
        assertEquals(PRICE, buyer.getTrade().getMeso());
        assertFalse(buyer.getTrade().isLocked());
        Trade.completeTrade(player);
        bot.updateState();
        assertNull(player.getTrade());
        assertNull(buyer.getTrade());
        bot.updateState();
        verify(player).gainMeso(119_040, false, true, false);
        duey.verifyNoInteractions();
    }

    @Test
    void successfulPaymentDoesNotAlsoMailIfThePluginUnregistersDuringTrade() {
        inviteAcrossMaps();
        Trade.visitTrade(player, buyer);
        bot.updateState();
        Trade.completeTrade(player);
        hooks.when(() -> HostHooks.tradeOnExchangeSuccess(BOT_ID)).thenReturn(false);
        bot.updateState();
        verify(player).gainMeso(119_040, false, true, false);
        duey.verifyNoInteractions();
    }

    @Test
    void distantSameMapPlayerCanDeclineAndReceiveExactlyOnePackage() {
        when(player.getPosition()).thenReturn(new Point(301, 0));
        giveFame();
        bot.updateState();
        assertNotNull(player.getTrade());
        Trade.declineTrade(player);
        bot.updateState();
        bot.updateState();
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
        verify(map, never()).spawnOwnerOnlyMesoDrop(any(), any(), anyInt(), any());
    }

    @Test
    void canceledTradeDoesNotDisturbThePlayersNextTrade() {
        inviteAcrossMaps();
        Trade.visitTrade(player, buyer);
        bot.updateState();
        Trade.cancelTrade(player, Trade.TradeResult.PARTNER_CANCEL);
        verify(buyer, never()).gainMeso(eq(PRICE), anyBoolean(), anyBoolean(), anyBoolean());
        Trade.startTrade(player);
        Trade replacement = player.getTrade();
        bot.updateState();
        assertSame(replacement, player.getTrade());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
    }

    @Test
    void detachedPlayerSideReleasesTheBuyerWithoutClosingAReplacementTrade() {
        inviteAcrossMaps();
        Trade replacement = new Trade((byte) 0, player);
        player.setTrade(replacement);
        bot.updateState();
        assertNull(buyer.getTrade());
        assertSame(replacement, player.getTrade());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
    }

    @Test
    void timedOutOfferReturnsPlayerFundsBeforeMailing() {
        inviteAcrossMaps();
        Trade.visitTrade(player, buyer);
        player.getTrade().setMeso(250);
        bot.updateState();
        when(clock.millis()).thenReturn(60_000L);
        bot.updateState();
        verify(player).gainMeso(-250, false, true, false);
        verify(player).gainMeso(250, false, true, false);
        assertNull(player.getTrade());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
    }

    @Test
    void cancelsANonEmptyReturnOfferAndMailsInstead() {
        inviteAcrossMaps();
        Trade.visitTrade(player, buyer);
        player.getTrade().setMeso(250);
        Trade.completeTrade(player);
        bot.updateState();
        verify(player).gainMeso(250, false, true, false);
        verify(player, never()).gainMeso(eq(119_040), anyBoolean(), anyBoolean(), anyBoolean());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
    }

    @Test
    void failedSettlementAndChannelChangeBothMail() {
        inviteAcrossMaps();
        Trade.visitTrade(player, buyer);
        when(player.canHoldMeso(anyInt())).thenReturn(false);
        Trade.completeTrade(player);
        bot.updateState();
        assertNull(buyer.getTrade());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
        inviteAcrossMaps();
        when(player.getClient().getChannel()).thenReturn(2);
        bot.updateState();
        assertNull(player.getTrade());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE), times(2));
    }

    @Test
    void offlineMailFailureRetriesOnlyTheMailEvenIfPlayerReturns() {
        giveFame();
        bot.updateState();
        when(players.getCharacterById(PLAYER_ID)).thenReturn(null, player);
        duey.when(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE)).thenReturn(false, true);
        when(clock.millis()).thenReturn(5_000L);
        bot.updateState();
        bot.updateState();
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
        when(clock.millis()).thenReturn(10_000L);
        bot.updateState();
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE), times(2));
        verify(players, times(2)).getCharacterById(PLAYER_ID);
        verify(map, never()).spawnOwnerOnlyMesoDrop(any(), any(), anyInt(), any());
        assertNull(player.getTrade());
    }

    @Test
    void busyPlayerKeepsTheirExistingTrade() {
        Trade unrelated = new Trade((byte) 0, player);
        player.setTrade(unrelated);
        when(player.getPosition()).thenReturn(new Point(500, 0));
        giveFame();
        bot.updateState();
        assertSame(unrelated, player.getTrade());
        duey.verify(() -> DueyProcessor.sendMesoPayment(buyer, PLAYER_ID, PRICE));
    }
}
