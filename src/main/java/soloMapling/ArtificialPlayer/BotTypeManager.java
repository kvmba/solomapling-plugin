package soloMapling.ArtificialPlayer;

import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.net.server.Server;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotTypes.Blackjack.BlackjackDealerBot;
import soloMapling.ArtificialPlayer.BotTypes.DiceBot;
import soloMapling.ArtificialPlayer.BotTypes.FameBuyerBot;
import soloMapling.ArtificialPlayer.BotTypes.FameMerchantBot;
import soloMapling.ArtificialPlayer.BotTypes.FMBot;
import soloMapling.ArtificialPlayer.BotTypes.GachaBot;
import soloMapling.ArtificialPlayer.BotTypes.HenesysBot;
import soloMapling.ArtificialPlayer.BotTypes.HenesysJQBot;
import soloMapling.ArtificialPlayer.BotTypes.NXMerchantBot;
import soloMapling.ArtificialPlayer.BotTypes.Amoria.AmoriaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ariant.AriantPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Balrog.BalrogPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.BossRaidBot;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.CrimsonwoodPQBot;
import soloMapling.ArtificialPlayer.BotTypes.BossRush.BossRushPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Carnival.CarnivalPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Dojo.DojoPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ellin.EllinPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Henesys.HenesysPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Holiday.HolidayPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Horntail.HorntailPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Magatia.MagatiaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Papulatus.PapulatusPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pyramid.PyramidPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Zakum.ZakumPQBot;
import soloMapling.ArtificialPlayer.BotTypes.ScrollingBot;
import soloMapling.ArtificialPlayer.BotTypes.SellingMerchantBot;
import soloMapling.ArtificialPlayer.BotTypes.BuyingMerchantBot;
import soloMapling.ArtificialPlayer.BotTypes.TutorialBot;
import soloMapling.ArtificialPlayer.BotTypes.GameZoneHostBot;
import soloMapling.ArtificialPlayer.BotTypes.DropGameBot;
import soloMapling.ArtificialPlayer.BotTypes.SocialBot;
import soloMapling.ArtificialPlayer.BotTypes.TestAttackBot;
import soloMapling.ArtificialPlayer.BotTypes.TownWandererBot;
import soloMapling.ArtificialPlayer.BotTypes.TrainingBot;
import soloMapling.ArtificialPlayer.BotTypes.RoamerBot;
import soloMapling.ArtificialPlayer.BotTypes.FollowerBot;
import soloMapling.ArtificialPlayer.BotTypes.CompanionBot;
import soloMapling.companion.CompanionRoster;
import soloMapling.DebugUtilities;

import java.awt.*;
import java.util.List;

import static soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage.getBotById;
import static soloMapling.ArtificialPlayer.BotTypeManager.BotType.FM_BOT;
import static soloMapling.DebugUtilities.debugprint;
import static soloMapling.DebugUtilities.fmt;
import static soloMapling.server.ExecutorServiceManager.runAsync;
import static soloMapling.server.SoloMaplingUtilities.getMapleMapById;

/*
Handle bot types, setting them, activating, stopping bots.
Also include commands for mass bot commands
 */

public class BotTypeManager {

