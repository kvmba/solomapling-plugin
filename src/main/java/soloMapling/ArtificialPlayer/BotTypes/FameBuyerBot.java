package soloMapling.ArtificialPlayer.BotTypes;

import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.processor.npc.DueyProcessor;
import org.gms.extension.event.CharacterFameEvent;
import org.gms.server.Trade;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.BotChatterSystem.BotChatter;
import soloMapling.ArtificialPlayer.BotClientBinding;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.Environment.BotMessages;
import soloMapling.FreeMarket.FMEconomyManager;

import java.awt.Point;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.concurrent.ThreadLocalRandom;

import static soloMapling.ArtificialPlayer.BotTypes.FameMerchantBot.ADVERTISEMENT_INTERVAL_MS;
import static soloMapling.ArtificialPlayer.BotTypes.FameMerchantBot.MAX_FAME;
import static soloMapling.ArtificialPlayer.BotTypes.FameMerchantBot.PRICE_REFRESH_INTERVAL_MS;
import static soloMapling.ArtificialPlayer.BotTypes.FameMerchantBot.TRADE_TIMEOUT_MS;
import static soloMapling.ArtificialPlayer.BotTypes.FameMerchantBot.tradeLock;

public final class FameBuyerBot extends TownWandererBot {
    private static final int DROP_RANGE = 300;
    private static final long TRADE_POLL_MS = 250;
    private static final long MAIL_RETRY_MS = 5_000;
    static final int ADVERTISEMENT_VARIANTS = 12;

    private record Payment(int playerId, int price) {}
    private record Offer(Payment payment, Trade trade, long deadline) {}

    private final Clock clock;
    private final ArrayDeque<Payment> pending = new ArrayDeque<>();
    private final ArrayDeque<Payment> mail = new ArrayDeque<>();
    private Offer offer;
    private int price;
    private long nextPriceRefreshAt;
    private long nextAdvertisementAt;
    private long nextMailAttemptAt;

    public FameBuyerBot(Character character) {
        this(character, buyingPrice(), Clock.systemUTC());
    }

    FameBuyerBot(Character character, int price, Clock clock) {
        super(character);
        this.price = price;
        this.clock = clock;
        nextPriceRefreshAt = clock.millis() + PRICE_REFRESH_INTERVAL_MS;
        botType = "FameBuyerBot";
    }

    static int buyingPrice() {
        return FameMerchantBot.rollSalePrice() * ThreadLocalRandom.current().nextInt(80, 96) / 100;
    }

    public static void onFameGiven(CharacterFameEvent event) {
        if (event.delta() == 1 && CharacterStorage.getBotById(event.target().getId()) instanceof FameBuyerBot buyer
                && buyer.getChr() == event.target() && !BotHelpers.isBot(event.giver())) {
            buyer.recordPayment(event.giver().getId());
        }
    }

    // Freeze the advertised price on the host's success event. Resolve the player again on the bot tick.
    private synchronized void recordPayment(int playerId) {
        if (getRunning()) {
            pending.addLast(new Payment(playerId, price));
            requestTickWithin(0);
        }
    }

    @Override
    public boolean isAvailableForAmbientActions() {
        return getRunning() && state == BotState.RUNNING && getChr().getTrade() == null
                && super.isAvailableForAmbientActions();
    }

    @Override
    public synchronized void declineTradePolitely(Character inviter) {
        // A delayed generic decline could close a later outgoing payment.
        Trade incoming = getChr().getTrade();
        if (incoming != null && incoming.getPartner() != null && incoming.getPartner() == inviter.getTrade()) {
            Trade.declineTrade(getChr());
            SocialCommands.BotReplyWhisper(getChr(), inviter, BotMessages.get("fame_buyer.direct"));
        }
    }

    @Override
    public synchronized void updateState() {
        if (!getRunning()) {
            return;
        }
        long now = clock.millis();
        long overdueMs = now - nextPriceRefreshAt;
        if (overdueMs >= 0) {
            int previous = price;
            do {
                price = buyingPrice();
            } while (price == previous);
            nextPriceRefreshAt = now + PRICE_REFRESH_INTERVAL_MS - overdueMs % PRICE_REFRESH_INTERVAL_MS;
        }
        if (offer != null) {
            updateOffer(now);
        }
        while (!pending.isEmpty()) {
            pay(pending.removeFirst(), now);
        }
        if (!mail.isEmpty()) {
            deliverMail(now);
        }
        if (offer != null) {
            requestTickWithin(TRADE_POLL_MS);
            return;
        }
        super.updateState();
    }

    @Override
    protected void updateTownRoutine() {
        super.updateTownRoutine();
        if (getChr().getFame() >= MAX_FAME || !isAvailableForAmbientActions() || !checkMainPlayersOnMap()) {
            return;
        }
        long now = clock.millis();
        if (now >= nextAdvertisementAt) {
            int variant = ThreadLocalRandom.current().nextInt(1, ADVERTISEMENT_VARIANTS + 1);
            SocialCommands.BotFullChat(getChr(), BotMessages.get("fame_buyer.advertise_" + variant,
                    FMEconomyManager.formatPriceToShorthand(price)));
            nextAdvertisementAt = now + ADVERTISEMENT_INTERVAL_MS;
        }
        requestTickWithin(nextAdvertisementAt - now);
    }

