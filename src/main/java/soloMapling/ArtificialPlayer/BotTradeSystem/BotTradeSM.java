package soloMapling.ArtificialPlayer.BotTradeSystem;

import org.gms.client.Character;
import org.gms.client.inventory.Equip;
import org.gms.client.inventory.Item;
import org.gms.server.Trade;
import soloMapling.ArtificialPlayer.BotBlockList;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.server.BotTiming;
import soloMapling.Environment.BotMessages;
import soloMapling.Environment.SoloMaplingLanguageConfig;

import java.util.List;

import static soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands.BotEmote;
import static soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands.BotSpeak;
import static soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands.BotSpeakPlain;
import static soloMapling.ArtificialPlayer.BotHelpers.convertItemIdToName;
import static soloMapling.ArtificialPlayer.BotHelpers.isUnusableItem;
import static soloMapling.ArtificialPlayer.BotTradeSystem.BotTradeCommands.getTradePartnerCharacter;
import static soloMapling.DebugUtilities.debugprint;
import static soloMapling.FreeMarket.FMEconomyManager.formatChinesePrice;
import static soloMapling.FreeMarket.FMEconomyManager.formatPriceToShorthand;
import static soloMapling.itemPool.ItemUtilities.isEquip;

public class BotTradeSM {

    public enum TradeState {
        INITIALIZE,
        WAITING_RESPONSE,
        RESPONDING,
        AWAITING_CONFIRMATION,
        CONFIRMING,
        CONFIRMED_LOCKED,
        CLEANUP,
        COMPLETED,
        TIMED_OUT,
        DECLINE,
    }

    public enum TradeMode {
        SELLING,
        BUYING,
        NULL
    }

    private BotSM parentSM;
    private boolean offerAccepted = false;
    private boolean tradeComplete = false;
    private TradeMode tradeMode = TradeMode.NULL;
    private Trade.TradeResult lastTradeResult = null;


    protected BotTradeSM.TradeState tradeState;

    private long startTime;
    private long endTime;
    private long timeoutSeconds = 60;

    public BotTradeSM(BotSM parent) {
        this(parent, TradeMode.SELLING);
    }

    public BotTradeSM(BotSM parent, TradeMode mode) {
        this.parentSM = parent;
        this.tradeMode = mode;
        setTradeState(TradeState.INITIALIZE);
        setTradeStartTime();
    }

    protected void setTradeStartTime() {
        startTime = System.currentTimeMillis();
    }

    private BotSM getParent() {
        return this.parentSM;
    }

    private Character getChr() {
        return getParent().getChr();
    }

    public TradeMode getTradeMode() {
        return this.tradeMode;
    }

    protected void setTradeState(BotTradeSM.TradeState tradeState) {
        this.tradeState = tradeState;
    }

    protected BotTradeSM.TradeState getTradeState() {
        return this.tradeState;
    }

    protected boolean calculateTimeOut() {
        endTime = startTime + (timeoutSeconds * 1000);
        if (System.currentTimeMillis() > endTime) {
            debugprint("Timed out");
            return true;
        }
        return false;
    }

    protected boolean isSelling() {
        return getTradeMode() == TradeMode.SELLING;
    }

    protected boolean isBuying() {
        return getTradeMode() == TradeMode.BUYING;
    }

