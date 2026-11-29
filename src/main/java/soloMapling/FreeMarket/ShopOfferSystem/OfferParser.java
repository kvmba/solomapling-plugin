package soloMapling.FreeMarket.ShopOfferSystem;

import org.gms.server.maps.PlayerShopItem;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static soloMapling.ArtificialPlayer.BotHelpers.itemNameOrNull;

public class OfferParser {

    private static final String DECIMAL = "\\d+(?:\\.\\d*)?";
    private static final String CHINESE_UNIT = "(?:千?[万萬]|[亿億])";
    private static final Pattern PRICE_PATTERN = Pattern.compile(
            "(?<amount>-?" + DECIMAL + ")(?:"
                    + "(?<unsupported>e[+-]?\\d+|\\s*" + CHINESE_UNIT + DECIMAL + "\\s*" + CHINESE_UNIT + ")"
                    + "|\\s*(?<unit>" + CHINESE_UNIT + "|[kmb]|[we](?![a-z0-9])))?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ORDINAL_PATTERN = Pattern.compile("(1st|2nd|3rd|([4-9]|\\d{2,})th)", Pattern.CASE_INSENSITIVE);
    private static final BigDecimal MAX_LONG_PRICE = BigDecimal.valueOf(Long.MAX_VALUE);

    public static class ParsedOffer {
        private final String itemName;
        private final int itemIndex;
        private final long offerPrice;
        private final PlayerShopItem shopItem;

        public ParsedOffer(String itemName, int itemIndex, long offerPrice, PlayerShopItem shopItem) {
            this.itemName = itemName;
            this.itemIndex = itemIndex;
            this.offerPrice = offerPrice;
            this.shopItem = shopItem;
        }

        public String getItemName() { return itemName; }
        public int getItemIndex() { return itemIndex; }
        public long getOfferPrice() { return offerPrice; }
        public PlayerShopItem getShopItem() { return shopItem; }
    }

    public static ParsedOffer parse(String message, List<PlayerShopItem> shopItems) {
        if (!PRICE_PATTERN.matcher(message).find()) return null;

        String lower = message.toLowerCase();
        int requestedOrdinal = extractOrdinal(lower);

        String matchedName = null;
        List<Integer> matchingIndices = new ArrayList<>();

        for (int i = 0; i < shopItems.size(); i++) {
            PlayerShopItem item = shopItems.get(i);
            if (!item.isExist() || item.getBundles() <= 0) continue;

            // itemNameOrNull also absorbs the host's non-thread-safe DOM read,
            // which would otherwise NPE out of the whole parse.
            String itemName = itemNameOrNull(item.getItem().getItemId());
            if (itemName == null || itemName.isEmpty()) continue;

            if (lower.contains(itemName.toLowerCase())) {
                if (matchedName == null) {
                    matchedName = itemName;
                }
                if (itemName.equalsIgnoreCase(matchedName)) {
                    matchingIndices.add(i);
                }
            }
        }

        if (matchedName == null || matchingIndices.isEmpty()) return null;

        // A matched item name may itself start with a unit, e.g. "50000 万能疗伤药".
        long price = extractPrice(lower.replace(matchedName.toLowerCase(), " "));
        if (price <= 0 || price > Integer.MAX_VALUE) return null;

        int selectedIdx;
        if (requestedOrdinal > 0 && requestedOrdinal <= matchingIndices.size()) {
            selectedIdx = matchingIndices.get(requestedOrdinal - 1);
        } else if (matchingIndices.size() == 1) {
            selectedIdx = matchingIndices.get(0);
        } else {
            selectedIdx = findClosestPriceMatch(matchingIndices, shopItems, price);
        }

        PlayerShopItem matched = shopItems.get(selectedIdx);
        return new ParsedOffer(matchedName, selectedIdx, price, matched);
    }

    private static int findClosestPriceMatch(List<Integer> indices, List<PlayerShopItem> items, long offerPrice) {
        int bestIdx = indices.get(0);
        long bestDiff = Long.MAX_VALUE;

        for (int idx : indices) {
            long diff = Math.abs(items.get(idx).getPrice() - offerPrice);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIdx = idx;
            }
        }
        return bestIdx;
    }

    static int extractOrdinal(String lower) {
        Matcher m = ORDINAL_PATTERN.matcher(lower);
        if (!m.find()) return -1;

        String match = m.group().toLowerCase();
        if (match.equals("1st")) return 1;
        if (match.equals("2nd")) return 2;
        if (match.equals("3rd")) return 3;
        String digits = match.replaceAll("\\D", "");
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static long extractPrice(String message) {
        Matcher matcher = PRICE_PATTERN.matcher(message);
        long bestPrice = -1;

        while (matcher.find()) {
            // Do not accept a fragment of scientific notation or a compound Chinese amount.
            if (matcher.group("unsupported") != null) return -1;
            int scale = switch (matcher.group("unit")) {
                case "k", "K" -> 3;
                case "万", "萬", "w", "W" -> 4;
                case "m", "M" -> 6;
                case "千万", "千萬" -> 7;
                case "亿", "億", "e", "E" -> 8;
                case "b", "B" -> 9;
                case null, default -> 0;
            };
            BigDecimal value = new BigDecimal(matcher.group("amount")).movePointRight(scale);
            if (value.signum() < 0) continue;
            if (value.compareTo(MAX_LONG_PRICE) > 0) return Long.MAX_VALUE;
            bestPrice = Math.max(bestPrice, value.longValue());
        }

        return bestPrice;
    }
}
