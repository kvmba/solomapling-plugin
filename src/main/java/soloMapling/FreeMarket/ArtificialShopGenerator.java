package soloMapling.FreeMarket;

import org.gms.client.Job;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.constants.id.ItemId;
import org.gms.provider.Data;
import org.gms.provider.DataProviderFactory;
import org.gms.provider.wz.WZFiles;
import org.gms.server.maps.PlayerShopItem;
import soloMapling.server.MapleVersionManager;
import soloMapling.itemPool.DesirableEquipList;
import soloMapling.itemPool.ItemNode;
import soloMapling.itemPool.QuantitySelector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

import static org.gms.provider.DataTool.getIntConvert;
import static soloMapling.FreeMarket.EquipListGenerator.generateEquipList;
import static soloMapling.FreeMarket.EquipListGenerator.generateEquipListIIPU;
import static soloMapling.FreeMarket.FMEconomyManager.adjustFMPrices;
import static soloMapling.FreeMarket.FMEconomyManager.adjustFMQuantity;
import static soloMapling.ArtificialPlayer.BotHelpers.isUnsellableItem;
import static soloMapling.itemPool.ItemSelector.getRandomItemFull;
import static soloMapling.itemPool.ItemSelector.pickRandomVariantId;
import static soloMapling.itemPool.QuantitySelector.distributedTierSelector;
import static soloMapling.server.SoloMaplingUtilities.getRandomNumber;
import static soloMapling.server.SoloMaplingUtilities.pickRandomItem;
import static soloMapling.FreeMarket.HiredMerchantArtificial.shopTypes.*;

/* python code helper for id's
# Input text
text = """

01060071
01060072
01060073

"""

# Process each line, strip leading zeroes, and join with commas
result = ', '.join(line.lstrip('0') for line in text.strip().splitlines())

# Output the result
print(result)

 */


public class ArtificialShopGenerator {

    static List<String> ALL_SCROLLS = List.of("Earring", "Overall", "Gloves", "Claw", "Dagger", "Shoes", "Gloves", "Cape", "ETC");
    static List<String> ALL_DARK_SCROLLS = List.of(
            "Earring", "Overall", "Shoes",
            "Gloves", "Cape", "Hat", "Top", "Bottom", "Shield", "ETC", "Special");
    static Random random = new Random();


    public static void generateShop(HiredMerchantArtificial merchant, Job classType) {
        boolean hotRoom = FMEconomyManager.isHotRoom(merchant.getMapId());
        for (FMEquip equipEntry : generateEquipListByClassType(classType, merchant.getTier(), hotRoom)) {
            addEquipToShop(merchant, equipEntry);
        }

        // Handle special cases
        switch (classType) {
            case THIEF:
                double starsChance = switch (merchant.getTier().toUpperCase()) {
                    case "S" -> 0.70;
                    case "A" -> 0.40;
                    default -> 0.10;
                };
                if (Math.random() < starsChance) {
                    generateSecondaryShop(merchant, Stars);
                }
//                List<String> thief_scrolls = List.of("Claw", "Dagger");
//                for (FMItem thiefScroll : generateScrollsList(thief_scrolls, tier)) {
//                    addUseableToShop(fakechar, thiefScroll);
//                }
                break;
            case WARRIOR:
            case MAGICIAN:
            case BOWMAN:
                // TODO: Add class-specific scrolls/weapons here
                break;
            case BEGINNER:
                break;
            default:
                break;
        }
    }

    private static List<FMEquip> generateEquipListByClassType(Job jobType, String tier, boolean hotRoom) {
        return switch (jobType) {
            case BEGINNER -> generateEquipListByJob(tier, ClassStyle.BEGINNER, hotRoom);
            case WARRIOR -> generateEquipListByJob(tier, ClassStyle.WARRIOR, hotRoom);
            case MAGICIAN -> generateEquipListByJob(tier, ClassStyle.MAGICIAN, hotRoom);
            case BOWMAN -> generateEquipListByJob(tier, ClassStyle.BOWMAN, hotRoom);
            case THIEF -> generateEquipListByJob(tier, ClassStyle.THIEF, hotRoom);
            // Pirates have no curated ClassStyle yaml, but generateEquipListIIPU (the same
            // cache-backed generator the other classes append) stocks the pirate reqJob (16) pool
            // - knuckles, guns and pirate armour - with no new data file. Called 2-arg like the
            // other classes' append, so items are not force-scrolled.
            case PIRATE -> generateEquipListIIPU(tier, Job.PIRATE);
            default -> Collections.emptyList();
        };
    }