    public void update() {
        // Terminal states short-circuit before the timeout check below. A trade that already
        // COMPLETED (or already timed out) must not be re-timed-out: startTime is only reset on
        // entering RESPONDING/CONFIRMING, so once 60s of wall clock has passed the trailing
        // calculateTimeOut() would keep flipping a finished trade back to TIMED_OUT, replaying
        // the timeout chat line and the delayed decline on every subsequent tick.
        if (tradeState == TradeState.COMPLETED || tradeState == TradeState.TIMED_OUT) {
            return;
        }
        switch (getTradeState()) {
            case INITIALIZE:
                startTradeCallback();
                if (isSelling()) {
                    // Selling flow: Post items first, then wait for response
                    if (postItemsForSale()) {
                        setTradeState(TradeState.RESPONDING);
                    } else {
                        setTradeState(TradeState.WAITING_RESPONSE);
                    }
                } else if (isBuying()) {
                    // Buying flow: Show what we're looking for first
                    BotTradeCommands.writeTradeChat(getChr(), generateWantsMessageString());
                    setTradeState(TradeState.WAITING_RESPONSE);
                } else {
                    //null
                    BotTradeCommands.writeTradeChat(getChr(), BotMessages.get("trade.nothing_to_sell"));
                    setTradeState(TradeState.WAITING_RESPONSE);
                }
                break;
            case RESPONDING:
                if (isSelling()) {
                    // Selling mode: Tell what we want in exchange
                    setTradeStartTime();
                    BotTradeCommands.writeTradeChat(getChr(), generateWantsMessageString());
                } else if (isBuying() && isCorrectItemOffered()) {
                    // Buying mode: Respond with mesos/items we're offering
                    postMesosForBuying();
                    setTradeState(TradeState.CONFIRMING);
                    break;
                }
                setTradeState(TradeState.WAITING_RESPONSE);
                break;
            case WAITING_RESPONSE:
                if (isSelling()) {
                    // Selling flow: Wait for partner to offer what we want
                    if (!isSufficientToAccept() && BotTradeCommands.isPartnerLocked(getChr())) {
                        setTradeState(TradeState.DECLINE);
                        break;
                    }
                    if (isSufficientToAccept()) {
                        setTradeState(TradeState.CONFIRMING);
                        break;
                    }
                } else if (isBuying()) {
                    // Buying flow: Wait for partner to offer what we want to buy
                    if (isCorrectItemOffered()) {
                        debugprint("good item!");
                        setTradeState(TradeState.RESPONDING);
                        break;
                    }
                    if (BotTradeCommands.isPartnerLocked(getChr()) && !isCorrectItemOffered()) {
                        setTradeState(TradeState.DECLINE);
                        break;
                    }
                }
                break;
            case CONFIRMING:
                setTradeStartTime();
                setOfferAccepted();
                BotTradeCommands.writeTradeChat(getChr(), BotMessages.get("trade.good_to_go"));
                BotTradeCommands.confirmTrade(getChr());
                setTradeState(TradeState.CONFIRMED_LOCKED);
                break;
            case CONFIRMED_LOCKED:
                debugprint("CONFIRMED LOCKED");
                if (getParent().getTradeHandler().verifyTradePartner()) {
                    break;
                }
                setTradeState(TradeState.CLEANUP);
                break;

            case CLEANUP:
                getParent().getTradeInventory().resetItemsForSale();
                getParent().getTradeWants().resetTradeWants();
                getParent().setTradeMode(TradeMode.NULL);

                if (lastTradeResult != Trade.TradeResult.SUCCESSFUL) {
                    BotEmote(getChr(), 4);
                    BotSpeakPlain(getChr(), BotMessages.get("trade.why_decline"));
                } else {
                    BotEmote(getChr(), 2);
                    BotSpeakPlain(getChr(), BotMessages.get("trade.thank_you"));
                    getParent().setLastTradeResult(Trade.TradeResult.SUCCESSFUL);
                }
                getParent().waitFor(2000); // farewell beat before COMPLETED ticks
                lastTradeResult = null;
                setTradeState(TradeState.COMPLETED);
                break;
            case COMPLETED:
                debugprint("COMPLETED");
                setTradeCompleted();
                break;
            case TIMED_OUT:
                BotTradeCommands.writeTradeChat(getChr(), BotMessages.get("trade.timed_out"));
                // decline (closes the trade window) lands 2s after the message; hold
                // the bot slightly past it so nothing runs while the window is open
                BotTiming.after(2000, () -> BotTradeCommands.declineTradeInvite(getChr()));
                getParent().waitFor(2500);
                setTradeCompleted();
                setTradeState(TradeState.COMPLETED);
                break;
            case DECLINE:
                declineTradeOffer();
                setTradeState(TradeState.COMPLETED);
                break;
            default:
                throw new IllegalStateException("Unexpected state: " + tradeState);
        }
        if (calculateTimeOut()) {
            setTradeState(TradeState.TIMED_OUT);
        }
    }

    protected boolean isSufficientToAccept() {
        if (getParent().getTradeWants().verifyTrade(BotTradeCommands.readPartnerMeso(getChr()),
                BotTradeCommands.getPartnersItems(getChr()))) {
            return true;
        }
        return false;
    }

    protected boolean isCorrectItemOffered() {
        List<Item> partnerItems = BotTradeCommands.getPartnersItems(getChr());
        return getParent().getTradeWants().verifySufficientItems(partnerItems);
    }

    protected void postMesosForBuying() {
        int mesoOffering = getParent().getTradeWants().getMesoOffering();
        if (mesoOffering > 0) {
            BotTradeCommands.setMeso(getChr(), mesoOffering);
            String price = SoloMaplingLanguageConfig.isChinese()
                    ? formatChinesePrice(mesoOffering)
                    : Integer.toString(mesoOffering);
            BotTradeCommands.writeTradeChat(getChr(), BotMessages.get("trade.meso_offer", price));
        }

        // Also offer any items we might be exchanging
//        List<Item> itemsOffering = getParent().getTradeWants().getItemsOffering();
//        if (itemsOffering != null && !itemsOffering.isEmpty()) {
//            for (Item item : itemsOffering) {
//                if (item instanceof Equip) {
//                    BotTradeCommands.addEquipToTrade(getChr(), (Equip)item, 1);
//                } else {
//                    BotTradeCommands.addItemToTrade(getChr(), item, item.getQuantity());
//                }
//            }
//        }

        // Move to confirming if we're satisfied with the trade

    }

