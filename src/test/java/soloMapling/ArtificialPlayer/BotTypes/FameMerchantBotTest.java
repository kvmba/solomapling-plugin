package soloMapling.ArtificialPlayer.BotTypes;

import org.gms.client.Character;
import org.gms.client.inventory.Inventory;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.manager.ServerManager;
import org.gms.property.ServiceProperty;
import org.gms.server.Trade;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotTypeManager;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotGrindSystem.MapMobIndex;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotTradeSystem.BotTradeQueue;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.Environment.BotMessages;
import soloMapling.Environment.EnvironmentManager;
import soloMapling.Environment.PlatformPlacement;
import soloMapling.FreeMarket.FMEconomyManager;
import soloMapling.server.BotTickService;
import soloMapling.server.SoloMaplingUtilities;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static java.util.concurrent.TimeUnit.DAYS;
import static java.util.concurrent.TimeUnit.HOURS;
import static java.util.concurrent.TimeUnit.MINUTES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FameMerchantBotTest {
    private static final int SELLER_ID = 28_071;
    private static final int PRICE = 150_000;
    private static final long START = DAYS.toMillis(100);

    private final AtomicReference<Trade> sellerTrade = new AtomicReference<>();
    private final AtomicReference<Trade.TradeResultCallback> settlementCallback = new AtomicReference<>();
    private final Clock clock = mock(Clock.class);
    private Character seller;
    private FameMerchantBot bot;
    private MockedStatic<ServerManager> host;
    private MockedStatic<Trade> trades;
    private MockedStatic<GCMovement> movement;
    private MockedStatic<BotWanderSystem> wander;
    private MockedStatic<SocialCommands> chat;
    private Trade.TradeResult result;
    private MapleMap town;

    @BeforeEach
    void setUp() {
        ApplicationContext context = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        ServiceProperty properties = mock(ServiceProperty.class);
        when(properties.getLanguage()).thenReturn("en-US");
        when(context.getBean(ServiceProperty.class)).thenReturn(properties);
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        when(context.getBean(anyString(), eq(MessageSource.class))).thenReturn(messages);
        host = mockStatic(ServerManager.class);
        host.when(ServerManager::getApplicationContext).thenReturn(context);

        seller = mock(Character.class);
        when(seller.getId()).thenReturn(SELLER_ID);
        when(seller.getName()).thenReturn("Fame seller");
        when(seller.getLevel()).thenReturn(15);
        when(seller.getMapId()).thenReturn(100_000_000);
        town = mock(MapleMap.class);
        Inventory equipment = mock(Inventory.class);
        when(seller.getMap()).thenReturn(town);
        when(seller.getInventory(InventoryType.EQUIPPED)).thenReturn(equipment);
        when(seller.getTrade()).thenAnswer(invocation -> sellerTrade.get());
        when(clock.millis()).thenReturn(START);

        bot = new FameMerchantBot(seller, PRICE, clock);
        CharacterStorage.addActiveBot(SELLER_ID, bot);
        bot.setRunning(true);

        movement = mockStatic(GCMovement.class);
        wander = mockStatic(BotWanderSystem.class);
        chat = mockStatic(SocialCommands.class);
        trades = mockStatic(Trade.class);
        trades.when(() -> Trade.getFee(anyLong())).thenCallRealMethod();
        trades.when(() -> Trade.cancelTrade(seller, Trade.TradeResult.PARTNER_CANCEL))
                .thenAnswer(invocation -> {
                    sellerTrade.set(null);
                    return null;
                });
        trades.when(() -> Trade.completeTrade(seller)).thenAnswer(invocation -> {
            settlementCallback.getAndSet(null).onTradeResult(result);
            sellerTrade.set(null);
            return null;
        });
    }

    @AfterEach
    void tearDown() {
        if (chat != null) {
            chat.close();
        }
        if (wander != null) {
            wander.close();
        }
        if (movement != null) {
            movement.close();
        }
        if (trades != null) {
            trades.close();
        }
        if (host != null) {
            host.close();
        }
        CharacterStorage.removeActiveBot(SELLER_ID);
        BotTradeQueue.getInstance().forgetBot(SELLER_ID);
    }

    @Test
    void onlyDeliversAfterTheBuyerLocksAndTheHostSettles() {
        Character buyer = buyer(7051);
        Trade sale = invite(buyer, PRICE);
        Trade payment = sale.getPartner();
        when(payment.isLocked()).thenReturn(false);
        bot.updateState();
        trades.verify(() -> Trade.visitTrade(seller, buyer));
        verify(sale).chat(BotMessages.get("fame_merchant.quote", PRICE));
        trades.verify(() -> Trade.completeTrade(seller), never());
        verify(buyer, never()).gainFame(1, seller, 1);

        when(payment.isLocked()).thenReturn(true);
        settle(sale, Trade.TradeResult.UNSUCCESSFUL);
        verify(buyer, never()).gainFame(1, seller, 1);

        settle(invite(buyer, PRICE), Trade.TradeResult.SUCCESSFUL);
        bot.updateState();
        var settlement = inOrder(seller, buyer);
        settlement.verify(seller).gainMeso(148_800, false, false, false);
        settlement.verify(buyer).gainFame(1, seller, 1);
    }

    @Test
    void refreshesTheAdvertisedPriceAfterTwoHoursAndHonorsAnOpenQuote() {
        long refreshAt = START + HOURS.toMillis(2);
        Character buyer = buyer(7051);
        Trade sale = invite(buyer, PRICE);
        Trade payment = sale.getPartner();
        when(payment.isLocked()).thenReturn(false);
        when(clock.millis()).thenReturn(refreshAt - 1);
        bot.updateState();
        verify(sale).chat(BotMessages.get("fame_merchant.quote", PRICE));

        when(clock.millis()).thenReturn(refreshAt);
        when(payment.isLocked()).thenReturn(true);
        settle(sale, Trade.TradeResult.SUCCESSFUL);
        verify(buyer).gainFame(1, seller, 1);

        when(town.hasRealPlayers()).thenReturn(true);
        when(clock.millis()).thenReturn(refreshAt + MINUTES.toMillis(5));
        bot.updateState();
        var advertisement = ArgumentCaptor.forClass(String.class);
        chat.verify(() -> SocialCommands.BotFullChat(eq(seller), advertisement.capture()));
        String message = advertisement.getValue();
        assertTrue(prices().anyMatch(
                price -> price != PRICE && isAdvertisement(message, "fame_merchant.tomorrow_", price)),
                () -> "Unexpected advertisement after refresh: " + message);
    }

    @Test
    void quotesNewPricesOnScheduleAfterALateTick() {
        Character buyer = buyer(7051);
        when(clock.millis()).thenReturn(START + HOURS.toMillis(2) + 30_000);
        int firstPrice = quotedPrice(openTrade(buyer));
        assertNotEquals(PRICE, firstPrice);

        sellerTrade.set(null);
        when(clock.millis()).thenReturn(START + HOURS.toMillis(4));
        assertNotEquals(firstPrice, quotedPrice(openTrade(buyer)));
    }

    @Test
    void rejectsWrongAmountsAndItemsWithoutConfirming() {
        Character buyer = buyer(7051);
        for (int amount : List.of(PRICE - 1, PRICE + 1)) {
            invite(buyer, amount);
            bot.updateState();
            assertNull(sellerTrade.get());
        }
        Trade saleWithItem = invite(buyer, PRICE);
        Item item = mock(Item.class);
        when(saleWithItem.getPartner().getItems()).thenReturn(List.of(item));
        bot.updateState();

        assertNull(sellerTrade.get());
        trades.verify(() -> Trade.completeTrade(seller), never());
        verify(buyer, never()).gainFame(1, seller, 1);
    }

    @Test
    void doesNotGrantFameWhenTheHostSettlesWithoutPayment() {
        Character buyer = buyer(7051);
        settle(invite(buyer, PRICE), Trade.TradeResult.SUCCESSFUL, 0);
        verify(buyer, never()).gainFame(1, seller, 1);

        settle(invite(buyer, PRICE), Trade.TradeResult.SUCCESSFUL);
        verify(buyer).gainFame(1, seller, 1);
    }

    @Test
    void cooldownAppliesToTheSellerAndToTheBuyersCharacterId() {
        Character buyer = buyer(7051);
        settle(invite(buyer, PRICE), Trade.TradeResult.SUCCESSFUL);

        Character other = buyer(7052);
        when(clock.millis()).thenReturn(START + DAYS.toMillis(1) - 1);
        invite(other, PRICE);
        bot.updateState();
        assertNull(sellerTrade.get());
        verify(other, never()).gainFame(1, seller, 1);

        when(clock.millis()).thenReturn(START + DAYS.toMillis(1));
        Character reconnected = buyer(7051);
        invite(reconnected, PRICE);
        bot.updateState();
        assertNull(sellerTrade.get());
        verify(reconnected, never()).gainFame(1, seller, 1);

        settleAtQuotedPrice(other);
        verify(other).gainFame(1, seller, 1);

        when(clock.millis()).thenReturn(START + DAYS.toMillis(30));
        settleAtQuotedPrice(reconnected);
        verify(reconnected).gainFame(1, seller, 1);
    }

    @Test
    void refundsPaymentIfTheBuyerReachesTheFameCapDuringSettlement() {
        Character buyer = buyer(7051);
        when(buyer.gainFame(1, seller, 1)).thenReturn(false);
        settle(invite(buyer, PRICE), Trade.TradeResult.SUCCESSFUL);
        verify(seller).gainMeso(-148_800, false, false, false);
        verify(buyer).gainMeso(PRICE, false, true, false);

        Character other = buyer(7052);
        settle(invite(other, PRICE), Trade.TradeResult.SUCCESSFUL);
        verify(other).gainFame(1, seller, 1);
    }

    @Test
    void stopsRoamingForTheTradeAndResumesWhenItCloses() {
        bot.updateState();
        wander.verify(() -> BotWanderSystem.start(seller));
        when(GCMovement.isTraveling(seller)).thenReturn(true);
        Character buyer = buyer(7051);
        Trade sale = invite(buyer, PRICE);
        when(sale.getPartner().isLocked()).thenReturn(false);
        bot.updateState();
        wander.verify(() -> BotWanderSystem.stop(seller));
        movement.verify(() -> GCMovement.disable(seller));
        bot.updateState();
        wander.verify(() -> BotWanderSystem.start(seller), times(1));

        when(GCMovement.isTraveling(seller)).thenReturn(false);
        sellerTrade.set(null);
        bot.updateState();
        wander.verify(() -> BotWanderSystem.start(seller), times(2));
    }

    @Test
    void discardsAnInvitationCanceledBeforeTheMerchantAnswers() {
        invite(buyer(7051), PRICE);
        sellerTrade.set(null);
        bot.updateState();
        assertFalse(BotTradeQueue.getInstance().hasPendingTrades(seller));
        wander.verify(() -> BotWanderSystem.start(seller));
    }

    @Test
    void onlyConvertsFillersToScrollBotsWhenReloadingTownPopulation() {
        bot.updateState();
        assertTrue(bot.isAvailableForAmbientActions());
        int fillerId = SELLER_ID + 1;
        Character filler = mock(Character.class);
        when(filler.getId()).thenReturn(fillerId);
        BotSM fillerBot = mock(BotSM.class);
        when(fillerBot.isAvailableForAmbientActions()).thenReturn(true);
        CharacterStorage.addActiveBot(fillerId, fillerBot);

        try (var maps = mockStatic(PlatformPlacement.class);
             var types = mockStatic(BotTypeManager.class)) {
            int mapId = seller.getMapId();
            maps.when(() -> PlatformPlacement.getAllCharsOnMap(mapId)).thenReturn(List.of(seller, filler));
            EnvironmentManager.convertRandomIdleBotsToScrollBots(mapId, 2);
            types.verify(() -> BotTypeManager.setAndStartBots(List.of(fillerId), BotTypeManager.BotType.SCROLL_BOT));
        } finally {
            CharacterStorage.removeActiveBot(fillerId);
        }
    }

    @Test
    void followsTheTownPortalRouteAndKeepsItsHomeTown() {
        int home = 100_000_000;
        int nextMap = 100_000_100;
        movement.when(() -> GCMovement.mapsWithinHops(home, 1)).thenReturn(List.of(nextMap));

        try (var maps = mockStatic(MapMobIndex.class);
             var chance = mockStatic(SoloMaplingUtilities.class)) {
            maps.when(() -> MapMobIndex.isTown(nextMap)).thenReturn(true);
            chance.when(() -> SoloMaplingUtilities.rollChanceInverse(12)).thenReturn(true);

            bot.updateState();
            wander.verify(() -> BotWanderSystem.start(seller));
            wander.when(() -> BotWanderSystem.isWandering(seller)).thenReturn(true);
            bot.updateState();
            bot.updateState();

            movement.verify(() -> GCMovement.travel(seller, nextMap));
            wander.verify(() -> BotWanderSystem.stop(seller));
            wander.when(() -> BotWanderSystem.isWandering(seller)).thenReturn(false);
            MapleMap destination = mock(MapleMap.class);
            when(seller.getMap()).thenReturn(destination);
            when(seller.getMapId()).thenReturn(nextMap);
            bot.updateState();
            wander.verify(() -> BotWanderSystem.start(seller), times(2));
            assertEquals(home, bot.getHomeMapId());
        }
    }

    @Test
    void stopsBeforeAdvertisingAndRoamsForTheSecondHalfOfEachTenSecondInterval() {
        bot.updateState();
        chat.verify(() -> SocialCommands.BotFullChat(eq(seller), anyString()), never());
        wander.clearInvocations();

        when(town.hasRealPlayers()).thenReturn(true);
        try (var ticks = mockStatic(BotTickService.class);
             var chance = mockStatic(SoloMaplingUtilities.class)) {
            bot.updateState();
            var order = inOrder(BotWanderSystem.class, GCMovement.class, SocialCommands.class);
            order.verify(wander, () -> BotWanderSystem.stop(seller));
            order.verify(movement, () -> GCMovement.disable(seller));
            order.verify(chat, () -> SocialCommands.BotFullChat(eq(seller), anyString()));
            ticks.verify(() -> BotTickService.requestEarlierTick(eq(SELLER_ID), any(Runnable.class), eq(5_000L)));

            when(clock.millis()).thenReturn(START + 4_999);
            bot.updateState();
            wander.verify(() -> BotWanderSystem.start(seller), never());
            assertFalse(bot.isAvailableForAmbientActions());

            when(clock.millis()).thenReturn(START + 5_000);
            bot.updateState();
            wander.verify(() -> BotWanderSystem.start(seller));
            assertTrue(bot.isAvailableForAmbientActions());

            // Queue an emote just before the next advertisement interrupts roaming.
            chance.when(() -> SoloMaplingUtilities.rollChanceInverse(5)).thenReturn(true);
            when(clock.millis()).thenReturn(START + 9_999);
            bot.updateState();
            chat.verify(() -> SocialCommands.BotFullChat(eq(seller), anyString()));

            when(clock.millis()).thenReturn(START + 10_000);
            bot.updateState();
            chat.verify(() -> SocialCommands.BotFullChat(eq(seller), anyString()), times(2));

            wander.clearInvocations();
            when(clock.millis()).thenReturn(START + 15_000);
            bot.updateState();
            wander.verify(() -> BotWanderSystem.start(seller));
        }
    }

    @Test
    void letsTheBotReachTheGroundBeforeStoppingToAdvertise() {
        when(town.hasRealPlayers()).thenReturn(true);
        movement.when(() -> GCMovement.isEnabled(seller)).thenReturn(true);
        bot.updateState();
        wander.verify(() -> BotWanderSystem.stop(seller), never());
        movement.verify(() -> GCMovement.disable(seller), never());
        chat.verify(() -> SocialCommands.BotFullChat(eq(seller), anyString()), never());

        movement.when(() -> GCMovement.isGrounded(seller)).thenReturn(true);
        movement.when(() -> GCMovement.disable(seller)).thenAnswer(invocation -> {
            movement.when(() -> GCMovement.isEnabled(seller)).thenReturn(false);
            return null;
        });
        when(clock.millis()).thenReturn(START + 300);
        bot.updateState();
        chat.verify(() -> SocialCommands.BotFullChat(eq(seller), anyString()));
        wander.verify(() -> BotWanderSystem.start(seller), never());
    }

    @Test
    void acceptsATradeWhileTheAdvertisementIsVisibleAndPausesAgainForTheSoldOutReminder() {
        when(town.hasRealPlayers()).thenReturn(true);
        bot.updateState();
        Character buyer = buyer(7051);
        settle(invite(buyer, PRICE), Trade.TradeResult.SUCCESSFUL);
        verify(buyer).gainFame(1, seller, 1);

        long reminderAt = START + MINUTES.toMillis(5);
        when(clock.millis()).thenReturn(reminderAt);
        bot.updateState();
        chat.verify(() -> SocialCommands.BotFullChat(eq(seller), anyString()), times(2));
        when(clock.millis()).thenReturn(reminderAt + 4_999);
        bot.updateState();
        wander.verify(() -> BotWanderSystem.start(seller), never());
        when(clock.millis()).thenReturn(reminderAt + 5_000);
        bot.updateState();
        wander.verify(() -> BotWanderSystem.start(seller));
    }

    @Test
    void remindsEveryFiveMinutesAfterSaleAndResumesAdvertisingAtCooldownExpiry() {
        Character buyer = buyer(7051);
        when(town.hasRealPlayers()).thenReturn(true);
        AtomicReference<String> heard = new AtomicReference<>();
        chat.when(() -> SocialCommands.BotFullChat(eq(seller), anyString())).thenAnswer(invocation -> {
            heard.set(invocation.getArgument(1));
            return null;
        });
        settle(invite(buyer, PRICE), Trade.TradeResult.SUCCESSFUL);

        for (int minutes = 5; minutes <= 10; minutes += 5) {
            long reminderAt = START + MINUTES.toMillis(minutes);
            when(clock.millis()).thenReturn(reminderAt - 1);
            bot.updateState();
            assertNull(heard.get());

            when(clock.millis()).thenReturn(reminderAt);
            bot.updateState();
            assertTrue(isAdvertisement(heard.getAndSet(null), "fame_merchant.tomorrow_", PRICE));
        }

        long nextSaleAt = START + DAYS.toMillis(1);
        when(clock.millis()).thenReturn(nextSaleAt - 1);
        bot.updateState();
        assertTrue(prices().anyMatch(price -> isAdvertisement(heard.get(), "fame_merchant.tomorrow_", price)));

        heard.set(null);
        when(clock.millis()).thenReturn(nextSaleAt);
        bot.updateState();
        assertTrue(prices().anyMatch(price -> isAdvertisement(heard.get(), "fame_merchant.advertise_", price)));
    }

    private static boolean isAdvertisement(String message, String keyPrefix, int price) {
        String shorthand = FMEconomyManager.formatPriceToShorthand(price, 0);
        return IntStream.rangeClosed(1, FameMerchantBot.ADVERTISEMENT_VARIANTS)
                .mapToObj(n -> BotMessages.get(keyPrefix + n, shorthand))
                .anyMatch(line -> line.equals(message));
    }

    private static IntStream prices() {
        return IntStream.rangeClosed(10, 15).map(units -> units * 10_000);
    }

    private Character buyer(int id) {
        Character buyer = mock(Character.class);
        MapleMap map = seller.getMap();
        when(buyer.getId()).thenReturn(id);
        when(buyer.getMap()).thenReturn(map);
        when(buyer.gainFame(1, seller, 1)).thenReturn(true);
        return buyer;
    }

    private Trade invite(Character buyer, int mesos) {
        Trade sale = mock(Trade.class);
        Trade payment = mock(Trade.class);
        sellerTrade.set(sale);
        when(sale.getChr()).thenReturn(seller);
        when(sale.getPartner()).thenReturn(payment);
        when(sale.isFullTrade()).thenReturn(false, true);
        when(buyer.getTrade()).thenReturn(payment);
        when(payment.getChr()).thenReturn(buyer);
        when(payment.getPartner()).thenReturn(sale);
        when(payment.getMeso()).thenReturn(mesos);
        when(payment.isLocked()).thenReturn(true);
        doAnswer(invocation -> {
            settlementCallback.set(invocation.getArgument(0));
            return null;
        }).when(sale).setTradeResultCallback(any(Trade.TradeResultCallback.class));
        BotTradeQueue.getInstance().addTradeRequest(seller, buyer);
        return sale;
    }

    private Trade openTrade(Character buyer) {
        Trade sale = invite(buyer, 0);
        when(sale.getPartner().isLocked()).thenReturn(false);
        bot.updateState();
        return sale;
    }

    private static int quotedPrice(Trade sale) {
        var quote = ArgumentCaptor.forClass(String.class);
        verify(sale).chat(quote.capture());
        String message = quote.getValue();
        return prices().filter(amount -> BotMessages.get("fame_merchant.quote", amount).equals(message))
                .findFirst().orElseThrow(() -> new AssertionError("Unexpected quote: " + message));
    }

    private void settleAtQuotedPrice(Character buyer) {
        Trade sale = openTrade(buyer);
        Trade payment = sale.getPartner();
        int price = quotedPrice(sale);
        when(payment.getMeso()).thenReturn(price);
        when(payment.isLocked()).thenReturn(true);
        settle(sale, Trade.TradeResult.SUCCESSFUL, price);
    }

    private void settle(Trade sale, Trade.TradeResult result) {
        settle(sale, result, PRICE);
    }

    private void settle(Trade sale, Trade.TradeResult result, int settledMesos) {
        when(sale.getExchangeMesos()).thenReturn(settledMesos);
        this.result = result;
        bot.updateState();
        assertNull(sellerTrade.get());
    }
}
