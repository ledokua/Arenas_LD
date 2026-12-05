package net.ledok.arenas_ld.activity;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.ContextChain;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.activity.InstanceCheck.Problem;
import net.ledok.arenas_ld.activity.InstanceCheck.Severity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.room.RoomEffectData;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.rewards.RewardTable;
import net.ledok.arenas_ld.rewards.RewardTables;
import net.ledok.arenas_ld.stats.RunGear;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.EquipmentData;
import net.ledok.arenas_ld.util.MobArenaMobData;
import net.ledok.arenas_ld.util.MobArenaRewardData;
import net.ledok.arenas_ld.util.RewardCommands;
import net.ledok.arenas_ld.util.RunSplits;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The content half of an activity check ({@code /arenasld activity check <id>}): what an activity hands out and
 * spawns, where {@link InstanceCheck} checks only the wiring. Catches what fails silently at run time: a loot table
 * that doesn't exist (it resolves to {@code LootTable.EMPTY}, so winners get nothing and only the log says so), a
 * tier without a {@code level_N} table (run level -1: no rental level cap, no loot level), reward commands that don't
 * parse, unknown mob, attribute and effect ids, bad summon SNBT, and spawners still on their placed-block defaults
 * (the TEMPLATE dungeons were full of those).
 *
 * <p>Nothing is run or rolled: reward commands are parsed with the server's dispatcher (with a stand-in player name
 * for {@code @dungeonplayer} / {@code @s}), mobs are created and thrown away without entering the world. Instances
 * are copies, so the same problem in every copy is reported once, with how many copies have it. Loads the chunks it
 * looks at, so it is an admin command, not something to run on a timer. Server thread only.
 */
public final class ActivityCheck {
    /** Stands in for the winner's name when a per-player reward command is parsed (a valid Mojang name). */
    private static final String STAND_IN_PLAYER = "ArenasCheck";
    /** Outline lines kept for the {@code full} view; one dungeon can have hundreds of spawners. */
    private static final int MAX_OUTLINE_LINES = 200;

    private ActivityCheck() {
    }

    /**
     * The result of a check.
     *
     * @param problems errors first, each once; a problem found in some instances only says in how many
     * @param outline  what the first instance holds (rooms, spawners, mobs, rewards), for {@code full}; empty otherwise
     */
    public record Report(ResourceLocation id, ArenasApi.ActivityType type, int instances, int instancesWithWiringErrors,
                         List<Problem> problems, List<Component> outline) {
        public long errors() {
            return problems.stream().filter(p -> p.severity() == Severity.ERROR).count();
        }

        public long warnings() {
            return problems.size() - errors();
        }
    }