    private static final Map<HiredMerchantArtificial.shopTypes, Function<String, List<FMItem>>> SECONDARY_SHOP_GENERATORS = Map.of(
            Stars, ArtificialShopGenerator::generateThiefStarsList,
            Scroll, ArtificialShopGenerator::generateScrollsList,
            DarkScroll, ArtificialShopGenerator::generateDarkScrollsList,
            Potion, ArtificialShopGenerator::generatePotionsList,
            ETC, ArtificialShopGenerator::generateETCList,
            Mastery, ArtificialShopGenerator::generateMasteryBookList,
            Chair, ArtificialShopGenerator::generateChairList
    );

    public static void generateSecondaryShop(HiredMerchantArtificial merchant, HiredMerchantArtificial.shopTypes shopType) {
        List<FMItem> items = SECONDARY_SHOP_GENERATORS.getOrDefault(shopType, t -> {
                    throw new IllegalArgumentException("Unsupported ShopType: " + shopType);
                })
                .apply(merchant.getTier());

        if (items != null) {
            addUseableItemsToShop(merchant, items);
        }
    }

    private static void addUseableItemsToShop(HiredMerchantArtificial merchant, List<FMItem> items) {
        for (FMItem item : items) {
            addUseableToShop(merchant, item);
        }
    }

    private enum ClassStyle {
        BEGINNER("common.yaml", List.of("Earring", "Overall", "Gloves", "Shoes", "Cape", "Hat", "Bottom", "Top")),
        THIEF("thief.yaml", List.of("Weapon", "Hat", "Top", "Pants", "Shield")),
        MAGICIAN("mage.yaml", List.of("Weapon", "Hat", "Top", "Shield")),
        BOWMAN("bowman.yaml", List.of("Weapon", "Hat", "Top", "Pants")),
        WARRIOR("warrior.yaml", List.of("Weapon", "Hat", "Top", "Pants"));

        private final String yamlFile;
        private final List<String> equipTypes;

        ClassStyle(String yamlFile, List<String> equipTypes) {
            this.yamlFile = yamlFile;
            this.equipTypes = equipTypes;
        }

        public String getYamlFile() {
            return yamlFile;
        }

        public List<String> getEquipTypes() {
            return equipTypes;
        }
    }

    private static List<FMEquip> generateEquipListByJob(String tier, ClassStyle classStyle) {
        return generateEquipListByJob(tier, classStyle, false);
    }

    private static List<FMEquip> generateEquipListByJob(String tier, ClassStyle classStyle, boolean hotRoom) {
        List<FMEquip> equipList = generateEquipList(classStyle.getYamlFile(), classStyle.getEquipTypes(), tier, hotRoom);
        equipList.addAll(generateEquipListIIPU(tier, Job.valueOf(classStyle.name())));
        return equipList;
    }

    public static List<FMEquip> generateCommonEquipList(String tier) {
        return generateEquipListByJob(tier, ClassStyle.BEGINNER);
    }

    private static List<FMEquip> generateThiefEquipList(String tier) {
        return generateEquipListByJob(tier, ClassStyle.THIEF);
    }

    private static List<FMEquip> generateMageEquipList(String tier) {
        return generateEquipListByJob(tier, ClassStyle.MAGICIAN);
    }

    private static List<FMEquip> generateBowmanEquipList(String tier) {
        return generateEquipListByJob(tier, ClassStyle.BOWMAN);
    }

    private static List<FMEquip> generateWarriorEquipList(String tier) {
        return generateEquipListByJob(tier, ClassStyle.WARRIOR);
    }

    private static List<FMEquip> generateSpecialEquipList(String tier) {
        // todo Gacha, holiday, random,
        return null;
    }

