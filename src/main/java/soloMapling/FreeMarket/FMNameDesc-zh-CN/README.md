# FMNameDesc-zh-CN

Simplified Chinese word lists for free-market shop names / descriptions, resolved by
`FMShopDescGen` via `LocalizedResources` (`solomapling.language: zh-CN`).

Only files that need translating live here; anything missing falls back to the English
`FMNameDesc/` list. Deliberately not translated:

| File | Why |
|------|-----|
| `emojiFaces.txt` | Language-neutral kaomoji |

## `randomRealMaplestoryIGNs.txt`

Bot character names, localized. This file used to be listed as "deliberately not translated —
v83 character names are latin-only"; that restriction does not hold for this server. The code
path already accepts CJK:

- `CompanionProvisioningInput` validates names against `[a-zA-Z0-9\u4e00-\u9fa5]{2,12}`, and
  `CompanionProvisioningInputTest` asserts CJK names such as `北斗伙伴` pass.
- `FMShopDescGen.displayWidth()` already counts CJK as two cells, so CJK shop titles are laid
  out correctly.
- `PluginResources.openReader()` decodes as UTF-8.

Each entry is a standalone nickname with a real-player feel: everyday handles (`半糖乌龙`,
`小熊不困`), Maple references (`只想穿浴袍`, `刷不到锅盖`), short full-name-style IDs
(`林知夏`, `周予安`) and playful one-liners (`蓝药当水喝`). The list holds exactly 10,000
names, all pure Chinese, with the requested length mix:

| Length | Share | Count |
|--------|-------|-------|
| 3 chars | 5% | 500 |
| 4 chars | 15% | 1,500 |
| 5 chars | 50% | 5,000 |
| 6 chars | 30% | 3,000 |

Draws hand out each curated name once per sweep. When the pool is exhausted it reshuffles and
reuses the authored names; it never appends a number to a stem. Numbered IDs such as
`半糖乌龙123` are deliberately banned: they are the single clearest "this is a bot" tell.

The English fallback in `FMNameDesc/` follows the same policy: 10,000 pure-letter names,
8–12 characters, no digits, symbols, or underscores. That keeps the en-US pool from falling
back to numbered variants when a large world exhausts the old 1,600-name list.

**Job category** — a role word (`圣骑士`, `大主教`, `魔法师`, `弓箭手`, `飞侠`, `海盗` …) claims a
class, but a bot's name and its class used to be rolled independently, so ~36% of names landed on
a bot of a different class. `soloMapling.FreeMarket.BotNamePool` now classifies every name by the
v83 job category its role word asserts and `FMShopDescGen` draws a name that is neutral or matches
the bot's own category. When editing the list, keep the word table in step:

- the five v83 job categories are warrior / magician / bowman / thief / pirate;
- `龙神` / `恶魔` / `天使` are **not** v83 classes and stay neutral (they are flavour, not a claim);
- `勇士` is a warrior word, but `勇士部落` (Perion) is a town and is subtracted explicitly.

**Constraints** — `FMShopDescGen.loadAndShuffleNames()` silently drops any line longer than 12
characters, and shop titles are laid out by display width:

| Rule | Value |
|------|-------|
| Display width (CJK = 2 cells, ASCII = 1) | 6–12 |
| Name length | 3–6 Chinese characters |
| Java `String.length()` | ≤ 12, else the name never gets drawn |
| No spaces or tabs | names are matched as typed |

**Characters** — the loader accepts `A-Z`, `a-z`, `0-9` and simplified-Chinese ideographs
(`U+4E00`-`U+9FA5`), but this zh-CN IGN list is deliberately **pure Chinese**: no Latin letters,
no digits, no symbols. A mixed handle may be legal, but it is not what a mainland player's
character name usually looks like, and a trailing number reads as a bot. `BotIgnWordListTest`
pins both rules.

Nothing else is legal in a name, because a name is drawn with the game's own font and anything
that font lacks renders as `?` or a tofu box. The rule is a whitelist, so it rejects by default
rather than by enumeration — kana (`の パ`), full-width forms (`２`), CJK punctuation, symbols
(`♪ ★ ♡ 〜 °`) and every invisible or control character (zero-width space, BOM,
`0x00`-`0x1F`, `0x7F`, spaces) all fail on the same rule. **No decoration symbols and no
kaomoji are allowed at all.**

Two things are easy to get wrong and are worth naming:

- **Stroke characters are not words.** `丶 丨 灬 丿 乀 亅 彡 乂` sit *inside* the CJK block, so a
  plain "is it a Chinese character?" test lets them through. Players use them as name decoration,
  and they render inconsistently, so they are subtracted explicitly in
  `CompanionProvisioningInput.STROKE_DECORATION` and mirrored in `BotIgnWordListTest`.
- **`灬` is `U+706C`, not `U+7070`.** `U+7070` is `灰`, an ordinary character that appears in
  legitimate names such as `骨灰捡漏`. Confusing the two silently deletes good names.

Both lists must stay in step: if the pool allows a character the provisioner rejects, a generated
name can fail validation at runtime.

Keep entries short (roughly 3–10 characters). Two entries can be concatenated into one shop
title, and `FMClans.txt` names additionally get `[X]` emblem + ASCII borders, which throws
above 17 characters.