    private boolean sameChannel(Character player) {
        return player != null && player.isLoggedInWorld()
                && player.getClient().getChannel() == getChr().getClient().getChannel();
    }

    private void pay(Payment payment, long now) {
        Character bot = getChr();
        Character player = bot.getWorldServer().getPlayerStorage().getCharacterById(payment.playerId());
        if (sameChannel(player)) {
            MapleMap map = bot.getMap();
            if (map == player.getMap() && !player.isChangingMaps()) {
                Point position = player.getPosition();
                if (position.distanceSq(bot.getPosition()) <= DROP_RANGE * DROP_RANGE
                        && map.spawnOwnerOnlyMesoDrop(bot, player, payment.price(), position) != null) {
                    SocialCommands.BotReplyWhisper(bot, player, BotMessages.get("fame_buyer.dropped", payment.price()));
                    return;
                }
            }
            if (offer == null && invite(player, payment, now)) {
                return;
            }
        }
        mail.addLast(payment);
    }

    private boolean invite(Character player, Payment payment, long now) {
        Character bot = getChr();
        Client client = player.getClient();
        if (bot.getTrade() != null || !client.tryacquireClient()) {
            return false;
        }
        try {
            if (player.getTrade() != null || !player.isAlive() || player.isChangingMaps()) {
                return false;
            }
            // The host builds the inviter's start packet using client.getPlayer(), even for a bot.
            BotClientBinding.runWithBoundPlayer(bot, () -> Trade.inviteTrade(bot, player));
            Trade trade = bot.getTrade();
            if (trade == null) {
                return false;
            }
            if (trade.getPartner() == null) {
                Trade.cancelTrade(bot, Trade.TradeResult.NO_RESPONSE);
                return false;
            }
            if (trade.getPartner() != player.getTrade()) {
                return false;
            }
            offer = new Offer(payment, trade, now + TRADE_TIMEOUT_MS);
            state = BotState.TRADING;
            BotChatter.release(bot);
            BotWanderSystem.stop(bot);
            GCMovement.disable(bot);
            return true;
        } finally {
            client.releaseClient();
        }
    }

    private void updateOffer(long now) {
        Trade trade = offer.trade();
        Trade receipt = trade.getPartner();
        Character player = receipt.getChr();
        if (!sameChannel(player)) {
            cancelAndMail();
            return;
        }
        Client client = player.getClient();
        if (!client.tryacquireClient()) {
            return;
        }
        try {
            synchronized (tradeLock(trade, receipt)) {
                if (now >= offer.deadline() || getChr().getTrade() != trade || player.getTrade() != receipt) {
                    cancelAndMail();
                } else if (trade.isFullTrade()) {
                    settleOffer(trade, receipt);
                }
            }
        } finally {
            client.releaseClient();
        }
    }

    private void settleOffer(Trade trade, Trade receipt) {
        if (trade.getMeso() == 0) {
            trade.setMesoBot(offer.payment().price());
            trade.chat(BotMessages.get("fame_buyer.trade", offer.payment().price()));
        }
        if (!receipt.isLocked()) {
            return;
        }
        // Confirm second. An empty return offer prevents the player losing items or mesos.
        if (receipt.getMeso() == 0 && receipt.getItems().isEmpty() && Trade.tryCompleteTrade(getChr())) {
            offer = null;
            state = BotState.RUNNING;
        } else {
            cancelAndMail();
        }
    }

    private void cancelAndMail() {
        Trade trade = offer.trade();
        Trade receipt = trade.getPartner();
        synchronized (tradeLock(trade, receipt)) {
            if (getChr().getTrade() == trade) {
                if (receipt.getChr().getTrade() == receipt) {
                    Trade.cancelTrade(getChr(), Trade.TradeResult.PARTNER_CANCEL);
                } else {
                    // The player already detached. Host cancellation would clear their new trade.
                    getChr().setTrade(null);
                }
            }
        }
        mail.addLast(offer.payment());
        offer = null;
        state = BotState.RUNNING;
    }

    private void deliverMail(long now) {
        if (now >= nextMailAttemptAt) {
            while (!mail.isEmpty()) {
                Payment payment = mail.removeFirst();
                if (!DueyProcessor.sendMesoPayment(getChr(), payment.playerId(), payment.price())) {
                    mail.addFirst(payment);
                    nextMailAttemptAt = now + MAIL_RETRY_MS;
                    break;
                }
            }
        }
        if (!mail.isEmpty()) {
            requestTickWithin(nextMailAttemptAt - now);
        }
    }

    @Override
    public synchronized void stopScheduledTask() {
        if (offer != null) {
            cancelAndMail();
        }
        mail.addAll(pending);
        pending.clear();
        nextMailAttemptAt = 0;
        deliverMail(clock.millis());
        state = BotState.IDLE;
        super.stopScheduledTask();
    }
}
