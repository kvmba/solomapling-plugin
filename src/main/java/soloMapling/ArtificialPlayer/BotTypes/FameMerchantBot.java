package soloMapling.ArtificialPlayer.BotTypes;

import org.gms.client.Character;
import org.gms.server.Trade;
import soloMapling.ArtificialPlayer.BotChatterSystem.BotChatter;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotTradeSystem.BotTradeLogic;
import soloMapling.ArtificialPlayer.BotTradeSystem.BotTradeQueue;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.Environment.BotMessages;
import soloMapling.FreeMarket.FMEconomyManager;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static java.util.concurrent.TimeUnit.DAYS;
import static java.util.concurrent.TimeUnit.HOURS;
import static java.util.concurrent.TimeUnit.MINUTES;

public final class FameMerchantBot extends TownWandererBot {
    public static final int MIN_SELLER_LEVEL = 15;
    static final int MAX_FAME = 30_000;
    private static final int MIN_PRICE = 100_000;
    private static final int PRICE_STEP = 10_000;
    private static final int PRICE_OPTIONS = 6;
    static final long PRICE_REFRESH_INTERVAL_MS = HOURS.toMillis(2);
    private static final long DAILY_COOLDOWN_MS = DAYS.toMillis(1);
    private static final long BUYER_COOLDOWN_MS = DAYS.toMillis(30);
    static final long TRADE_TIMEOUT_MS = 60_000;
    static final long ADVERTISEMENT_INTERVAL_MS = 5_000;
    private static final long SOLD_OUT_REMINDER_INTERVAL_MS = MINUTES.toMillis(5);
    static final int ADVERTISEMENT_VARIANTS = 100;

    private final Clock clock;
    // Generated merchants have no persistent character row for the host's famelog.
    private final Map<Integer, Long> buyerCooldownUntil = new HashMap<>();
    private int price;
    private long nextPriceRefreshAt;
    private long nextSaleAt;
    private long nextAdvertisementAt;
    private Trade quotedTrade;
    private int quotedPrice;
    private long tradeDeadline;

    public FameMerchantBot(Character character) {
        this(character, rollSalePrice(), Clock.systemUTC());
    }

    static int rollSalePrice() {
        return MIN_PRICE + ThreadLocalRandom.current().nextInt(PRICE_OPTIONS) * PRICE_STEP;
    }

    FameMerchantBot(Character character, int price, Clock clock) {
        super(character);
        this.price = price;
        this.clock = clock;
        nextPriceRefreshAt = clock.millis() + PRICE_REFRESH_INTERVAL_MS;
        botType = "FameMerchantBot";
    }

    @Override
    public boolean handlesTrades() {
        return getRunning();
    }

    @Override
    public boolean isAvailableForAmbientActions() {
        return getRunning() && state == BotState.RUNNING && getChr().getTrade() == null
                && super.isAvailableForAmbientActions();
    }

    @Override
    public synchronized void updateState() {
        Character seller = getChr();
        // The invite queue publishes the host's newly linked trade to this tick.
        BotTradeQueue trades = BotTradeQueue.getInstance();
        boolean invited = trades.hasPendingTrades(seller);
        Trade sale = seller.getTrade();
        if (invited && sale == null) {
            trades.discardClosedTrade(seller);
        }
        if (state == BotState.TRADING && quotedTrade != sale) {
            quotedTrade = null;
            state = BotState.RUNNING;
        }
        long now = clock.millis();
        long overdueMs = now - nextPriceRefreshAt;
        if (overdueMs >= 0) {
            // Draw from the other price points, skipping the current price.
            int candidate = MIN_PRICE + ThreadLocalRandom.current().nextInt(PRICE_OPTIONS - 1) * PRICE_STEP;
            price = candidate < price ? candidate : candidate + PRICE_STEP;
            // Keep the next deadline on schedule even if this tick arrived late.
            nextPriceRefreshAt = now + PRICE_REFRESH_INTERVAL_MS - overdueMs % PRICE_REFRESH_INTERVAL_MS;
        }
        Trade payment = sale == null ? null : sale.getPartner();
        if (getRunning() && payment != null && (invited || sale == quotedTrade)) {
            if (sale != quotedTrade) {
                BotChatter.release(seller);
                BotWanderSystem.stop(seller);
                GCMovement.disable(seller);
            }
            updateTrade(sale, payment, now);
            return;
        }
        super.updateState();
    }

    @Override
    protected void updateTownRoutine() {
        super.updateTownRoutine();
        Character seller = getChr();
        if (seller.getLevel() < MIN_SELLER_LEVEL || !isAvailableForAmbientActions() || !checkMainPlayersOnMap()) {
            return;
        }

        long now = clock.millis();
        if (now >= nextAdvertisementAt) {
            int variant = ThreadLocalRandom.current().nextInt(1, ADVERTISEMENT_VARIANTS + 1);
            String shorthand = FMEconomyManager.formatPriceToShorthand(price, 0);
            boolean soldOut = now < nextSaleAt;
            String stateKey = soldOut ? "fame_merchant.tomorrow_" : "fame_merchant.advertise_";
            SocialCommands.BotFullChat(seller, BotMessages.get(stateKey + variant, shorthand));
            now = clock.millis();
            nextAdvertisementAt = soldOut ? Math.min(now + SOLD_OUT_REMINDER_INTERVAL_MS, nextSaleAt)
                    : now + ADVERTISEMENT_INTERVAL_MS;
        }
        requestTickWithin(nextAdvertisementAt - now);
    }

