package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.SettingsCommands;
import net.ledok.arenas_ld.activity.SettingsPreset;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.util.List;

/**
 * {@code /arenasld activity set|tier} (4.47.0): typed settings go through the controllers' setters, bad values and
 * unknown fields change nothing, and the reward commands stay sanitized. Shared by the Fabric and NeoForge holders.
 */
public final class SettingsCommandsGameTests {
    private static final BlockPos DUNGEON = new BlockPos(1, 1, 1);
    private static final BlockPos RAID = new BlockPos(3, 1, 1);
    private static final BlockPos ARENA = new BlockPos(5, 1, 1);

    private SettingsCommandsGameTests() {
    }

    private static boolean refusedWith(SettingsCommands.Result result, String key) {
        return result.refusal() != null && result.refusal().getContents() instanceof TranslatableContents t
            && t.getKey().equals(key);
    }

    public static void typedSettings(GameTestHelper helper) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(ARENA, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(ARENA);
            ResourceLocation dungeonId = dungeon.activityId();
            ResourceLocation raidId = raid.activityId();
            ResourceLocation arenaId = arena.activityId();
            helper.assertTrue(dungeonId != null && raidId != null && arenaId != null, "controllers have ids");

            // General settings: seconds become ticks, ranges and the setters' own checks refuse bad values.
            helper.assertTrue(SettingsCommands.setGeneral(server, dungeonId, "cooldown_seconds", "90", "gt").refusal() == null,
                "dungeon cooldown set");
            helper.assertTrue(dungeon.getCooldownTicks() == 1800, "90 s is 1800 ticks: " + dungeon.getCooldownTicks());
            helper.assertTrue(refusedWith(SettingsCommands.setGeneral(server, dungeonId, "cooldown_seconds", "-5", "gt"),
                "message.arenas_ld.admin.settings.out_of_range"), "negative cooldown refused");
            helper.assertTrue(refusedWith(SettingsCommands.setGeneral(server, dungeonId, "cooldown", "5", "gt"),
                "message.arenas_ld.admin.settings.unknown_field"), "unknown field refused");
            helper.assertTrue(dungeon.getCooldownTicks() == 1800, "refusals change nothing");
            helper.assertTrue(SettingsCommands.setGeneral(server, dungeonId, "hp_scale_per_player", "0.25", "gt").refusal() == null
                && dungeon.getHpScalePerPlayer() == 0.25, "dungeon HP scale set");
            helper.assertTrue(refusedWith(SettingsCommands.setGeneral(server, dungeonId, "max_party_size", "17", "gt"),
                "message.arenas_ld.admin.settings.out_of_range"), "a dungeon party over 16 refused");

            // Tiers: one field changes, the rest of the tier (reward commands included) is kept.
            TierConfig hard = dungeon.getTierConfigs().get(DifficultyTier.HARD);
            dungeon.setTierConfig(DifficultyTier.HARD, hard.withRewardCommands(List.of("say win @dungeonplayer")));
            helper.assertTrue(SettingsCommands.setTier(server, dungeonId, "hard", "health_multiplier", "3.5", "gt").refusal() == null,
                "dungeon tier health set");
            TierConfig hardNow = dungeon.getTierConfigs().get(DifficultyTier.HARD);
            helper.assertTrue(hardNow.healthMultiplier() == 3.5 && hardNow.damageMultiplier() == hard.damageMultiplier()
                && hardNow.rewardCommands().equals(List.of("say win @dungeonplayer")), "other tier fields kept: " + hardNow);
            helper.assertTrue(refusedWith(SettingsCommands.setTier(server, dungeonId, "hard", "health_multiplier", "0", "gt"),
                "message.arenas_ld.admin.settings.out_of_range"), "a zero multiplier refused");
            helper.assertTrue(refusedWith(SettingsCommands.setTier(server, dungeonId, "hard", "loot_table", "arenas_ld:gt/no_such_table", "gt"),
                "message.arenas_ld.admin.settings.bad_loot_table"), "a missing loot table refused");
            helper.assertTrue(SettingsCommands.setTier(server, dungeonId, "hard", "loot_table", "minecraft:chests/simple_dungeon", "gt").refusal() == null
                && dungeon.getTierConfigs().get(DifficultyTier.HARD).perPlayerLootTable().equals("minecraft:chests/simple_dungeon"),
                "a real loot table accepted");
            helper.assertTrue(SettingsCommands.setTier(server, dungeonId, "hard", "loot_table", "none", "gt").refusal() == null
                && dungeon.getTierConfigs().get(DifficultyTier.HARD).perPlayerLootTable().isEmpty(), "none clears the loot");
            helper.assertTrue(SettingsCommands.setTier(server, dungeonId, "nightmare", "enabled", "false", "gt").refusal() == null
                && !dungeon.getTierConfigs().get(DifficultyTier.NIGHTMARE).enabled(), "a tier switched off");
            helper.assertTrue(refusedWith(SettingsCommands.setTier(server, dungeonId, "extreme", "enabled", "true", "gt"),
                "message.arenas_ld.admin.settings.unknown_tier"), "unknown tier refused");

            // Raids: per-tier HP scale and regeneration; "legendary" names the top tier.
            helper.assertTrue(SettingsCommands.setTier(server, raidId, "legendary", "hp_scale_per_player", "0.3", "gt").refusal() == null,
                "raid tier HP scale set");
            RaidTierConfig legendary = raid.getTierConfig(DifficultyTier.NIGHTMARE);
            helper.assertTrue(legendary.hpScalePerPlayer() == 0.3, "raid HP scale stored: " + legendary);
            helper.assertTrue(SettingsCommands.setTier(server, raidId, "easy", "time_seconds", "900", "gt").refusal() == null
                && raid.getTierConfig(DifficultyTier.EASY).raidTimeSeconds() == 900, "raid time set");
            helper.assertTrue(refusedWith(SettingsCommands.setTier(server, raidId, "easy", "enabled", "maybe", "gt"),
                "message.arenas_ld.admin.settings.bad_bool"), "a bad boolean refused");

            // Arenas: no tiers, the reward curve is a general setting.
            helper.assertTrue(refusedWith(SettingsCommands.setTier(server, arenaId, "easy", "enabled", "true", "gt"),
                "message.arenas_ld.admin.settings.no_tiers"), "arenas have no tiers");
            double xpExp = arena.getRewardXpExp();
            helper.assertTrue(SettingsCommands.setGeneral(server, arenaId, "reward_currency_base", "12.5", "gt").refusal() == null
                && arena.getRewardCurrencyBase() == 12.5 && arena.getRewardXpExp() == xpExp, "one curve value changed");
            helper.assertTrue(SettingsCommands.setGeneral(server, arenaId, "max_wave", "-1", "gt").refusal() == null
                && arena.getMaxWave() == -1, "endless arena");
            helper.succeed();
        });
    }

    /**
     * Presets (4.47.0): an export imports back as no change, an edited preset previews then applies only its
     * changed fields, a bad value or another controller type blocks the whole import, and a tier copy
     * carries the reward commands. In memory only: no file under config/ is written.
     */
    public static void presets(GameTestHelper helper) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);

            com.google.gson.JsonObject preset = SettingsPreset.export(dungeon, "gt");
            helper.assertTrue(SettingsPreset.plan(server, dungeon, preset, "gt").steps().isEmpty()
                && SettingsPreset.plan(server, dungeon, preset, "gt").problems().isEmpty(), "own export is no change");

            preset.getAsJsonObject("general").addProperty("cooldown_seconds", 45);
            preset.getAsJsonObject("tiers").getAsJsonObject("hard").addProperty("health_multiplier", 4.0);
            SettingsPreset.Plan plan = SettingsPreset.plan(server, dungeon, preset, "gt");
            helper.assertTrue(plan.problems().isEmpty() && plan.steps().size() == 2, "two changes previewed: " + plan.steps());
            helper.assertTrue(dungeon.getCooldownTicks() != 900, "a preview changes nothing");
            SettingsPreset.Applied applied = SettingsPreset.apply(server, plan, "gt", "preset_import", "gt");
            helper.assertTrue(applied.refusal() == null && applied.applied() == 2, "both applied");
            helper.assertTrue(dungeon.getCooldownTicks() == 900
                && dungeon.getTierConfigs().get(DifficultyTier.HARD).healthMultiplier() == 4.0, "values stored");

            // One bad value blocks the import as a whole.
            preset.getAsJsonObject("general").addProperty("cooldown_seconds", 10);
            preset.getAsJsonObject("tiers").getAsJsonObject("easy").addProperty("health_multiplier", 0);
            plan = SettingsPreset.plan(server, dungeon, preset, "gt");
            helper.assertTrue(!plan.problems().isEmpty(), "a zero multiplier is a problem");
            helper.assertTrue(SettingsPreset.apply(server, plan, "gt", "preset_import", "gt").applied() == 0
                && dungeon.getCooldownTicks() == 900, "nothing applied with a problem");

            // A dungeon preset never goes onto a raid.
            helper.assertTrue(!SettingsPreset.plan(server, raid, SettingsPreset.export(dungeon, "gt"), "gt").problems().isEmpty(),
                "wrong controller type refused");

            // Tier copy: Normal onto Hard, reward commands included.
            dungeon.setTierConfig(DifficultyTier.NORMAL, dungeon.getTierConfigs().get(DifficultyTier.NORMAL)
                .withRewardCommands(List.of("say normal @dungeonplayer")));
            SettingsPreset.Plan copy = SettingsPreset.planTierCopy(server, dungeon, DifficultyTier.NORMAL, DifficultyTier.HARD, "gt");
            helper.assertTrue(copy.problems().isEmpty() && !copy.steps().isEmpty(), "copy previewed");
            SettingsPreset.apply(server, copy, "gt", "tier_copy", "normal", "hard");
            TierConfig normal = dungeon.getTierConfigs().get(DifficultyTier.NORMAL);
            TierConfig hard = dungeon.getTierConfigs().get(DifficultyTier.HARD);
            helper.assertTrue(hard.equals(normal), "hard is now a copy of normal: " + hard + " vs " + normal);
            helper.succeed();
        });
    }

    /**
     * Admin-ops review fixes (4.47.0): a weekly cooldown is a valid typed value, a loot table that is gone never
     * blocks a copy (unchanged it is no step, changed it is copied as it is), the Dungeon Tool drops its source
     * when switching into or out of copy mode, and a handler's queued body still knows its packet.
     */
    public static void adminOpsReviewFixes(GameTestHelper helper) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            ResourceLocation id = dungeon.activityId();

            helper.assertTrue(SettingsCommands.setGeneral(server, id, "cooldown_seconds", "604800", "gt").refusal() == null
                && dungeon.getCooldownTicks() == 604800 * 20, "a weekly cooldown is accepted: " + dungeon.getCooldownTicks());
            helper.assertTrue(refusedWith(SettingsCommands.setTier(server, id, "hard", "loot_table", "arenas_ld:gt/gone", "gt"),
                "message.arenas_ld.admin.settings.bad_loot_table"), "the typed command still refuses a missing table");

            // A tier holds a table that is gone (a datapack renamed it): its own export plans as no change.
            TierConfig easy = dungeon.getTierConfigs().get(DifficultyTier.EASY);
            dungeon.setTierConfig(DifficultyTier.EASY, new TierConfig(easy.healthMultiplier(), easy.damageMultiplier(),
                "arenas_ld:gt/gone", easy.dungeonTimeSeconds(), easy.enabled(), easy.rewardCurrency(),
                easy.skillExperiencePerWin(), easy.rewardCommands(), easy.allowBlockBreaking(), easy.runLevel()));
            com.google.gson.JsonObject preset = SettingsPreset.export(dungeon, "gt");
            SettingsPreset.Plan same = SettingsPreset.plan(server, dungeon, preset, "gt");
            helper.assertTrue(same.problems().isEmpty() && same.steps().isEmpty(),
                "an unchanged stale table is no problem: " + same.problems() + " " + same.steps());
            // Onto a fresh tier (a restore after the controller was lost): copied as it is, the rest still applies.
            dungeon.setTierConfig(DifficultyTier.EASY, easy);
            dungeon.setCooldownTicks(0);
            SettingsPreset.Plan restore = SettingsPreset.plan(server, dungeon, preset, "gt");
            helper.assertTrue(restore.problems().isEmpty() && restore.steps().size() == 2,
                "cooldown and the stale table planned: " + restore.problems() + " " + restore.steps());
            SettingsPreset.Applied applied = SettingsPreset.apply(server, restore, "gt", "preset_import", "gt");
            helper.assertTrue(applied.refusal() == null && applied.applied() == 2
                && dungeon.getCooldownTicks() == 604800 * 20
                && dungeon.getTierConfigs().get(DifficultyTier.EASY).perPlayerLootTable().equals("arenas_ld:gt/gone"),
                "both applied: " + applied.refusal());

            // Dungeon Tool: a source picked in another mode never becomes the copy source.
            int copy = net.ledok.arenas_ld.item.DungeonToolItem.Mode.COPY_SETTINGS.ordinal();
            int other = copy == 0 ? 1 : 0;
            net.ledok.arenas_ld.util.DungeonToolDataComponent picked = net.ledok.arenas_ld.util.DungeonToolDataComponent.DEFAULT
                .withMode(other).withSource(DUNGEON, helper.getLevel().dimension());
            helper.assertTrue(picked.switchMode(copy, copy).sourcePos().isEmpty(), "into copy mode drops the source");
            helper.assertTrue(picked.withMode(copy).switchMode(other, copy).sourcePos().isEmpty(), "out of copy mode drops it");
            int third = (other + 1) % net.ledok.arenas_ld.item.DungeonToolItem.Mode.values().length == copy
                ? (other + 2) % net.ledok.arenas_ld.item.DungeonToolItem.Mode.values().length
                : (other + 1) % net.ledok.arenas_ld.item.DungeonToolItem.Mode.values().length;
            helper.assertTrue(picked.switchMode(third, copy).sourcePos().isPresent(), "other switches keep it");

            // A body handed to ServerContext.execute runs with its packet marked, queued or not.
            net.minecraft.server.level.ServerPlayer player = helper.makeMockServerPlayerInLevel();
            try {
                String[] seen = new String[1];
                var type = net.ledok.arenas_ld.networking.ModPackets.SetDungeonToolSpawnerPayload.TYPE;
                new net.ledok.arenas_ld.platform.ArenasNetwork.ServerContext(player, type)
                    .execute(() -> seen[0] = net.ledok.arenas_ld.platform.ArenasNetwork.currentServerPayloadId());
                server.execute(() -> {
                    try {
                        helper.assertTrue(type.id().toString().equals(seen[0]), "packet marked in the body: " + seen[0]);
                        helper.assertTrue(net.ledok.arenas_ld.platform.ArenasNetwork.currentServerPayloadId() == null,
                            "the mark is gone afterwards");
                        helper.succeed();
                    } finally {
                        server.getPlayerList().remove(player);
                    }
                });
            } catch (RuntimeException e) {
                server.getPlayerList().remove(player);
                throw e;
            }
        });
    }

    /**
     * Keyed settings (4.47.0, {@code activity settings <id> set|get|keys} and the {@code ArenasApi} wrappers): one flat
     * key per setting in a fixed order, every key through the typed setters (same refusals), reward commands as a JSON
     * list, the run settings on dungeons and raids only.
     */
    public static void keyedSettings(GameTestHelper helper) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(ARENA, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(ARENA);
            ResourceLocation dungeonId = dungeon.activityId();
            ResourceLocation raidId = raid.activityId();
            ResourceLocation arenaId = arena.activityId();

            // keys: general fields, then the run settings, then easy..nightmare with each tier field and reward_commands.
            List<String> keys = net.ledok.arenas_ld.api.ArenasApi.settingKeys(server, dungeonId);
            List<String> general = SettingsCommands.fieldNames(net.ledok.arenas_ld.api.ArenasApi.ActivityType.DUNGEON, false);
            helper.assertTrue(keys.subList(0, general.size()).equals(general), "general fields first: " + keys);
            helper.assertTrue(keys.subList(general.size(), general.size() + 3).equals(List.of("rental", "loot_rolls", "tier_health")),
                "then the run settings: " + keys);
            helper.assertTrue(keys.get(general.size() + 3).startsWith("easy.") && keys.get(keys.size() - 1).equals("nightmare.reward_commands"),
                "then the tiers, easy first, each ending with its reward commands: " + keys);
            helper.assertTrue(keys.contains("hard.reward_currency") && keys.contains("hard.reward_commands"), "tier keys");
            List<String> arenaKeys = net.ledok.arenas_ld.api.ArenasApi.settingKeys(server, arenaId);
            helper.assertTrue(arenaKeys.equals(SettingsCommands.fieldNames(net.ledok.arenas_ld.api.ArenasApi.ActivityType.ARENA, false)),
                "an arena lists only its general fields: " + arenaKeys);
            helper.assertTrue(keys.stream().allMatch(k -> net.ledok.arenas_ld.api.ArenasApi.setting(server, dungeonId, k).isPresent()),
                "every listed key has a value");

            // A tier field through its key, read back through get.
            helper.assertTrue(SettingsCommands.setKey(server, dungeonId, "hard.reward_currency", "500", "gt").refusal() == null,
                "hard.reward_currency set");
            helper.assertTrue(dungeon.getTierConfigs().get(DifficultyTier.HARD).rewardCurrency() == 500
                && "500".equals(net.ledok.arenas_ld.api.ArenasApi.setting(server, dungeonId, "hard.reward_currency").orElse(null)),
                "stored and read back as 500");

            // Reward commands: a JSON list of strings, sanitized; [] clears; anything else is refused unchanged.
            helper.assertTrue(SettingsCommands.setKey(server, dungeonId, "easy.reward_commands",
                "[\"give @dungeonplayer minecraft:diamond 1\"]", "gt").refusal() == null, "reward commands set");
            List<String> easyCommands = dungeon.getTierConfigs().get(DifficultyTier.EASY).rewardCommands();
            helper.assertTrue(easyCommands.size() == 1 && easyCommands.get(0).contains("minecraft:diamond"),
                "the command is stored: " + easyCommands);
            helper.assertTrue(refusedWith(SettingsCommands.setKey(server, dungeonId, "easy.reward_commands", "[1,2]", "gt"),
                "message.arenas_ld.admin.settings.bad_command_list"), "a list of numbers refused");
            helper.assertTrue(refusedWith(SettingsCommands.setKey(server, dungeonId, "easy.reward_commands", "give x", "gt"),
                "message.arenas_ld.admin.settings.bad_command_list"), "non-JSON refused");
            helper.assertTrue(dungeon.getTierConfigs().get(DifficultyTier.EASY).rewardCommands().equals(easyCommands),
                "refusals keep the commands");
            helper.assertTrue(SettingsCommands.setKey(server, dungeonId, "easy.reward_commands", "[]", "gt").refusal() == null
                && dungeon.getTierConfigs().get(DifficultyTier.EASY).rewardCommands().isEmpty(), "[] clears them");

            // Run settings: range-checked, "default" goes back to the global value, show/hide as the older command.
            helper.assertTrue(refusedWith(SettingsCommands.setKey(server, raidId, "loot_rolls", "150", "gt"),
                "message.arenas_ld.admin.settings.out_of_range"), "loot_rolls over 100 refused");
            helper.assertTrue(SettingsCommands.setKey(server, raidId, "loot_rolls", "3", "gt").refusal() == null
                && raid.getRunSettings().hasOwnLootRolls() && raid.getRunSettings().baseLootRolls() == 3, "own loot rolls");
            helper.assertTrue(SettingsCommands.setKey(server, raidId, "loot_rolls", "default", "gt").refusal() == null
                && !raid.getRunSettings().hasOwnLootRolls(), "default restores the global value");
            helper.assertTrue(SettingsCommands.setKey(server, raidId, "tier_health", "hide", "gt").refusal() == null
                && !raid.getRunSettings().showTierHealth(), "tier_health hide");
            helper.assertTrue(refusedWith(SettingsCommands.setKey(server, dungeonId, "rental", "sometimes", "gt"),
                "message.arenas_ld.admin.settings.bad_choice"), "a bad rental mode refused");

            // Arenas have no run settings; unknown keys and tier fields are refused.
            helper.assertTrue(refusedWith(SettingsCommands.setKey(server, arenaId, "rental", "required", "gt"),
                "message.arenas_ld.admin.run_settings_not_supported"), "no run settings on an arena");
            helper.assertTrue(refusedWith(SettingsCommands.setKey(server, dungeonId, "bogus", "1", "gt"),
                "message.arenas_ld.admin.settings.unknown_key"), "unknown key refused");
            helper.assertTrue(SettingsCommands.setKey(server, dungeonId, "hard.bogus", "1", "gt").refusal() != null,
                "unknown tier field refused");

            // The API wrapper: a refusal is a component, success is null and reads back as seconds.
            helper.assertTrue(net.ledok.arenas_ld.api.ArenasApi.setSetting(server, dungeonId, "cooldown_seconds", "abc", "gt") != null,
                "a non-number refused through the API");
            helper.assertTrue(net.ledok.arenas_ld.api.ArenasApi.setSetting(server, dungeonId, "cooldown_seconds", "30", "gt") == null
                && "30s".equals(net.ledok.arenas_ld.api.ArenasApi.setting(server, dungeonId, "cooldown_seconds").orElse(null)),
                "30 seconds set and read back as 30s");
            helper.succeed();
        });
    }
}