    public static List<FMItem> generateThiefStarsList(String tier) {
        List<FMItem> itemList = new ArrayList<>() {
        };
        for (int i = 0; i < 2; i++) {
            tier = distributedTierSelector(tier);
            ItemNode item = getRandomItemFull("thief.yaml", "Stars", tier);
            int itemId = pickRandomVariantId(item.getVariantId());
            int price = item.getCurrentPrice();
            itemList.add(new FMItem(itemId, price, 1));
        }
        removeDuplicates(itemList);
        return itemList;
    }

    public static List<FMItem> generateScrollsList(String tier) {
        return generateScrollsListInternal(ALL_SCROLLS, tier);
    }

    public static List<FMItem> generateDarkScrollsList(String tier) {
        return generateDarkScrollsListInternal(ALL_DARK_SCROLLS, tier);
    }

    private static List<FMItem> generateScrollsListInternal(List<String> items, String tier) {
        return generateScrollsList(items, "scrolls.yaml", tier);
    }

    private static List<FMItem> generateDarkScrollsListInternal(List<String> items, String tier) {
        if (MapleVersionManager.getItemPoolVersion() >= 39) {
            return generateScrollsList(items, "darkscrolls.yaml", tier);
        }
        return null;
    }

    private static List<FMItem> generateScrollsList(List<String> items, String scrollList, String tier) {
        List<FMItem> itemList = new ArrayList<>() {
        };
        for (int i = 0; i < 4; i++) {
            String randomItem = pickRandomItem(items);
            tier = distributedTierSelector(tier);
            ItemNode item = getRandomItemFull(scrollList, randomItem, tier);
            if (item != null) {
                int itemId = pickRandomVariantId(item.getVariantId());
                int price = item.getCurrentPrice();
                int qty = quantitySelector("Scroll", tier); // getRandomIntInRange(5, 13);
                itemList.add(new FMItem(itemId, price, qty));
            }
        }
        removeDuplicates(itemList);
        return itemList;
    }

    public static List<FMItem> generatePotionsList(String tier) {
        List<FMItem> itemList = new ArrayList<>() {
        };
        String useablesList = "useables.yaml";
        List<String> items = List.of("Potions");
        for (int i = 0; i < 3; i++) {
            String randomItem = pickRandomItem(items);
            tier = distributedTierSelector(tier);
            ItemNode item = getRandomItemFull(useablesList, randomItem, tier);
            if (item != null) {
                int itemId = pickRandomVariantId(item.getVariantId());
                int price = item.getCurrentPrice();
                int qty = quantitySelector("Potion", tier); // getRandomIntInRange(5, 13);
                itemList.add(new FMItem(itemId, price, qty));
            }
        }
        removeDuplicates(itemList);
        return itemList;
    }

    private static List<FMItem> generateETCList(String tier) {
        List<FMItem> itemList = new ArrayList<>() {
        };
        String useablesList = "etc.yaml";
        List<String> items = List.of("CrystalRefined", "CrystalOre", "MineralRefined", "MineralOre",
                "JewelRefined", "JewelOre", "SkillRocks", "BossItems", "RandomETC");
        for (int i = 0; i < 3; i++) {
            String randomItem = pickRandomItem(items);
            tier = distributedTierSelector(tier);
            ItemNode item = getRandomItemFull(useablesList, randomItem, tier);
            if (item != null) {
                int itemId = pickRandomVariantId(item.getVariantId());
                int price = item.getCurrentPrice();
                int qty = quantitySelector("ETC", tier); // getRandomIntInRange(5, 10);
                itemList.add(new FMItem(itemId, price, qty));
            }
        }
        removeDuplicates(itemList);
        return itemList;
    }

    private record Material(int itemId, int stock, int unitPrice, int npcSellPrice, int priceMultiplier) {}

    private static final Map<Integer, Integer> NPC_BOUNDED_PRICE_MULTIPLIERS = Map.of(
            4000031, 1,
            4000120, 2,
            4000187, 1,
            4000188, 1,
            4000194, 10);

