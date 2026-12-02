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

public final class FameMerchantBot extends TownWandererBot {
    public static final int MIN_SELLER_LEVEL = 15;
    private static final int MAX_FAME = 30_000;
    private static final long DAILY_COOLDOWN_MS = DAYS.toMillis(1);
    private static final long BUYER_COOLDOWN_MS = DAYS.toMillis(30);
    private static final long TRADE_TIMEOUT_MS = 60_000;

    private final int price;
    private final Clock clock;
    // Generated merchants have no persistent character row for the host's famelog.
    private final Map<Integer, Long> buyerCooldownUntil = new HashMap<>();
    private long nextSaleAt;
    private long nextAdvertisementAt;
    private Trade quotedTrade;
    private long tradeDeadline;

    public FameMerchantBot(Character character) {
        this(character, ThreadLocalRandom.current().nextInt(10, 26) * 10_000, Clock.systemUTC());
    }

    FameMerchantBot(Character character, int price, Clock clock) {
        super(character);
        this.price = price;
        this.clock = clock;
        nextAdvertisementAt = clock.millis() + ThreadLocalRandom.current().nextLong(10_000, 60_001);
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
        long now = clock.millis();
        if (now >= nextAdvertisementAt && seller.getLevel() >= MIN_SELLER_LEVEL
                && isAvailableForAmbientActions() && checkMainPlayersOnMap()) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            String shorthand = FMEconomyManager.formatPriceToShorthand(price, 0);
            String stateKey = now < nextSaleAt ? "fame_merchant.tomorrow_" : "fame_merchant.advertise_";
            SocialCommands.BotFullChat(seller,
                    BotMessages.get(stateKey + random.nextInt(1, 4), shorthand));
            nextAdvertisementAt = now + random.nextLong(120_000, 240_001);
        }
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
                sale.chat(BotMessages.get("fame_merchant.quote", price));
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
        if (payment.getMeso() != price || !payment.getItems().isEmpty()) {
            decline(buyer, BotMessages.get("fame_merchant.exact_payment", price));
            return;
        }
        // Confirm second, after the buyer's offer is locked. The host runs this callback
        // synchronously only after the trade passes its settlement checks.
        sale.setTradeResultCallback(result -> {
            if (result == Trade.TradeResult.SUCCESSFUL) {
                deliverFame(sale, buyer, now);
            }
        });
        Trade.completeTrade(getChr());
    }

    private void deliverFame(Trade sale, Character buyer, long now) {
        // Check the host's settled escrow, even though we already checked the locked offer.
        int paid = sale.getExchangeMesos();
        Character seller = getChr();
        if (paid != price) {
            if (paid > 0) {
                buyer.gainMeso(paid, false, true, false);
            }
            SocialCommands.BotReplyWhisper(seller, buyer, BotMessages.get("fame_merchant.exact_payment", price));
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
        nextAdvertisementAt = now + ThreadLocalRandom.current().nextLong(30_000, 90_001);
        buyerCooldownUntil.values().removeIf(until -> until <= now);
        buyerCooldownUntil.put(buyer.getId(), now + BUYER_COOLDOWN_MS);
        SocialCommands.BotReplyWhisper(seller, buyer, BotMessages.get("fame_merchant.success"));
    }

    private void decline(Character buyer, String message) {
        Trade.cancelTrade(getChr(), Trade.TradeResult.PARTNER_CANCEL);
        SocialCommands.BotReplyWhisper(getChr(), buyer, message);
    }

    // GMS083 uses the lower character ID's Trade monitor for both confirmation and cancellation.
    private static Trade tradeLock(Trade sale, Trade payment) {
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