    public enum BotType {
        DICE_BOT {
            @Override
            public void createAndSetBot(Character character) {
                DiceBot diceBot = new DiceBot(character);
                CharacterStorage.addActiveBot(character.getId(), diceBot);
            }
        },
        TUTORIAL_BOT {
            @Override
            public void createAndSetBot(Character character) {
                TutorialBot tutBot = new TutorialBot(character);
                CharacterStorage.addActiveBot(character.getId(), tutBot);
            }
        },
        FM_BOT {
            @Override
            public void createAndSetBot(Character character) {
                FMBot fmBot = new FMBot(character);
                CharacterStorage.addActiveBot(character.getId(), fmBot);
            }
        },
        SCROLL_BOT {
            @Override
            public void createAndSetBot(Character character) {
                ScrollingBot scrollBot = new ScrollingBot(character);
                CharacterStorage.addActiveBot(character.getId(), scrollBot);
            }
        },
        SELLING_MERCHANT_BOT {
            @Override
            public void createAndSetBot(Character character) {
                SellingMerchantBot bot = new SellingMerchantBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        BUYING_MERCHANT_BOT {
            @Override
            public void createAndSetBot(Character character) {
                BuyingMerchantBot bot = new BuyingMerchantBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        NX_MERCHANT_BOT {
            @Override
            public void createAndSetBot(Character character) {
                NXMerchantBot bot = new NXMerchantBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        FAME_MERCHANT_BOT {
            @Override
            public void createAndSetBot(Character character) {
                FameMerchantBot bot = new FameMerchantBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        FAME_BUYER_BOT {
            @Override
            public void createAndSetBot(Character character) {
                CharacterStorage.addActiveBot(character.getId(), new FameBuyerBot(character));
            }
        },
        GACHA_BOT {
            @Override
            public void createAndSetBot(Character character) {
                GachaBot gachaBot = new GachaBot(character);
                CharacterStorage.addActiveBot(character.getId(), gachaBot);
            }
        },
        HENESYS_BOT {
            @Override
            public void createAndSetBot(Character character) {
                HenesysBot henesysBot = new HenesysBot(character);
                CharacterStorage.addActiveBot(character.getId(), henesysBot);
            }
        },
        HENESYS_JQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                HenesysJQBot jqBot = new HenesysJQBot(character);
                CharacterStorage.addActiveBot(character.getId(), jqBot);
            }
        },
        GAME_ZONE_HOST_BOT {
            @Override
            public void createAndSetBot(Character character) {
                GameZoneHostBot bot = new GameZoneHostBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
			}
		},
        BLACKJACK_DEALER {
            @Override
            public void createAndSetBot(Character character) {
                BlackjackDealerBot bjBot = new BlackjackDealerBot(character);
                CharacterStorage.addActiveBot(character.getId(), bjBot);
			}
		},
        DROP_GAME_BOT {
            @Override
            public void createAndSetBot(Character character) {
                DropGameBot bot = new DropGameBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        OPQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                OPQBot opqBot = new OPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), opqBot);
            }
        },
        HENESYS_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                HenesysPQBot hpqBot = new HenesysPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), hpqBot);
            }
        },
        KERNING_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                KerningPQBot kpqBot = new KerningPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), kpqBot);
            }
        },
        LUDI_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                LudiPQBot lpqBot = new LudiPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), lpqBot);
            }
        },
        BOSS_RUSH_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                BossRushPQBot brpqBot = new BossRushPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), brpqBot);
            }
        },
        PIRATE_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                PiratePQBot ppqBot = new PiratePQBot(character);
                CharacterStorage.addActiveBot(character.getId(), ppqBot);
            }
        },
        AMORIA_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                AmoriaPQBot apqBot = new AmoriaPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), apqBot);
            }
        },
        ELLIN_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                EllinPQBot epqBot = new EllinPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), epqBot);
            }
        },
        ZAKUM_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                ZakumPQBot zpqBot = new ZakumPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), zpqBot);
            }
        },
        HORNTAIL_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                HorntailPQBot htpqBot = new HorntailPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), htpqBot);
            }
        },
        MAGATIA_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                MagatiaPQBot mpqBot = new MagatiaPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), mpqBot);
            }
        },
        CARNIVAL_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                CarnivalPQBot cpqBot = new CarnivalPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), cpqBot);
            }
        },
        PYRAMID_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                PyramidPQBot pyrBot = new PyramidPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), pyrBot);
            }
        },
        DOJO_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                DojoPQBot dojoBot = new DojoPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), dojoBot);
            }
        },
        PAPULATUS_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                PapulatusPQBot papBot = new PapulatusPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), papBot);
            }
        },
        BALROG_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                CharacterStorage.addActiveBot(character.getId(), new BalrogPQBot(character));
            }
        },
        BOSS_RAID_BOT {
            @Override
            public void createAndSetBot(Character character) {
                CharacterStorage.addActiveBot(character.getId(), new BossRaidBot(character));
            }
        },
        CWK_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                CharacterStorage.addActiveBot(character.getId(), new CrimsonwoodPQBot(character));
            }
        },
        ARIANT_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                AriantPQBot arpqBot = new AriantPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), arpqBot);
            }
        },
        HOLIDAY_PQ_BOT {
            @Override
            public void createAndSetBot(Character character) {
                HolidayPQBot bot = new HolidayPQBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        SOCIAL_BOT {
            @Override
            public void createAndSetBot(Character character) {
                SocialBot socialBot = new SocialBot(character);
                CharacterStorage.addActiveBot(character.getId(), socialBot);
            }
        },
        TOWN_WANDERER_BOT {
            @Override
            public void createAndSetBot(Character character) {
                TownWandererBot bot = new TownWandererBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        TEST_ATTACK_BOT {
            @Override
            public void createAndSetBot(Character character) {
                TestAttackBot bot = new TestAttackBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        TRAINING_BOT {
            @Override
            public void createAndSetBot(Character character) {
                TrainingBot bot = new TrainingBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        ROAMER_BOT {
            @Override
            public void createAndSetBot(Character character) {
                RoamerBot bot = new RoamerBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        COMPANION_BOT {
            @Override
            public void createAndSetBot(Character character) {
                CompanionBot bot = new CompanionBot(character);
                CompanionRoster.register(character.getId());
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        },
        FOLLOWER_BOT {
            @Override
            public void createAndSetBot(Character character) {
                FollowerBot bot = new FollowerBot(character);
                CharacterStorage.addActiveBot(character.getId(), bot);
            }
        };

        public abstract void createAndSetBot(Character character);
    }

    public static void manuallyStartBot(Character fakechar) {
        manuallyStartBot(fakechar, freshSpawnDelayMs());
    }

    static void startLobbyRecruit(Character bot, BotType type) {
        type.createAndSetBot(bot);
        manuallyStartBot(bot, freshSpawnDelayMs(), true);
    }

    private static long freshSpawnDelayMs() {
        // Freshly spawned: delay the first FSM tick past the spawn choreography window so a
        // new bot never starts acting mid-drop-down/turn-around. The random spread also
        // staggers first actions across a batch.
        return BotGeneration.SPAWN_CHOREOGRAPHY_MAX_MS
                + java.util.concurrent.ThreadLocalRandom.current().nextLong(0, 3000);
    }

    // First-tick delay for a bot that was CONVERTED in place (convertBotType). Unlike a fresh spawn
    // it is already live in-world — often mid-action (hanging on a rope, walking) — so the spawn
    // choreography stagger doesn't apply and only makes it stand around before reacting. Short and
    // slightly jittered so a converted cohort doesn't all act on the same frame.
    private static final long CONVERT_FIRST_TICK_MS = 1200;
    private static final long CONVERT_FIRST_TICK_JITTER_MS = 800;

    public static void manuallyStartBot(Character fakechar, long initialDelayMs) {
        manuallyStartBot(fakechar, initialDelayMs, false);
    }

    private static void manuallyStartBot(Character fakechar, long initialDelayMs, boolean lobbyArrival) {
        BotSM bot = getBotById(fakechar.getId());
        if (bot == null || bot.getRunning()) {
            return;
        }
        bot.setRunning(true);
        if (lobbyArrival) {
            bot.startScheduledTask(initialDelayMs, true);
        } else {
            bot.startScheduledTask(initialDelayMs);
        }
    }

    public static void manuallyStopBot(Character fakechar) {
        // Guarded like its two siblings (manuallyStartBot, startAttackTestBot): a character the
        // bot registry never saw - "!bot spawn" without autoAttack only creates the Character, and
        // "!bot create"/"!bot disconnect" on an unregistered id - reaches here, and the NPE used
        // to be swallowed by the executor's pool task, so the GM just saw a command with no reply.
        BotSM bot = getBotById(fakechar.getId());
        if (bot == null) {
            return;
        }
        bot.setRunning(false);
        bot.stopScheduledTask();
    }

    public static void startAttackTestBot(Character fakechar) {
        BotSM bot = getBotById(fakechar.getId());
        if (bot == null || bot.getRunning()) {
            return;
        }
        bot.setRunning(true);
        bot.startScheduledTask(2000L);
    }

    // Re-type a live bot in place: stop the old FSM, wrap the SAME Character in a new one, start it.
    // Refused mid-trade (trades are sacred - tearing the FSM down would strand the trade partner).
    public static boolean convertBotType(Character fakechar, BotType botType) {
        BotSM existing = getBotById(fakechar.getId());
        if (existing != null) {
            if (existing.getState() == BotSM.BotState.TRADING) {
                debugprint("convertBotType: refused, bot is mid-trade: " + fakechar.getName());
                return false;
            }
            // A bot killed while a player was recruiting it still gets converted (the chat path
            // does not go through the death gate). Its death episode dies with this BotSM, so
            // stand it up here — otherwise the new type starts at zero HP with nobody left to
            // end the episode, and it walks around as an unkillable corpse.
            existing.death().abandon();
            existing.status().clearAll(); // the new type starts clean - no inherited debuffs
            manuallyStopBot(fakechar);
        }
        botType.createAndSetBot(fakechar);
        // Already live in-world (a conversion, not a spawn): skip the spawn-choreography stagger.
        // At 7-10s the bot visibly stands around before reacting — worst when it was mid-action,
        // e.g. a FollowerBot told to "train here" while hanging on a rope.
        manuallyStartBot(fakechar, CONVERT_FIRST_TICK_MS
                + java.util.concurrent.ThreadLocalRandom.current().nextLong(0, CONVERT_FIRST_TICK_JITTER_MS));
        return true;
    }

    // Deliberate stagger on the GM command thread (dev tool, not bot FSM code).
    public static void massCreateBots(Integer start, Integer end, Client c) {
        for (int x = start; x < end; x++) {
            MapleMap map = getMapleMapById(c.getPlayer().getMapId());
            Point pos = c.getPlayer().getPosition();
            BotGeneration.createBot(pos, map);
            BotHelpers.blockingSleep(50);
        }
    }

    public static void createBots(Client c) {
        // Same as massCreateBots: hand over a map looked up by id and let createBot route the
        // bot to a channel and re-resolve the map on it. Resolving the player's own channel
        // here would be undone by that routing anyway.
        MapleMap map = getMapleMapById(c.getPlayer().getMapId());
        Point pos = c.getPlayer().getPosition();
        runAsync(() -> BotGeneration.createBot(pos, map));
    }

    public static void massFMBots(Integer start, Integer end) {
        for (int x = start; x <= end; x++) {
            Character fakechar = BotHelpers.getCharFromChannelStorage(x);
            if (fakechar == null) continue;
            // A mass re-type hits bots that may already be running another type, so it has to go
            // through the stop-then-wrap path - a bare createAndSetBot left the old FSM ticking
            // while the new one never got a wheel entry.
            convertBotType(fakechar, FM_BOT);
        }
    }

    public static void massManualStart(Integer start, Integer end) {
        for (int x = start; x <= end; x++) {
            Character fakechar = BotHelpers.getCharFromChannelStorage(x);
            manuallyStartBot(fakechar);
        }
    }

    public static void massManualStop(Integer start, Integer end) {
        for (int x = start; x <= end; x++) {
            Character fakechar = BotHelpers.getCharFromChannelStorage(x);
            manuallyStopBot(fakechar);
            BotHelpers.blockingSleep(150);
        }
    }

    public static void setBotTypes(List<Integer> botIds, BotType botType) {
        for (Integer id : botIds) {
            Character fakechar = getValidBot(id);
            if (fakechar == null) continue;
            convertBotType(fakechar, botType);
        }
    }

    public static void startBots(List<Integer> botIds) {
        for (Integer id : botIds) {
            Character fakechar = getValidBot(id);
            if (fakechar == null) continue;
            manuallyStartBot(fakechar);
        }
    }

    public static void stopBots(List<Integer> botIds) {
        for (Integer id : botIds) {
            Character fakechar = getValidBot(id);
            if (fakechar == null) continue;
            manuallyStopBot(fakechar);
        }
    }

    public static void setAndStartBots(List<Integer> botIds, BotType botType) {
        // Guarded: now called once per bot (not once per batch), and fmt(...) would be
        // evaluated on every call even with debug printing off.
        if (DebugUtilities.DEBUG) {
            debugprint(fmt("Setting and starting bots to {}. {}", botType, botIds));
        }
        for (Integer id : botIds) {
            Character fakechar = getValidBot(id);
            if (fakechar == null) continue;
            botType.createAndSetBot(fakechar);
            manuallyStartBot(fakechar);
        }
    }

    private static Character getValidBot(Integer id) {
        if (id == null) {
            debugprint("This integer is null. Cannot get valid bot");
            return null;
        }
        Character fakechar = BotHelpers.getCharFromChannelStorage((int) id);
        if (fakechar == null) {
            debugprint(fmt("Failed to get bot: {}", id));
        }
        return fakechar;
    }

}