    private static int farmingPrice(int monsterLevel, int dropsPerMillionKills) {
        // Estimate the effort per piece at 1x drop rate. Higher-level mobs cost more per kill.
        double killsPerItem = 1_000_000.0 / dropsPerMillionKills;
        int mesosPerKill = 100 + 8 * monsterLevel;
        return (int) Math.round(killsPerItem * mesosPerKill / 50) * 50;
    }

    private static Material priceQuestMaterial(int itemId, int stock, int monsterLevel, int dropsPerMillionKills) {
        return new Material(itemId, stock, farmingPrice(monsterLevel, dropsPerMillionKills), 0, 1);
    }

    // Reference farming sources from v83 Mob.wz and the drop table; no boss or quest-gated drops.
    private static final List<Material> QUEST_MATERIALS = List.of(
            // Bulk turn-ins (100 or more in one stage).
            priceQuestMaterial(4000002, 120, 10, 600_000), // Pig's Ribbon (Ribbon Pig)
            priceQuestMaterial(4000007, 160, 27, 600_000), // Evil Eye Tail (Evil Eye)
            priceQuestMaterial(4000015, 120, 22, 600_000), // Horny Mushroom Cap (Horny Mushroom)
            priceQuestMaterial(4000022, 160, 55, 600_000), // Stone Golem Rubble (Stone Golem)
            priceQuestMaterial(4000030, 200, 45, 60_000), // Dragon Skin (Copper Drake)
            priceQuestMaterial(4000031, 400, 40, 600_000), // Cursed Doll (Zombie Lupin)
            priceQuestMaterial(4000051, 250, 55, 600_000), // Hector Tail (Hector)
            priceQuestMaterial(4000052, 250, 58, 600_000), // White Pang Tail (White Fang)
            priceQuestMaterial(4000055, 200, 56, 600_000), // Dark Jr. Yeti Skin (Dark Jr. Yeti)
            priceQuestMaterial(4000073, 200, 33, 600_000), // Solid Horn (Jr. Cellion/Lioner/Grupin)
            priceQuestMaterial(4000088, 300, 35, 600_000), // Jr. Pepe's Fish (Jr. Pepe)
            priceQuestMaterial(4000117, 300, 40, 600_000), // Space Food (Barnard Gray)
            priceQuestMaterial(4000120, 350, 41, 600_000), // Mateon's Tentacle (Mateon)
            priceQuestMaterial(4000127, 400, 30, 600_000), // Toy Drum (Drumming Bunny)
            priceQuestMaterial(4000133, 250, 87, 600_000), // Dual Pirate's Propeller (Dual Ghost Pirate)
            priceQuestMaterial(4000148, 250, 89, 600_000), // Binding Bridle (Master Death Teddy)
            priceQuestMaterial(4000171, 200, 53, 600_000), // Tiger Skin (Hogul)
            priceQuestMaterial(4000172, 250, 56, 600_000), // Three-Tailed Foxtail (Samiho)
            priceQuestMaterial(4000264, 300, 95, 600_000), // Rexton Leather (Rexton)
            priceQuestMaterial(4000266, 250, 100, 600_000), // Wooden Shoulder Pad (Green Cornian)
            priceQuestMaterial(4000267, 250, 105, 600_000), // Skull Shoulder Pad (Dark Cornian)
            priceQuestMaterial(4000365, 160, 58, 600_000), // Plug (Neo Huroid)
            // Dongfang Shenzhou quest turn-ins.
            priceQuestMaterial(4000187, 150, 20, 1_000_000), // Chicken Feet (Rooster)
            priceQuestMaterial(4000188, 150, 22, 1_000_000), // Duck Egg (Duck)
            priceQuestMaterial(4000194, 75, 37, 500_000), // Black Fur (Black Sheep)
            // Low drop yields, sold in small quantities.
            priceQuestMaterial(4000446, 6, 91, 10_000), // Smiley Mask (Memory Monk)
            priceQuestMaterial(4000451, 6, 106, 10_000), // Neutral Mask (Qualm Monk)
            priceQuestMaterial(4000456, 6, 121, 10_000), // Frowny Mask (Oblivion Monk)
            priceQuestMaterial(4001000, 2, 33, 5_000), // Arwen's Glass Shoes (Nospeed)
            priceQuestMaterial(4001004, 2, 35, 5_000), // Blackbull's deed (Curse Eye)
            priceQuestMaterial(4001005, 2, 58, 7_000), // Ancient Scroll (Dark Stone Golem)
            priceQuestMaterial(4001006, 2, 1, 10_000) // Flaming Feather (global drop, including Snails)
    );

