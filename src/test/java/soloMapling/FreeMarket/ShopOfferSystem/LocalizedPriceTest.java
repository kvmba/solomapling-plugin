package soloMapling.FreeMarket.ShopOfferSystem;

import org.gms.client.inventory.Item;
import org.gms.server.maps.PlayerShopItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.Environment.SoloMaplingLanguageConfig;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static soloMapling.FreeMarket.FMEconomyManager.formatPriceToShorthand;
import static soloMapling.FreeMarket.ShopOfferSystem.OfferParser.extractPrice;

class LocalizedPriceTest {
    private final String originalLanguage = SoloMaplingLanguageConfig.languageTag();

    @AfterEach
    void restoreLanguage() {
        SoloMaplingLanguageConfig.setLanguageTag(originalLanguage);
    }

    @Test
    void chineseShoutsAndShopQuotesUseChineseUnits() {
        SoloMaplingLanguageConfig.setLanguageTag("zh-CN");
        assertEquals("9999", formatPriceToShorthand(9_999));
        assertEquals("1万", formatPriceToShorthand(10_000));
        assertEquals("100万", formatPriceToShorthand(1_000_000));
        assertEquals("1千万", formatPriceToShorthand(10_000_000));
        assertEquals("1亿", formatPriceToShorthand(100_000_000));
        assertEquals("1.5亿", formatPriceToShorthand(150_000_000, 1));

        int exactPrice = 50_000_001;
        String counterPrice = ShopOfferResponse.formatPrice(exactPrice);
        assertEquals("5.0000001千万", counterPrice);
        assertEquals(exactPrice, extractPrice(counterPrice));
        assertEquals(exactPrice, extractPrice(formatPriceToShorthand(exactPrice)));
    }

    @Test
    void englishStillUsesItsExistingNotation() {
        SoloMaplingLanguageConfig.setLanguageTag("en-US");
        assertEquals("1m", formatPriceToShorthand(1_000_000));
        assertEquals("10m", ShopOfferResponse.formatPrice(10_000_000));
        assertEquals("1500001", ShopOfferResponse.formatPrice(1_500_001));
    }

    @Test
    void shopQuotesAcceptChineseAndLegacyUnits() {
        assertEquals(120_000, extractPrice("12万"));
        assertEquals(10_000_000, extractPrice("1000万"));
        assertEquals(10_000_000, extractPrice("1千万"));
        assertEquals(10_000_000, extractPrice("1000w"));
        assertEquals(10_000_000, extractPrice("1000W"));
        assertEquals(50_000_000, extractPrice("5000万"));
        assertEquals(50_000_000, extractPrice("5 千万"));
        assertEquals(150_000_000, extractPrice("1.5亿"));
        assertEquals(150_000_000, extractPrice("1.5e"));
        assertEquals(10_000_000_000L, extractPrice("100亿"));
        assertEquals(10_000_000_000L, extractPrice("100e"));
        assertEquals(10_000_000_000L, extractPrice("100E"));
        assertEquals(100, extractPrice("100 each"));
        assertEquals(1_500_000_000, extractPrice("15億"));
        assertEquals(1_500_000_000, extractPrice("1.5b"));
        assertEquals(50_000_000, extractPrice("50M"));
        assertEquals(120_000, extractPrice("120k"));
        assertEquals(120_000, extractPrice("120000"));
    }

    @Test
    void doesNotTreatPartOfAnotherNumberAsAQuote() {
        assertEquals(-1, extractPrice("1e+3"));
        assertEquals(-1, extractPrice("1e-3"));
        assertEquals(-1, extractPrice("1e3"));
        assertEquals(-1, extractPrice("1亿5000万"));
    }

    @Test
    void priceIsParsedSeparatelyFromItemNameAndFitsInTheShop() {
        PlayerShopItem listing = mock(PlayerShopItem.class);
        Item item = mock(Item.class);
        when(listing.isExist()).thenReturn(true);
        when(listing.getBundles()).thenReturn((short) 1);
        when(listing.getItem()).thenReturn(item);
        when(item.getItemId()).thenReturn(2050004);

        try (var items = mockStatic(BotHelpers.class)) {
            items.when(() -> BotHelpers.itemNameOrNull(2050004)).thenReturn("万能疗伤药");
            assertEquals(50_000, OfferParser.parse("50000 万能疗伤药", List.of(listing)).getOfferPrice());
            assertEquals(50_000, OfferParser.parse("5万万能疗伤药", List.of(listing)).getOfferPrice());
            assertEquals(50_000, OfferParser.parse("5W万能疗伤药", List.of(listing)).getOfferPrice());
            assertEquals(Integer.MAX_VALUE,
                    OfferParser.parse("21.47483647E万能疗伤药", List.of(listing)).getOfferPrice());
            assertNull(OfferParser.parse("21.47483648E万能疗伤药", List.of(listing)));
            assertNull(OfferParser.parse("22亿 万能疗伤药", List.of(listing)));
            assertNull(OfferParser.parse("100E 万能疗伤药", List.of(listing)));
        }
    }
}