    private void updateTrade(Trade sale, Trade payment, long now) {
        Character seller = getChr();
        Character buyer = payment.getChr();
        synchronized (tradeLock(sale, payment)) {
            if (seller.getTrade() != sale || buyer.getTrade() != payment || payment.getPartner() != sale) {
                return;
            }
            if (buyer.getMap() != seller.getMap() || BotHelpers.isBot(buyer)) {
                BotTradeLogic.clearTradeRequest(seller);
                Trade.cancelTrade(seller, Trade.TradeResult.PARTNER_CANCEL);
                return;
            }

            boolean opening = sale != quotedTrade;
            if (opening) {
                if (sale.isFullTrade()) {
                    BotTradeLogic.clearTradeRequest(seller);
                } else if (!BotTradeLogic.checkTradeQueue(seller) || !sale.isFullTrade()) {
                    return;
                }
                quotedTrade = sale;
                quotedPrice = price;
                tradeDeadline = now + TRADE_TIMEOUT_MS;
                state = BotState.TRADING;
            }

            String refusal = refusalReason(buyer, now);
            if (refusal != null) {
                decline(buyer, BotMessages.get(refusal));
                return;
            }
            if (now >= tradeDeadline) {
                decline(buyer, BotMessages.get("fame_merchant.timed_out"));
                return;
            }
            if (opening) {
                sale.chat(BotMessages.get("fame_merchant.quote", quotedPrice));
            }
            if (payment.isLocked()) {
                confirmSale(sale, payment, buyer, now);
            }
        }
    }

    private String refusalReason(Character buyer, long now) {
        if (getChr().getLevel() < MIN_SELLER_LEVEL) {
            return "fame_merchant.too_low";
        }
        if (now < nextSaleAt) {
            return "fame_merchant.daily_limit";
        }
        if (now < buyerCooldownUntil.getOrDefault(buyer.getId(), 0L)) {
            return "fame_merchant.buyer_limit";
        }
        if (buyer.getFame() >= MAX_FAME) {
            return "fame_merchant.at_cap";
        }
        return null;
    }

    private void confirmSale(Trade sale, Trade payment, Character buyer, long now) {
        int tradePrice = quotedPrice;
        if (payment.getMeso() != tradePrice || !payment.getItems().isEmpty()) {
            decline(buyer, BotMessages.get("fame_merchant.exact_payment", tradePrice));
            return;
        }
        // Confirm second, after the buyer's offer is locked. The host runs this callback
        // synchronously only after the trade passes its settlement checks.
        sale.setTradeResultCallback(result -> {
            if (result == Trade.TradeResult.SUCCESSFUL) {
                deliverFame(sale, buyer, now, tradePrice);
            }
        });
        Trade.completeTrade(getChr());
    }

    private void deliverFame(Trade sale, Character buyer, long now, int tradePrice) {
        // Check the host's settled escrow, even though we already checked the locked offer.
        int paid = sale.getExchangeMesos();
        Character seller = getChr();
        if (paid != tradePrice) {
            if (paid > 0) {
                buyer.gainMeso(paid, false, true, false);
            }
            SocialCommands.BotReplyWhisper(seller, buyer, BotMessages.get("fame_merchant.exact_payment", tradePrice));
            return;
        }

        // Artificial trade participants settle through the callback, so credit the normal net
        // proceeds here before giving fame.
        int proceeds = paid - Trade.getFee(paid);
        seller.gainMeso(proceeds, false, false, false);
        // Another source may have put the buyer at the server's fame cap while settling.
        if (!buyer.gainFame(1, seller, 1)) {
            seller.gainMeso(-proceeds, false, false, false);
            buyer.gainMeso(paid, false, true, false);
            SocialCommands.BotReplyWhisper(seller, buyer, BotMessages.get("fame_merchant.refunded"));
            return;
        }

        nextSaleAt = now + DAILY_COOLDOWN_MS;
        nextAdvertisementAt = now + SOLD_OUT_REMINDER_INTERVAL_MS;
        buyerCooldownUntil.values().removeIf(until -> until <= now);
        buyerCooldownUntil.put(buyer.getId(), now + BUYER_COOLDOWN_MS);
        SocialCommands.BotReplyWhisper(seller, buyer, BotMessages.get("fame_merchant.success"));
    }

    private void decline(Character buyer, String message) {
        Trade.cancelTrade(getChr(), Trade.TradeResult.PARTNER_CANCEL);
        SocialCommands.BotReplyWhisper(getChr(), buyer, message);
    }

    // GMS083 uses the lower character ID's Trade monitor for both confirmation and cancellation.
    static Trade tradeLock(Trade sale, Trade payment) {
        return sale.getChr().getId() < payment.getChr().getId() ? sale : payment;
    }

    @Override
    public synchronized void stopScheduledTask() {
        Character seller = getChr();
        Trade sale = seller.getTrade();
        if (sale != null) {
            Trade payment = sale.getPartner();
            synchronized (payment == null ? sale : tradeLock(sale, payment)) {
                if (seller.getTrade() == sale) {
                    Trade.cancelTrade(seller, Trade.TradeResult.PARTNER_CANCEL);
                }
            }
        }
        BotTradeLogic.clearTradeRequest(seller);
        quotedTrade = null;
        state = BotState.IDLE;
        super.stopScheduledTask();
    }
}