    private static final class StockableMaterials {
        private static final List<Material> QUEST;
        private static final List<Material> MAKER;

        static {
            // Read each ETC group once instead of mutating the host's item caches from shop workers.
            var provider = DataProviderFactory.getDataProvider(WZFiles.ITEM);
            Data etc = provider.getData("Etc/0400.img");
            QUEST = loadQuestMaterials(etc);
            MAKER = loadMakerMaterials(etc, provider.getData("Etc/0426.img"));
        }

        private static Data tradableInfo(Data group, int itemId) {
            Data info = group == null ? null : group.getChildByPath("0" + itemId + "/info");
            return info != null && getIntConvert("quest", info, 0) != 1
                    && getIntConvert("pquest", info, 0) != 1
                    && getIntConvert("tradeBlock", info, 0) != 1
                    && getIntConvert("accountSharable", info, 0) != 1
                    && getIntConvert("only", info, 0) != 1 ? info : null;
        }

        private static List<Material> loadQuestMaterials(Data etc) {
            List<Material> items = new ArrayList<>();
            for (Material material : QUEST_MATERIALS) {
                Data info = tradableInfo(etc, material.itemId());
                if (info != null) {
                    Integer multiplier = NPC_BOUNDED_PRICE_MULTIPLIERS.get(material.itemId());
                    if (multiplier == null) {
                        items.add(material);
                    } else {
                        // ETC items use info/price as the NPC sell-back price per piece.
                        int npcSellPrice = getIntConvert("price", info, 0);
                        items.add(new Material(material.itemId(), material.stock(), material.unitPrice(),
                                npcSellPrice, multiplier));
                    }
                }
            }
            return List.copyOf(items);
        }

        private static List<Material> loadMakerMaterials(Data etc, Data crystals) {
            List<Material> items = new ArrayList<>();
            // One monster crystal takes 100 leftovers at a typical 60% drop rate.
            for (int id = ItemId.BASIC_MONSTER_CRYSTAL_1; id <= ItemId.ADVANCED_MONSTER_CRYSTAL_3; id++) {
                Data info = tradableInfo(crystals, id);
                int level = info == null ? 0 : getIntConvert("lvMin", info, 0);
                if (level > 0) {
                    int price = farmingPrice(level, 600_000 / 100);
                    items.add(new Material(id, 40, price, 0, 1));
                }
            }
            // All eight magic powders drop at 1%, starting around level 30.
            int powderPrice = farmingPrice(30, 10_000);
            for (int id = 4007000; id <= 4007007; id++) {
                if (tradableInfo(etc, id) != null) {
                    items.add(new Material(id, 16, powderPrice, 0, 1));
                }
            }
            return List.copyOf(items);
        }
    }

    static boolean stockMaterials(HiredMerchantArtificial merchant, HiredMerchantArtificial.shopTypes type) {
        List<Material> materials = new ArrayList<>(type == MakerMaterials
                ? StockableMaterials.MAKER : StockableMaterials.QUEST);
        Collections.shuffle(materials, random);
        int stocked = 0;
        for (Material material : materials) {
            if (addUseableToShop(merchant, material.itemId(), material.stock(), material.unitPrice(),
                    material.npcSellPrice(), material.priceMultiplier())
                    && ++stocked == 8) {
                break;
            }
        }
        return stocked > 0;
    }

    private static List<FMItem> generateMasteryBookList(String tier) {
        List<FMItem> itemList = new ArrayList<>() {
        };
        String useablesList = "masteryBook.yaml";
        List<String> items = List.of("MasteryBooks");
        for (int i = 0; i < 3; i++) {
            String randomItem = pickRandomItem(items);
            tier = distributedTierSelector(tier);
            ItemNode item = getRandomItemFull(useablesList, randomItem, tier);
            if (item != null) {
                int itemId = pickRandomVariantId(item.getVariantId());
                int price = item.getCurrentPrice();
                int qty = quantitySelector("Mastery", tier);
                itemList.add(new FMItem(itemId, price, qty));
            }
        }
        removeDuplicates(itemList);
        return itemList;
    }