    protected boolean waitForPartnerMesoOffer(int mesoOffer) {
        if (BotTradeCommands.readPartnerMeso(getChr()) >= mesoOffer) {
            return true;
        }
        return false;
    }

    public void setTradeCompleted() {
        tradeComplete = true;
    }

    public boolean isTradeComplete() {
        return tradeComplete;
    }

    public void setOfferAccepted() {
        offerAccepted = true;
    }

    public boolean isOfferAccepted() {
        return offerAccepted;
    }

    protected boolean postItemsForSale() {
        Item itemForSale = getParent().getTradeInventory().getMainItemForSale();
        // A player trade may carry meso as well as real items, so this gate is
        // legality only - the no-meso rule applies to hired-merchant listings.
        if (itemForSale == null || isUnusableItem(itemForSale.getItemId())) {
            BotTradeCommands.writeTradeChat(getChr(), BotMessages.get("trade.nothing_for_sale"));
            return false;
        }

        if (isEquip(itemForSale)) {
            Equip eqForSale = (Equip) getParent().getTradeInventory().getMainItemForSale();
            BotTradeCommands.addEquipToTrade(getChr(), eqForSale, 1);
            BotTradeCommands.writeTradeChat(getChr(), BotMessages.get("trade.here_is_what_i_have"));
            return true;
        } else {
            BotTradeCommands.addItemToTrade(getChr(), itemForSale.getItemId(), 1, 1);
            BotTradeCommands.writeTradeChat(getChr(), BotMessages.get("trade.here_is_what_i_have"));
            return true;
        }
    }

    /**
     * Generates a simple message describing what the user wants in a trade.
     *
     * @return A string that describes the mesos and/or items wanted.
     */
    protected String generateWantsMessageString() {
        int mesoWanted = getParent().getTradeWants().getMesoWanted();
        List<ItemQuantity> itemsWanted = getParent().getTradeWants().getItemsWanted();
        StringBuilder wantsMessage = new StringBuilder(BotMessages.get("trade.wants_prefix"));

        // Meso part
        if (mesoWanted > 0) {
            wantsMessage.append(formatPriceToShorthand(mesoWanted));
            // Add the connective only if items follow it.
            if (itemsWanted != null && !itemsWanted.isEmpty()) {
                wantsMessage.append(BotMessages.get("trade.wants_connective"));
            }
        }

            // Items part
            if (itemsWanted != null && !itemsWanted.isEmpty()) {
                wantsMessage.append(describeWantedItems(itemsWanted));
            }

            // Nothing wanted
            if (mesoWanted == 0 && (itemsWanted == null || itemsWanted.isEmpty())) {
                wantsMessage.append(BotMessages.get("trade.wants_nothing"));
            }

            return wantsMessage.toString();
        }

        /** "10x Power Elixir、3x Ilbi Throwing Stars" — quantity format and separator are localized. */
        private String describeWantedItems(List<ItemQuantity> itemsWanted) {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < itemsWanted.size(); i++) {
                ItemQuantity item = itemsWanted.get(i);
                String itemName = convertItemIdToName(item.getItemId());
                if (item.getQuantity() > 1) {
                    out.append(BotMessages.get("trade.wants_quantity", item.getQuantity(), itemName));
                } else {
                    out.append(itemName);
                }
                if (i < itemsWanted.size() - 1) {
                    out.append(BotMessages.get("trade.wants_separator"));
                }
            }
            return out.toString();
        }

    protected void declineTradeOffer() {
        // The partner can be gone by the time this runs: DECLINE is armed on one tick and executed
        // on the next, and Trade.declineTrade/cancel nulls BOTH sides' trade objects on the way. The
        // old code dereferenced the (now null) trade here, so a cancel in that window threw out of
        // every subsequent tick and pinned the bot in DECLINE forever.
        Character partner = BotTradeCommands.getTradePartnerCharacterOrNull(getChr());
        if (partner != null) {
            BotBlockList.getInstance().addToBlockList(getChr().getId(), partner.getId());
        }
        BotTradeCommands.writeTradeChat(getChr(), BotMessages.get("trade.declined"));
        BotTiming.after(2000, () -> BotTradeCommands.declineTradeInvite(getChr()));
        getParent().waitFor(2500); // hold until the delayed decline lands
    }

    public void onTradeSuccess() {
        lastTradeResult = Trade.TradeResult.SUCCESSFUL;
    }

    public void startTradeCallback() {
        Trade trade = getChr().getTrade(); /* get or create the Trade object */
        getParent().setLastTradedCharacter(BotTradeCommands.getTradePartnerCharacter(getChr()));
        // IMPORTANT: Set the callback IMMEDIATELY after getting the Trade object
        trade.setTradeResultCallback(result -> {
            if (result == Trade.TradeResult.SUCCESSFUL) {
                debugprint("**************Successful trade!");
                onTradeSuccess();
            }
        });
    }

}