    /** Checks the activity's controller and every instance; null when the activity isn't known. */
    public static @Nullable Report check(MinecraftServer server, ResourceLocation id, boolean withOutline) {
        ActivityHost host = ActivityRegistry.resolve(server, id);
        if (host == null) {
            return null;
        }
        Run run = new Run(server, withOutline);
        if (host instanceof net.ledok.arenas_ld.util.BrokenSave.Holder holder && holder.brokenSave().has()) {
            // Everything below reads what it holds now: defaults, or only the part of the save that loaded.
            run.controller(Severity.ERROR, Component.translatableWithFallback("message.arenas_ld.check.broken_save",
                "The controller's save failed to load (%s), so this check sees only what loaded. See /arenasld instance check %s.",
                holder.brokenSave().error(), id.toString()));
        }
        // A reward table may pay a tier whose own loot table is empty (replace_tier_loot), so tier() asks it first.
        @Nullable RewardTable rewardTable = RewardTables.forActivity(id);
        List<Located> instances = new ArrayList<>();
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> {
                for (DifficultyTier tier : DifficultyTier.values()) {
                    TierConfig config = c.getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier));
                    if (config.enabled()) {
                        run.tier(tier, config.perPlayerLootTable(), config.runLevel(), config.rewardCurrency(),
                            config.skillExperiencePerWin(), config.rewardCommands(), rewardTable);
                    }
                }
                c.getInstances().forEach(pos -> instances.add(new Located(c.getInstanceDimension(pos), pos)));
            }
            case RaidControllerBlockEntity c -> {
                for (DifficultyTier tier : DifficultyTier.values()) {
                    RaidTierConfig config = c.getTierConfig(tier);
                    if (config.enabled()) {
                        run.tier(tier, config.perPlayerLootTable(), config.runLevel(), config.rewardCurrency(),
                            config.skillExperiencePerWin(), config.rewardCommands(), rewardTable);
                    }
                }
                c.getInstances().forEach(inst -> instances.add(new Located(inst.dimension(), inst.spawnerPos())));
            }
            case ArenaControllerBlockEntity c ->
                c.getInstances().forEach(inst -> instances.add(new Located(inst.dimension(), inst.spawnerPos())));
            default -> {
                return null;
            }
        }
        if (instances.isEmpty()) {
            run.controller(Severity.WARNING, Component.translatable("message.arenas_ld.check.no_instances", id.toString()));
        }
        int wiring = 0;
        for (int i = 0; i < instances.size(); i++) {
            Located instance = instances.get(i);
            run.instance(instance, i == 0);
            // The wiring half: only counted here, the details are /arenasld instance check (positions differ per copy).
            ServerLevel level = server.getLevel(instance.dimension());
            InstanceCheck.Report wired = level == null ? null : InstanceCheck.check(level, instance.pos());
            if (wired != null && wired.errors() > 0) {
                wiring++;
            }
        }
        return new Report(id, host.activityType(), instances.size(), wiring, run.problems(instances.size()), run.outline);
    }

    // ── command ──────────────────────────────────────────────────────────────

    /** Problem lines shown in chat before the rest is summed up (the console gets them all). */
    private static final int MAX_CHAT_PROBLEMS = 25;

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> ACTIVITY_IDS =
        (ctx, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggestResource(
            ArenasApi.activities(ctx.getSource().getServer()).stream().map(ArenasApi.Activity::id), builder);

    /** {@code check <id> [full]} under {@code /arenasld activity}; {@code full} adds the first instance's outline. */
    public static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> node() {
        return net.minecraft.commands.Commands.literal("check")
            .then(net.minecraft.commands.Commands.argument("id", net.minecraft.commands.arguments.ResourceLocationArgument.id())
                .suggests(ACTIVITY_IDS)
                .executes(ctx -> run(ctx.getSource(),
                    net.minecraft.commands.arguments.ResourceLocationArgument.getId(ctx, "id"), false))
                .then(net.minecraft.commands.Commands.literal("full")
                    .executes(ctx -> run(ctx.getSource(),
                        net.minecraft.commands.arguments.ResourceLocationArgument.getId(ctx, "id"), true))));
    }

    private static int run(CommandSourceStack source, ResourceLocation id, boolean full) {
        Report report = check(source.getServer(), id, full);
        if (report == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        String type = report.type().name().toLowerCase(java.util.Locale.ROOT);
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.check.header", id.toString(), type,
            report.instances()).withStyle(net.minecraft.ChatFormatting.GOLD), false);
        for (Component line : report.outline()) {
            source.sendSuccess(() -> Component.literal(" ").append(line).withStyle(net.minecraft.ChatFormatting.GRAY), false);
        }
        // A player's chat is short; the console (MCP eden, the server log) gets every line.
        int shown = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer
            ? Math.min(report.problems().size(), MAX_CHAT_PROBLEMS) : report.problems().size();
        for (int i = 0; i < shown; i++) {
            Problem problem = report.problems().get(i);
            boolean error = problem.severity() == Severity.ERROR;
            Component line = Component.literal(error ? " ✖ " : " ! ").append(problem.message())
                .withStyle(error ? net.minecraft.ChatFormatting.RED : net.minecraft.ChatFormatting.YELLOW);
            source.sendSuccess(() -> line, false);
        }
        if (shown < report.problems().size()) {
            int more = report.problems().size() - shown;
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.more_problems", more)
                .withStyle(net.minecraft.ChatFormatting.GRAY), false);
        }
        if (report.instancesWithWiringErrors() > 0) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.check.wiring", report.instancesWithWiringErrors(),
                report.instances(), id.toString()).withStyle(net.minecraft.ChatFormatting.RED), false);
        }
        long errors = report.errors();
        long warnings = report.warnings();
        source.sendSuccess(() -> (report.problems().isEmpty()
            ? Component.translatable("message.arenas_ld.check.clean")
            : Component.translatable("message.arenas_ld.check.result", errors, warnings))
            .withStyle(errors > 0 ? net.minecraft.ChatFormatting.RED
                : warnings > 0 ? net.minecraft.ChatFormatting.YELLOW : net.minecraft.ChatFormatting.GREEN), false);
        return errors == 0 && report.instancesWithWiringErrors() == 0 ? 1 : 0;
    }

    private record Located(ResourceKey<Level> dimension, BlockPos pos) {
    }

    /** One problem, counted over the instances that have it; {@code first} is where it was seen first. */
    private static final class Seen {
        final Problem problem;
        final @Nullable BlockPos first;
        int count = 1;

        Seen(Problem problem, @Nullable BlockPos first) {
            this.problem = problem;
            this.first = first;
        }
    }

    /** The state of one check: problems keyed by their text (no positions in it, so copies match). */
    private static final class Run {
        final MinecraftServer server;
        final boolean withOutline;
        final Map<String, Seen> seen = new LinkedHashMap<>();
        final List<Component> outline = new ArrayList<>();
        /** Mob id → the problem key it has (or "" for none), so each id is created once per check. */
        final Map<String, String> mobVerdicts = new HashMap<>();
        /** Per-instance de-duplication: one instance reports a problem once even if two spawners share it. */
        Set<String> inThisInstance = new HashSet<>();
        @Nullable ServerLevel level;
        boolean recordOutline;

        Run(MinecraftServer server, boolean withOutline) {
            this.server = server;
            this.withOutline = withOutline;
        }

        // ── collecting ──────────────────────────────────────────────────────

        /** A controller-level problem: once, never counted per instance. */
        void controller(Severity severity, Component message) {
            seen.putIfAbsent(severity + "|" + keyOf(message), new Seen(new Problem(severity, message), null));
        }

        /** A problem inside the current instance at {@code pos}. */
        void add(Severity severity, Component message, BlockPos pos) {
            String key = severity + "|" + keyOf(message);
            if (!inThisInstance.add(key)) {
                return;
            }
            Seen existing = seen.get(key);
            if (existing == null) {
                seen.put(key, new Seen(new Problem(severity, message), pos.immutable()));
            } else {
                existing.count++;
            }
        }

        /**
         * A message's identity from its translation key and arguments, not its rendered text: a server without the
         * mod's language file renders an unknown key as the bare key, which would merge different problems.
         */
        static String keyOf(Object part) {
            if (part instanceof Component component) {
                StringBuilder out = new StringBuilder();
                if (component.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t) {
                    out.append(t.getKey()).append('(');
                    for (Object arg : t.getArgs()) {
                        out.append(keyOf(arg)).append(',');
                    }
                    out.append(')');
                } else {
                    out.append(component.getContents().toString());
                }
                component.getSiblings().forEach(sibling -> out.append('+').append(keyOf(sibling)));
                return out.toString();
            }
            return String.valueOf(part);
        }

        void line(Component text) {
            if (recordOutline && outline.size() < MAX_OUTLINE_LINES) {
                outline.add(text);
            } else if (recordOutline && outline.size() == MAX_OUTLINE_LINES) {
                outline.add(Component.translatable("message.arenas_ld.check.outline_cut"));
            }
        }

        List<Problem> problems(int instances) {
            List<Problem> out = new ArrayList<>();
            for (Seen s : seen.values()) {
                Component message = s.problem.message();
                if (s.first != null) {
                    message = instances > 1
                        ? Component.translatable("message.arenas_ld.check.in_instances", message, s.count, instances,
                            s.first.toShortString())
                        : Component.translatable("message.arenas_ld.check.at", message, s.first.toShortString());
                }
                out.add(new Problem(s.problem.severity(), message));
            }
            // Errors first (stable), as InstanceCheck does, so a cut-off chat list never hides one.
            out.sort(java.util.Comparator.comparing(Problem::severity));
            return List.copyOf(out);
        }

        // ── tiers ───────────────────────────────────────────────────────────

        /** {@code explicitLevel}: the tier's admin-set run level, -1 = parsed from the loot table. */
        void tier(DifficultyTier tier, String lootTable, int explicitLevel, long currency, int skillXp,
                  List<String> commands, @Nullable RewardTable rewardTable) {
            Component where = Component.translatable("message.arenas_ld.check.where_tier", ActivityHost.difficultyId(tier));
            String table = lootTable == null ? "" : lootTable.trim();
            // The activity's reward table pays this tier itself (its pools join the same delivery), so an empty
            // tier loot table is how replace_tier_loot is meant to be set up, not a gap.
            boolean paidByTable = rewardTable != null && rewardTable.hasPoolsFor(tier);
            if (table.isEmpty() && !paidByTable) {
                controller(Severity.WARNING, Component.translatable("message.arenas_ld.check.tier_no_loot", where));
            } else if (lootTableProblem(where, table, null) && RunGear.levelFor(explicitLevel, table) < 0) {
                controller(Severity.WARNING, Component.translatable("message.arenas_ld.check.no_run_level", where, table));
            }
            if (table.isEmpty() && !paidByTable && currency <= 0 && skillXp <= 0 && commands.isEmpty()) {
                controller(Severity.WARNING, Component.translatable("message.arenas_ld.check.pays_nothing", where));
            }
            commands(where, commands, null);
            if (withOutline) {
                int level = RunGear.levelFor(explicitLevel, table);
                outline.add(Component.translatable("message.arenas_ld.check.outline_tier", ActivityHost.difficultyId(tier),
                    table.isEmpty() ? "-" : table, level, currency, skillXp, commands.size()));
            }
        }

        /**
         * Reports an unparseable or missing loot table (an error: winners get nothing from it). Returns true when
         * the table exists. {@code pos} null = a controller-level setting.
         */
        boolean lootTableProblem(Component where, String id, @Nullable BlockPos pos) {
            ResourceLocation location = ResourceLocation.tryParse(id);
            Component message = null;
            if (location == null) {
                message = Component.translatable("message.arenas_ld.check.loot_bad_id", where, id);
            } else if (server.reloadableRegistries().getLootTable(ResourceKey.create(Registries.LOOT_TABLE, location))
                == LootTable.EMPTY) {
                // A missing table comes back as the shared EMPTY instance (the test LootPreview and settings use).
                message = Component.translatable("message.arenas_ld.check.loot_missing", where, id);
            }
            if (message == null) {
                return true;
            }
            if (pos == null) {
                controller(Severity.ERROR, message);
            } else {
                add(Severity.ERROR, message, pos);
            }
            return false;
        }

        /**
         * Parses each reward command with the dispatcher at command-block level (what they run at), without running
         * it. A per-player command is parsed with a stand-in name; it may still need the real winner, so a failure
         * there is only a warning. Loot tables a {@code loot ... loot <table>} command names are checked too.
         */
        void commands(Component where, List<String> commands, @Nullable BlockPos pos) {
            if (commands.isEmpty()) {
                return;
            }
            ServerLevel at = level != null ? level : server.overworld();
            CommandSourceStack source = server.createCommandSourceStack().withLevel(at).withPermission(2)
                .withSuppressedOutput();
            var dispatcher = server.getCommands().getDispatcher();
            for (int i = 0; i < commands.size(); i++) {
                String command = RewardCommands.clean(commands.get(i));
                if (command.isEmpty()) {
                    continue;
                }
                boolean perPlayer = RewardCommands.isPerPlayer(command);
                String parsedText = perPlayer ? RewardCommands.resolve(command, STAND_IN_PLAYER) : command;
                String error = parseError(dispatcher, source, parsedText);
                Component commandWhere = Component.translatable("message.arenas_ld.check.where_command", where, i + 1);
                if (error != null) {
                    Component message = Component.translatable(perPlayer
                        ? "message.arenas_ld.check.command_bad_player" : "message.arenas_ld.check.command_bad",
                        commandWhere, command, error);
                    Severity severity = perPlayer ? Severity.WARNING : Severity.ERROR;
                    if (pos == null) controller(severity, message); else add(severity, message, pos);
                }
                for (String table : LootPreview.tablesInCommands(List.of(command))) {
                    lootTableProblem(commandWhere, table, pos);
                }
            }
        }

        private static @Nullable String parseError(com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher,
                                                   CommandSourceStack source, String command) {
            try {
                ParseResults<CommandSourceStack> parsed = dispatcher.parse(command, source);
                net.minecraft.commands.Commands.validateParseResults(parsed);
                // A prefix of a real command ("give") parses cleanly but has nothing to run.
                if (ContextChain.tryFlatten(parsed.getContext().build(command)).isEmpty()) {
                    return CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create().getMessage();
                }
                return null;
            } catch (CommandSyntaxException e) {
                return e.getMessage();
            } catch (RuntimeException e) {
                return e.toString();
            }
        }

        // ── instances ───────────────────────────────────────────────────────

        void instance(Located instance, boolean first) {
            inThisInstance = new HashSet<>();
            recordOutline = withOutline && first;
            level = server.getLevel(instance.dimension());
            if (level == null) {
                add(Severity.ERROR, Component.translatable("message.arenas_ld.check.instance_missing",
                    instance.dimension().location().toString()), instance.pos());
                return;
            }
            BlockPos pos = instance.pos();
            if (recordOutline) {
                outline.add(Component.translatable("message.arenas_ld.check.outline_instance",
                    pos.toShortString() + " (" + instance.dimension().location() + ")"));
            }
            BlockEntity be = level.getBlockEntity(pos);
            switch (be) {
                case DungeonBossSpawnerBlockEntity dbs -> dungeon(dbs);
                case RaidBossSpawnerBlockEntity raid when raid.getRaidFileId() != null ->
                    // 4.56.0: the file's own check covers its boss and positions.
                    line(Component.translatableWithFallback("message.arenas_ld.check.outline_raid_file",
                        "Runs the raid file %s (/arenasld raid check %s)", raid.getRaidFileId().toString(),
                        raid.getRaidFileId().toString()));
                case RaidBossSpawnerBlockEntity raid -> {
                    Component where = Component.translatable("message.arenas_ld.check.where_boss");
                    entity(where, raid.getEntityDefinition(), RAID_BOSS_DEFAULT, pos);
                    line(Component.translatable("message.arenas_ld.check.outline_boss", describe(raid.getEntityDefinition())));
                }
                case ArenaSpawnerBlockEntity arena -> arena(arena);
                case null, default -> add(Severity.ERROR, Component.translatable("message.arenas_ld.check.instance_missing",
                    instance.dimension().location().toString()), pos);
            }
        }

        private void dungeon(DungeonBossSpawnerBlockEntity dbs) {
            if (dbs.getDungeonFileId() != null) {
                // 4.53.0: the file's own check covers its mobs, rewards and rooms.
                line(Component.translatableWithFallback("message.arenas_ld.check.outline_file",
                    "Runs the dungeon file %s (/arenasld dungeon check %s)", dbs.getDungeonFileId().toString(),
                    dbs.getDungeonFileId().toString()));
                return;
            }
            Set<BlockPos> visited = new HashSet<>();
            List<BlockPos> rooms = dbs.getRooms();
            for (int r = 0; r < rooms.size(); r++) {
                BlockPos roomPos = rooms.get(r);
                // A missing room is a wiring problem: instance check reports it.
                if (!(level.getBlockEntity(roomPos) instanceof RoomControllerBlockEntity room)) {
                    continue;
                }
                String label = room.getRoomName().isBlank() ? "#" + (r + 1) : room.getRoomName();
                Component roomWhere = Component.translatable("message.arenas_ld.check.where_room", label);
                RoomObjectiveConfig objective = room.getObjective();
                List<BlockPos> spawners = room.getSpawnerPositions();
                line(Component.translatable("message.arenas_ld.check.outline_room", label,
                    objective.type().getSerializedName(), spawners.size(), room.getDoorPositions().size()));
                if (spawners.isEmpty() && (objective.type() == RoomObjectiveConfig.Type.KILL_ALL
                    || objective.type() == RoomObjectiveConfig.Type.KILL_BOSS)) {
                    add(Severity.WARNING, Component.translatable("message.arenas_ld.check.room_no_spawners", roomWhere), roomPos);
                }
                if (objective.type() == RoomObjectiveConfig.Type.PROTECT) {
                    Component protectWhere = Component.translatable("message.arenas_ld.check.where_protect", label);
                    mob(protectWhere, objective.protectMobId(), roomPos);
                    attributes(protectWhere, objective.protectAttributes(), roomPos);
                }
                reward(roomWhere, room.getRoomReward(), roomPos);
                for (int s = 0; s < spawners.size(); s++) {
                    BlockPos spawnerPos = spawners.get(s);
                    if (!visited.add(spawnerPos)) {
                        continue;
                    }
                    BlockEntity spawner = level.getBlockEntity(spawnerPos);
                    if (spawner instanceof MobSpawnerBlockEntity mobs) {
                        String name = mobs.getSpawnerName() == null || mobs.getSpawnerName().isBlank()
                            ? "#" + (s + 1) : mobs.getSpawnerName();
                        Component where = Component.translatable("message.arenas_ld.check.where_spawner", name, label);
                        entity(where, mobs.getEntityDefinition(), EntityDefinition.DEFAULT, spawnerPos);
                        line(Component.translatable("message.arenas_ld.check.outline_spawner", name,
                            describe(mobs.getEntityDefinition())));
                    } else if (spawner instanceof DungeonBossSpawnerBlockEntity boss) {
                        Component where = Component.translatable("message.arenas_ld.check.where_room_boss", label);
                        entity(where, boss.getEntityDefinition(), DUNGEON_BOSS_DEFAULT, spawnerPos);
                        line(Component.translatable("message.arenas_ld.check.outline_boss", describe(boss.getEntityDefinition())));
                    }
                    // Anything else is a wiring problem (instance check).
                }
            }
        }

        private void arena(ArenaSpawnerBlockEntity arena) {
            BlockPos pos = arena.getBlockPos();
            List<MobArenaMobData> mobs = arena.getMobs();
            for (int i = 0; i < mobs.size(); i++) {
                MobArenaMobData mob = mobs.get(i);
                Component where = Component.translatable("message.arenas_ld.check.where_arena_mob", i + 1);
                mob(where, mob.mobId, pos);
                nbt(where, mob.nbt, pos);
                attributes(where, mob.attributes, pos);
                if (DEFAULT_ARENA_MOB.mobId.equals(mob.mobId) && mob.attributes.isEmpty() && mob.nbt.isBlank()
                    && mob.equipment.equals(new EquipmentData())) {
                    add(Severity.WARNING, Component.translatable("message.arenas_ld.check.placeholder", where, mob.mobId), pos);
                }
                line(Component.translatable("message.arenas_ld.check.outline_arena_mob", i + 1, mob.mobId, mob.weight,
                    mob.minWave, mob.maxWave == Integer.MAX_VALUE ? "∞" : String.valueOf(mob.maxWave),
                    Component.translatable(mob.isBoss ? "message.arenas_ld.check.boss" : "message.arenas_ld.check.regular")));
            }
            List<MobArenaRewardData> rewards = arena.getRewards();
            for (int i = 0; i < rewards.size(); i++) {
                MobArenaRewardData reward = rewards.get(i);
                Component where = Component.translatable("message.arenas_ld.check.where_arena_reward", i + 1);
                String table = reward.lootTableId == null ? "" : reward.lootTableId.trim();
                if (table.isEmpty()) {
                    add(Severity.WARNING, Component.translatable("message.arenas_ld.check.reward_no_loot", where), pos);
                } else {
                    lootTableProblem(where, table, pos);
                }
                line(Component.translatable("message.arenas_ld.check.outline_arena_reward", i + 1,
                    table.isEmpty() ? "-" : table, reward.rolls, reward.minWave, reward.maxWave, reward.waveFrequency));
            }
        }

        private void reward(Component where, RoomRewardConfig reward, BlockPos pos) {
            String table = reward.lootTableId() == null ? "" : reward.lootTableId().trim();
            if (!table.isEmpty()) {
                lootTableProblem(where, table, pos);
            }
            for (RoomEffectData effect : reward.effects()) {
                ResourceLocation id = ResourceLocation.tryParse(effect.effectId());
                if (id == null || !BuiltInRegistries.MOB_EFFECT.containsKey(id)) {
                    add(Severity.ERROR, Component.translatable("message.arenas_ld.check.effect_unknown", where,
                        effect.effectId()), pos);
                }
            }
            commands(where, reward.commands(), pos);
            if (!reward.isEmpty()) {
                line(Component.translatable("message.arenas_ld.check.outline_reward", table.isEmpty() ? "-" : table,
                    reward.currency(), reward.skillXp(), reward.effects().size(), reward.commands().size()));
            }
        }

        // ── mobs ────────────────────────────────────────────────────────────

        private void entity(Component where, EntityDefinition def, EntityDefinition placedDefault, BlockPos pos) {
            mob(where, def.mobId(), pos);
            nbt(where, def.nbt(), pos);
            attributes(where, def.attributes(), pos);
            // Still exactly what a freshly placed block holds: nobody set this spawner up.
            if (def.mobId().equals(placedDefault.mobId()) && def.attributes().equals(placedDefault.attributes())
                && def.nbt().isBlank() && def.equipment().equals(new EquipmentData())) {
                add(Severity.WARNING, Component.translatable("message.arenas_ld.check.placeholder", where, def.mobId()), pos);
            }
        }

        private void mob(Component where, String mobId, BlockPos pos) {
            String verdict = mobVerdicts.computeIfAbsent(mobId == null ? "" : mobId, this::mobVerdict);
            if (!verdict.isEmpty()) {
                add(Severity.ERROR, Component.translatable(verdict, where, mobId), pos);
            }
        }

        /** The problem key for a mob id, or "" when it spawns. Creates the mob once (never added to the world). */
        private String mobVerdict(String mobId) {
            Optional<EntityType<?>> type = EntityType.byString(mobId);
            if (type.isEmpty()) {
                return "message.arenas_ld.check.mob_unknown";
            }
            try {
                Entity entity = type.get().create(level != null ? level : server.overworld());
                boolean living = entity instanceof LivingEntity;
                if (entity != null) {
                    entity.discard();
                }
                return living ? "" : "message.arenas_ld.check.mob_not_living";
            } catch (RuntimeException e) {
                return "message.arenas_ld.check.mob_not_living";
            }
        }

        private void nbt(Component where, @Nullable String snbt, BlockPos pos) {
            String problem = RunSplits.nbtProblem(snbt);
            if (problem != null) {
                add(Severity.ERROR, Component.translatable("message.arenas_ld.check.nbt_bad", where, problem), pos);
            }
        }

        private void attributes(Component where, List<AttributeData> attributes, BlockPos pos) {
            for (AttributeData attribute : attributes) {
                ResourceLocation id = ResourceLocation.tryParse(attribute.id());
                if (id == null || !BuiltInRegistries.ATTRIBUTE.containsKey(id)) {
                    add(Severity.WARNING, Component.translatable("message.arenas_ld.check.attribute_unknown", where,
                        attribute.id()), pos);
                }
            }
        }

        private static String describe(EntityDefinition def) {
            StringBuilder out = new StringBuilder(def.mobId()).append(" x").append(Math.max(1, def.spawnCount()));
            if (def.wave() > 1) out.append(", wave ").append(def.wave());
            if (!def.attributes().isEmpty()) {
                out.append(", ").append(def.attributes().stream()
                    .map(a -> a.id().replaceFirst("^minecraft:generic\\.", "") + "=" + SettingsCommands.number(a.value()))
                    .collect(java.util.stream.Collectors.joining(" ")));
            }
            if (!def.nbt().isBlank()) out.append(", nbt ").append(def.nbt().length() > 60
                ? def.nbt().substring(0, 60) + "…" : def.nbt());
            return out.toString();
        }
    }

    // What a freshly placed block holds (see each block entity's field initializer).
    private static final EntityDefinition DUNGEON_BOSS_DEFAULT = EntityDefinition.DEFAULT.withMobId("minecraft:zombie");
    private static final EntityDefinition RAID_BOSS_DEFAULT = new EntityDefinition("minecraft:zombie", List.of(
        new AttributeData("minecraft:generic.max_health", 300.0),
        new AttributeData("minecraft:generic.attack_damage", 15.0)), new EquipmentData());
    private static final MobArenaMobData DEFAULT_ARENA_MOB = new MobArenaMobData();
}