    private static List<FMItem> generateChairList(String tier) {
        List<FMItem> itemList = new ArrayList<>() {
        };
        String chairList = "chair.yaml";
        List<String> items = List.of("Chairs");
        for (int i = 0; i < 1; i++) {
            String randomItem = pickRandomItem(items);
            tier = distributedTierSelector(tier);
            ItemNode item = getRandomItemFull(chairList, randomItem, tier);
            if (item != null) {
                int itemId = pickRandomVariantId(item.getVariantId());
                int price = item.getCurrentPrice();
                int qty = 1;
                itemList.add(new FMItem(itemId, price, qty));
            }
        }
        removeDuplicates(itemList);
        return itemList;
    }

    private static void addEquipToShop(HiredMerchantArtificial merchant, FMEquip fmEquip) {
        addItemToShop(merchant, fmEquip.getEquip(), 1, fmEquip.getPrice(), 0, 1);
    }

    public static Item generateItem(int itemId, int position, int qty) {
        return new Item(itemId, (short) position, (short) qty);
    }

    private static void addUseableToShop(HiredMerchantArtificial merchant, FMItem item) {
        addUseableToShop(merchant, item.getItemId(), item.getQty(), item.getPrice(), 0, 1);
    }

    private static boolean addUseableToShop(HiredMerchantArtificial merchant, int itemId, int quantity, int price,
                                          int npcSellPrice, int priceMultiplier) {
        return addItemToShop(merchant, generateItem(itemId, 1, 1), quantity, price, npcSellPrice, priceMultiplier);
    }

    private static boolean addItemToShop(HiredMerchantArtificial merchant, Item sellItem, int quantity, int price,
                                        int npcSellPrice, int priceMultiplier) {
        // Unnamed items are half-finished WZ data - never put them on a shelf.
        if (isUnsellableItem(sellItem.getItemId())) {
            return false;
        }
        short bundles = (short) adjustFMQuantity(merchant, quantity);
        long adjustedPrice = (long) adjustFMPrices(merchant, price) * priceMultiplier;
        if (npcSellPrice > 0) {
            long minPrice = 10L * npcSellPrice * priceMultiplier;
            if (minPrice > Integer.MAX_VALUE) {
                return false;
            }
            long maxPrice = Math.min(20L * npcSellPrice * priceMultiplier, Integer.MAX_VALUE);
            adjustedPrice = Math.clamp(adjustedPrice, minPrice, maxPrice);
            // The entire listing can be bought at once, with an int-valued purchase total.
            bundles = (short) Math.min(bundles, Integer.MAX_VALUE / adjustedPrice);
        }
        return merchant.addItem(new PlayerShopItem(sellItem, bundles, (int) adjustedPrice));
    }

    private static int quantitySelector(String type, String tier) {
        return QuantitySelector.quantitySelector(type, tier);
    }


    private static void removeDuplicates(List<FMItem> items) {
        Set<Integer> seenItemIds = new HashSet<>();
        Iterator<FMItem> iterator = items.iterator();

        while (iterator.hasNext()) {
            FMItem currentItem = iterator.next();
            // Unnamed ids are half-finished WZ data - drop them along with
            // duplicates so no generator can hand one to a shop or a merchant.
            if (isUnsellableItem(currentItem.getItemId())
                    || !seenItemIds.add(currentItem.getItemId())) {
                iterator.remove();
            }
        }
    }

    /**
     * Whole-store gimmicks (1-meso shop, quitting/cheap sale) must not put the
     * best goods on a fire sale, or a shop could shelve a 50m White Scroll for
     * 1 meso purely because it rolled the 1-in-10000 "1 MESO SHOP" variant.
     *
     * <p>An item is spared when <b>any</b> of three signals fires, so neither a
     * store-relative nor an absolute notion of "rare" can be fooled alone:
     * <ol>
     *   <li><b>curated rare</b> - the id is in {@code rareItemPrices.yaml}
     *       (authoritative, and level-agnostic: an iconic 3m BIS item is spared
     *       even in a shop where nothing is expensive);</li>
     *   <li><b>top decile by listing price</b> - the store's own priciest slice
     *       (kept from the earlier fix: "rare" relative to the stock);</li>
     *   <li><b>absolute floor</b> - the listing is worth at least
     *       {@link #RARE_ITEM_ABSOLUTE_FLOOR} mesos, so a valuable non-curated
     *       item (a White Scroll, an S-rank dark scroll) is spared even in an
     *       all-expensive shop where the decile alone would leave it exposed.</li>
     * </ol>
     */
    private static final double RARE_STOCK_PROTECTED_FRACTION = 0.10;

    /** Absolute "genuinely rare" price, the top-decile boundary of the item
     * pool (see the itemConfig price distribution). Complements the curated id
     * list for valuable items that are not curated. */
    private static final int RARE_ITEM_ABSOLUTE_FLOOR = 5_000_000;

    /** Mask of the priciest {@value #RARE_STOCK_PROTECTED_FRACTION} of the stock,
     * unioned with every curated-rare id and every listing at/above
     * {@link #RARE_ITEM_ABSOLUTE_FLOOR}. */
    private static boolean[] rareStockMask(List<PlayerShopItem> items) {
        int n = items.size();
        boolean[] protect = new boolean[n];

        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(order, java.util.Comparator.comparingInt(i -> items.get(i).getPrice()));

        int protectCount = (int) Math.ceil(n * RARE_STOCK_PROTECTED_FRACTION);
        for (int k = n - protectCount; k < n; k++) {
            protect[order[k]] = true;
        }

        for (int i = 0; i < n; i++) {
            PlayerShopItem item = items.get(i);
            if (item.getPrice() >= RARE_ITEM_ABSOLUTE_FLOOR
                    || DesirableEquipList.getRarePrice(item.getItem().getItemId()) != null) {
                protect[i] = true;
            }
        }
        return protect;
    }

    public static void setOneMesoShop(HiredMerchantArtificial merchant) {
        List<PlayerShopItem> items = merchant.getItems();
        boolean[] protect = rareStockMask(items);

        for (int i = 0; i < items.size(); i++) {
            if (!protect[i]) {
                items.get(i).setPrice(1);
            }
        }
    }

    public static void applyQuittingSaleDiscount(HiredMerchantArtificial merchant) {
        applyDiscountWholeStore(merchant, 0.7);
    }

    public static void applyCheapSaleDiscount(HiredMerchantArtificial merchant) {
        applyDiscountWholeStore(merchant, 0.85);
    }

    public static void applyDiscountWholeStore(HiredMerchantArtificial merchant, double percentage) {
        List<PlayerShopItem> items = merchant.getItems();
        boolean[] protect = rareStockMask(items);

        for (int i = 0; i < items.size(); i++) {
            if (!protect[i]) {
                PlayerShopItem psItem = items.get(i);
                psItem.setPrice((int) (psItem.getPrice() * percentage));
            }
        }
    }

    public static void buyoutSomeItems(HiredMerchantArtificial merchant) {
        for (PlayerShopItem psItem : merchant.getItems()) {
            boolean sold = Math.random() < 0.09; // 9% chance to sell out item
            if (sold) {
                psItem.setBundles((short) 0);
                if (psItem.getBundles() < 1) {
                    psItem.setDoesExist(false);
                }
            }
        }
    }

    public static void applyAdditionalShopMods(HiredMerchantArtificial merchant) {
        increaseQtyForUseEtcInHotrooms(merchant);
    }

    private static void increaseQtyForUseEtcInHotrooms(HiredMerchantArtificial merchant) {
        if (FMEconomyManager.isHotRoom(merchant.getMapId())) {
            for (PlayerShopItem psItem : merchant.getItems()) {
                if (psItem.getItem().getInventoryType() == InventoryType.USE ||
                        psItem.getItem().getInventoryType() == InventoryType.ETC) {
                    psItem.setBundles((short) (psItem.getBundles() * getRandomNumber(5, 8)));
                }
            }
        }
    }
}
