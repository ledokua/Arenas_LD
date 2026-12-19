package net.ledok.arenas_ld.raid.file;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.InstanceKey;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.file.ActivityFiles;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFileCheck;
import net.ledok.arenas_ld.dungeon.file.DungeonFileCommands;
import net.ledok.arenas_ld.dungeon.file.DungeonFileEdit;
import net.ledok.arenas_ld.dungeon.file.DungeonFileExport;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * {@code /arenasld raid …} (4.56.0), the raid twin of {@code /arenasld dungeon …}: {@code list}, {@code check <id>},
 * {@code link <id> [pos] [force]}, {@code unlink <pos> | all <activity>}, {@code export <activity> [instance [id [replace]]]},
 * {@code new <id> [pos]}, {@code edit <id> mob|scaleminions|activity …} and {@code doors [activity] [radius]} (the legacy
 * raid doors still in use). {@code link} refuses while an instance's own setup differs from the file, unless it ends
 * with {@code force}: linking would change that instance.
 */
public final class RaidFileCommands {
    private static final String HEADER = "message.arenas_ld.raid_file.check.header";
    private static final SuggestionProvider<CommandSourceStack> IDS = (ctx, builder) ->
        SharedSuggestionProvider.suggestResource(RaidFiles.FILES.all().keySet(), builder);

    private RaidFileCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        var id = argument("id", ResourceLocationArgument.id()).suggests(IDS);
        var link = literal("link").then(argument("id", ResourceLocationArgument.id()).suggests(IDS)
            .executes(ctx -> linkAll(ctx.getSource(), rl(ctx, "id"), false))
            .then(literal("force").executes(ctx -> linkAll(ctx.getSource(), rl(ctx, "id"), true)))
            .then(argument("pos", BlockPosArgument.blockPos())
                .executes(ctx -> linkOne(ctx.getSource(), rl(ctx, "id"), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), false))
                .then(literal("force").executes(ctx -> linkOne(ctx.getSource(), rl(ctx, "id"),
                    BlockPosArgument.getLoadedBlockPos(ctx, "pos"), true)))));
        var export = literal("export").then(argument("activity", ResourceLocationArgument.id())
            .executes(ctx -> export(ctx.getSource(), rl(ctx, "activity"), 1, null, false))
            .then(argument("instance", IntegerArgumentType.integer(1))
                .executes(ctx -> export(ctx.getSource(), rl(ctx, "activity"), IntegerArgumentType.getInteger(ctx, "instance"),
                    null, false))
                .then(argument("id", ResourceLocationArgument.id())
                    .executes(ctx -> export(ctx.getSource(), rl(ctx, "activity"),
                        IntegerArgumentType.getInteger(ctx, "instance"), rl(ctx, "id"), false))
                    .then(literal("replace").executes(ctx -> export(ctx.getSource(), rl(ctx, "activity"),
                        IntegerArgumentType.getInteger(ctx, "instance"), rl(ctx, "id"), true))))));
        var doors = literal("doors")
            .executes(ctx -> doors(ctx.getSource(), null, RaidLegacyDoors.DEFAULT_RADIUS))
            .then(argument("activity", ResourceLocationArgument.id())
                .executes(ctx -> doors(ctx.getSource(), rl(ctx, "activity"), RaidLegacyDoors.DEFAULT_RADIUS))
                .then(argument("radius", IntegerArgumentType.integer(0, RaidLegacyDoors.MAX_RADIUS))
                    .executes(ctx -> doors(ctx.getSource(), rl(ctx, "activity"),
                        IntegerArgumentType.getInteger(ctx, "radius")))));
        id.then(literal("mob").then(argument("mob", ResourceLocationArgument.id())
            .suggests((c, b) -> SharedSuggestionProvider.suggestResource(BuiltInRegistries.ENTITY_TYPE.keySet(), b))
            .executes(ctx -> edit(ctx, file -> file.withBoss(DungeonFileEdit.withMob(file.boss(), rl(ctx, "mob").toString()))))));
        id.then(literal("scaleminions").then(argument("on", BoolArgumentType.bool())
            .executes(ctx -> edit(ctx, file -> file.withBoss(withScaleMinions(file.boss(), BoolArgumentType.getBool(ctx, "on")))))));
        id.then(literal("activity").then(argument("activity", ResourceLocationArgument.id())
            .executes(ctx -> edit(ctx, file -> file.withActivity(Optional.of(rl(ctx, "activity")))))));
        id.then(literal("startbutton").then(argument("on", BoolArgumentType.bool())
            .executes(ctx -> edit(ctx, file -> file.withStartButton(BoolArgumentType.getBool(ctx, "on"))))));
        id.then(literal("team")
            .then(literal("clear").executes(ctx -> edit(ctx, file -> withTeam(file, ""))))
            .then(argument("team", com.mojang.brigadier.arguments.StringArgumentType.word())
                .executes(ctx -> edit(ctx, file -> withTeam(file,
                    com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "team"))))));
        id.then(literal("box").then(literal("clear").executes(ctx -> edit(ctx, file -> file.withBox(Optional.empty())))));
        return literal("raid")
            .requires(source -> source.hasPermission(2))
            .then(literal("list").executes(ctx -> list(ctx.getSource())))
            .then(literal("check").then(argument("id", ResourceLocationArgument.id()).suggests(IDS)
                .executes(RaidFileCommands::check)))
            .then(link)
            .then(literal("unlink")
                .then(literal("all").then(argument("activity", ResourceLocationArgument.id())
                    .executes(ctx -> unlinkAll(ctx.getSource(), rl(ctx, "activity")))))
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> unlinkOne(ctx.getSource(), BlockPosArgument.getLoadedBlockPos(ctx, "pos")))))
            .then(export)
            .then(literal("new").then(argument("id", ResourceLocationArgument.id())
                .executes(ctx -> newFile(ctx.getSource(), rl(ctx, "id"), null))
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> newFile(ctx.getSource(), rl(ctx, "id"), BlockPosArgument.getLoadedBlockPos(ctx, "pos"))))))
            .then(literal("edit").then(id))
            .then(doors);
    }

    private static ResourceLocation rl(CommandContext<CommandSourceStack> ctx, String name) {
        return ResourceLocationArgument.getId(ctx, name);
    }

    static RaidFile withTeam(RaidFile f, String team) {
        return new RaidFile(f.activity(), f.box(), f.entrance(), f.respawns(), f.boss(), f.startButton(), team);
    }

    static DungeonFile.Spawn withScaleMinions(DungeonFile.Spawn s, boolean on) {
        return new DungeonFile.Spawn(s.at(), s.mobId(), s.spawnCount(), s.spawnOffsets(), s.wave(), s.attributes(),
            s.equipment(), s.nbt(), s.splitStrength(), s.name(), on, s.boss());
    }

    // ---- files ----

    private static Component unknown(ResourceLocation id) {
        return Component.translatableWithFallback("message.arenas_ld.raid_file.unknown",
            "No raid file %s is loaded. It would be %s, or the copy %s (then /reload).", id.toString(),
            RaidFiles.FILES.datapackWhere(id), RaidFiles.FILES.configWhere(id));
    }

    private static Component broken(ActivityFiles.Entry<RaidFile> entry) {
        return Component.translatable("message.arenas_ld.dungeon_file.list.broken", entry.id().toString(), entry.where(),
            entry.error());
    }

    /** The loaded, parsed file; null after telling the source why not. */
    @Nullable
    private static ActivityFiles.Entry<RaidFile> loaded(CommandSourceStack source, ResourceLocation id) {
        ActivityFiles.Entry<RaidFile> entry = RaidFiles.FILES.get(id);
        if (entry == null || !entry.ok()) {
            source.sendFailure(entry == null ? unknown(id) : broken(entry));
            return null;
        }
        return entry;
    }

    /** Writes the working copy of {@code id} and loads it. */
    public static void save(MinecraftServer server, ResourceLocation id, RaidFile file) throws IOException {
        RaidFiles.FILES.writeConfigCopy(id, file, DungeonFileExport.toJson(RaidFile.CODEC, file, server.registryAccess()));
    }

    private static int list(CommandSourceStack source) {
        var all = RaidFiles.FILES.all();
        if (all.isEmpty()) {
            source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.list.none",
                "No raid files are loaded. Put them in %s or %s and /reload.",
                "data/<namespace>/" + RaidFiles.FILES.directory() + "/", "config/arenas_ld/raids/<namespace>/"), false);
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.list.header",
            "Raid files (%s):", all.size()).withStyle(ChatFormatting.GOLD), false);
        for (ActivityFiles.Entry<RaidFile> entry : all.values()) {
            Component line = entry.ok()
                ? Component.translatableWithFallback("message.arenas_ld.raid_file.list.entry", "%s — %s, boss %s",
                    entry.id().toString(), entry.where(), entry.file().boss().mobId())
                : broken(entry).copy().withStyle(ChatFormatting.RED);
            source.sendSuccess(() -> line, false);
        }
        return all.size();
    }

    private static int check(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = rl(ctx, "id");
        ActivityFiles.Entry<RaidFile> entry = RaidFiles.FILES.get(id);
        if (entry == null) {
            source.sendFailure(unknown(id));
            return 0;
        }
        DungeonFileCheck.Report report = check(source.getServer(), entry);
        DungeonFileCommands.print(source, HEADER, entry, report);
        return report.count(DungeonFileCheck.Severity.ERROR) == 0 ? 1 : 0;
    }

    /** Checks a loaded entry: parse error, the file, then every loaded instance of its activity. */
    public static DungeonFileCheck.Report check(MinecraftServer server, ActivityFiles.Entry<RaidFile> entry) {
        DungeonFileCheck.Report report = new DungeonFileCheck.Report();
        if (!entry.ok()) {
            report.error("parse", "The file does not parse: %s", entry.error());
            return report;
        }
        RaidFile file = entry.file();
        RaidFileCheck.checkFile(file, mob -> {
            ResourceLocation key = ResourceLocation.tryParse(mob == null ? "" : mob.trim());
            return key != null && BuiltInRegistries.ENTITY_TYPE.containsKey(key);
        }, report);
        file.activity().ifPresent(activity -> checkInstances(server, entry.id(), file, activity, report));
        return report;
    }

    private static void checkInstances(MinecraftServer server, ResourceLocation id, RaidFile file,
                                       ResourceLocation activity, DungeonFileCheck.Report report) {
        // The index, not ActivityRegistry.resolve: resolve can load a chunk.
        var entry = ActivityRegistry.knownControllers(server).stream()
            .filter(candidate -> activity.equals(candidate.id())).findFirst().orElse(null);
        if (entry == null) {
            report.error("unknown_activity", "Activity %s does not exist (no controller has it)", activity);
            return;
        }
        if (entry.type() != ArenasApi.ActivityType.RAID) {
            report.error("not_a_raid", "Activity %s is not a raid", activity);
            return;
        }
        ServerLevel controllerLevel = server.getLevel(entry.dimension());
        if (controllerLevel == null || !BuilderAccess.ready(controllerLevel, entry.pos())
                || !(controllerLevel.getBlockEntity(entry.pos()) instanceof RaidControllerBlockEntity controller)) {
            report.note("controller_unloaded", "The controller of %s at %s is not loaded, so no instance was checked",
                activity, DungeonFileCheck.pos(entry.pos()));
            return;
        }
        var instances = controller.getInstances();
        if (instances.isEmpty()) {
            report.warn("no_instances", "Activity %s has no instances yet", activity);
        }
        for (int index = 0; index < instances.size(); index++) {
            var instance = instances.get(index);
            BlockPos anchor = instance.spawnerPos();
            ServerLevel level = server.getLevel(instance.dimension());
            if (level == null) {
                report.note("instance_unloaded", "Instance %s at %s is not loaded, so it was not checked (stand near it "
                    + "and check again)", index + 1, DungeonFileCheck.pos(anchor));
                continue;
            }
            RaidFileCheck.checkInstance(file, level, anchor, index + 1, report);
            if (BuilderAccess.ready(level, anchor) && level.getBlockEntity(anchor) instanceof RaidBossSpawnerBlockEntity spawner
                    && !id.equals(spawner.getRaidFileId())) {
                report.warn("raid_instance_not_linked", "Instance %s at %s doesn't run this file yet (/arenasld raid link %s)",
                    index + 1, DungeonFileCheck.pos(anchor), id);
                List<String> differs = RaidFileCheck.differences(file, spawner);
                if (!differs.isEmpty()) {
                    report.warn("instance_differs", "Instance %s at %s: its own setup differs from the file in %s, so "
                        + "linking changes it (link refuses without force)", index + 1, DungeonFileCheck.pos(anchor),
                        String.join(", ", differs));
                }
            }
        }
    }

    // ---- link ----

    @Nullable
    private static RaidControllerBlockEntity controllerOf(CommandSourceStack source, ResourceLocation activity) {
        if (ActivityRegistry.resolve(source.getServer(), activity) instanceof RaidControllerBlockEntity controller) {
            return controller;
        }
        source.sendFailure(Component.translatableWithFallback("message.arenas_ld.raid_file.no_activity",
            "%s is not a raid activity.", activity.toString()));
        return null;
    }

    @Nullable
    private static RaidBossSpawnerBlockEntity spawnerAt(CommandSourceStack source, ServerLevel level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof RaidBossSpawnerBlockEntity spawner) {
            return spawner;
        }
        source.sendFailure(Component.translatableWithFallback("message.arenas_ld.raid_file.not_spawner",
            "There is no Raid Boss Spawner at %s.", pos.toShortString()));
        return null;
    }

    private static boolean runIn(ServerLevel level, BlockPos pos) {
        return RaidRunLifecycle.findRun(level.getServer(), new InstanceKey(level.dimension(), pos)) != null;
    }

    /** Links (or with a null id unlinks) one spawner; refused while a raid runs in that instance. */
    private static boolean setLink(CommandSourceStack source, ServerLevel level, BlockPos pos, @Nullable ResourceLocation id) {
        RaidBossSpawnerBlockEntity spawner = spawnerAt(source, level, pos);
        if (spawner == null) {
            return false;
        }
        if (runIn(level, pos)) {
            source.sendFailure(Component.translatable("message.arenas_ld.dungeon_file.link.running", pos.toShortString()));
            return false;
        }
        spawner.setRaidFileId(id);
        return true;
    }

    /** What linking {@code file} would change in the spawner, empty when it already runs it. */
    private static List<String> wouldChange(ResourceLocation id, RaidFile file, RaidBossSpawnerBlockEntity spawner) {
        return id.equals(spawner.getRaidFileId()) ? List.of() : RaidFileCheck.differences(file, spawner);
    }

    private static void refuseDiffers(CommandSourceStack source, List<String> lines, String retry) {
        source.sendFailure(Component.translatableWithFallback("message.arenas_ld.raid_file.link.differs",
            "Not linked: linking would change these instances. Check with /arenasld raid check, then add \"force\" to "
                + "link anyway: %s", retry));
        for (String line : lines) {
            source.sendFailure(Component.literal("· " + line));
        }
    }

    private static int linkOne(CommandSourceStack source, ResourceLocation id, BlockPos pos, boolean force) {
        ActivityFiles.Entry<RaidFile> entry = loaded(source, id);
        if (entry == null) {
            return 0;
        }
        RaidBossSpawnerBlockEntity spawner = spawnerAt(source, source.getLevel(), pos);
        if (spawner == null) {
            return 0;
        }
        List<String> differs = wouldChange(id, entry.file(), spawner);
        if (!force && !differs.isEmpty()) {
            refuseDiffers(source, List.of(pos.toShortString() + ": " + String.join(", ", differs)),
                "/arenasld raid link " + id + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " force");
            return 0;
        }
        if (!setLink(source, source.getLevel(), pos, id)) {
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.linked_one",
            "The raid at %s now runs the file %s. Check it with /arenasld raid check %s.", pos.toShortString(),
            id.toString(), id.toString()), true);
        return 1;
    }

    private static int linkAll(CommandSourceStack source, ResourceLocation id, boolean force) {
        ActivityFiles.Entry<RaidFile> entry = loaded(source, id);
        if (entry == null) {
            return 0;
        }
        if (entry.file().activity().isEmpty()) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.raid_file.no_activity_field",
                "%s has no \"activity\": link one raid spawner with /arenasld raid link %s <x y z>.", id.toString(),
                id.toString()));
            return 0;
        }
        ResourceLocation activity = entry.file().activity().get();
        RaidControllerBlockEntity controller = controllerOf(source, activity);
        if (controller == null) {
            return 0;
        }
        var instances = controller.getInstances();
        if (!force) {
            List<String> lines = new ArrayList<>();
            for (int index = 0; index < instances.size(); index++) {
                var instance = instances.get(index);
                ServerLevel level = source.getServer().getLevel(instance.dimension());
                if (level != null && level.getBlockEntity(instance.spawnerPos()) instanceof RaidBossSpawnerBlockEntity spawner) {
                    List<String> differs = wouldChange(id, entry.file(), spawner);
                    if (!differs.isEmpty()) {
                        lines.add("#" + (index + 1) + " " + instance.spawnerPos().toShortString() + ": "
                            + String.join(", ", differs));
                    }
                }
            }
            if (!lines.isEmpty()) {
                refuseDiffers(source, lines, "/arenasld raid link " + id + " force");
                return 0;
            }
        }
        int linked = 0;
        for (var instance : instances) {
            ServerLevel level = source.getServer().getLevel(instance.dimension());
            if (level != null && setLink(source, level, instance.spawnerPos(), id)) {
                linked++;
            }
        }
        int count = linked;
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.linked_all",
            "Linked %s of %s instances of %s to the file %s. Check it with /arenasld raid check %s.", count,
            instances.size(), activity.toString(), id.toString(), id.toString()), true);
        return count;
    }

    private static int unlinkOne(CommandSourceStack source, BlockPos pos) {
        if (!setLink(source, source.getLevel(), pos, null)) {
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.unlinked",
            "The raid at %s uses its spawner's own setup again.", pos.toShortString()), true);
        return 1;
    }

    private static int unlinkAll(CommandSourceStack source, ResourceLocation activity) {
        RaidControllerBlockEntity controller = controllerOf(source, activity);
        if (controller == null) {
            return 0;
        }
        int unlinked = 0;
        for (var instance : controller.getInstances()) {
            ServerLevel level = source.getServer().getLevel(instance.dimension());
            if (level != null && setLink(source, level, instance.spawnerPos(), null)) {
                unlinked++;
            }
        }
        int count = unlinked;
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.unlinked_all",
            "%s instances of %s use their spawners' own setup again.", count, activity.toString()), true);
        return count;
    }

    // ---- export, new, edit ----

    private static int export(CommandSourceStack source, ResourceLocation activity, int instance,
                              @Nullable ResourceLocation id, boolean replace) {
        RaidControllerBlockEntity controller = controllerOf(source, activity);
        if (controller == null) {
            return 0;
        }
        var instances = controller.getInstances();
        if (instance > instances.size()) {
            source.sendFailure(Component.translatable("message.arenas_ld.dungeon_file.export.no_instance",
                activity.toString(), instances.size(), instance));
            return 0;
        }
        var state = instances.get(instance - 1);
        ServerLevel level = source.getServer().getLevel(state.dimension());
        RaidBossSpawnerBlockEntity spawner = level == null ? null : spawnerAt(source, level, state.spawnerPos());
        if (spawner == null) {
            return 0;
        }
        ResourceLocation fileId = id != null ? id : activity;
        if (!replace && java.nio.file.Files.exists(RaidFiles.FILES.configDir().resolve(fileId.getNamespace())
                .resolve(fileId.getPath() + ".json"))) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.raid_file.export.exists",
                "%s already exists. Add the id and \"replace\" to overwrite it: /arenasld raid export %s %s %s replace",
                RaidFiles.FILES.configWhere(fileId), activity.toString(), instance, fileId.toString()));
            return 0;
        }
        RaidFileExport.Result result = RaidFileExport.export(spawner, Optional.of(activity));
        try {
            save(source.getServer(), fileId, result.file());
        } catch (Exception e) {
            source.sendFailure(Component.translatable("message.arenas_ld.dungeon_file.export.failed",
                String.valueOf(e.getMessage())));
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.export.done",
            "Exported %s (instance %s at %s) to %s. Nothing runs it until you link it: /arenasld raid link %s",
            activity.toString(), instance, state.spawnerPos().toShortString(), RaidFiles.FILES.configWhere(fileId),
            fileId.toString()).withStyle(ChatFormatting.GREEN), true);
        for (String note : result.notes()) {
            source.sendSuccess(() -> Component.literal("· " + note).withStyle(ChatFormatting.GRAY), false);
        }
        ActivityFiles.Entry<RaidFile> entry = RaidFiles.FILES.get(fileId);
        if (entry != null) {
            DungeonFileCommands.print(source, HEADER, entry, check(source.getServer(), entry));
        }
        return 1;
    }

    /**
     * {@code new <id> [pos]}: a raid file with a zombie boss on top of the spawner and the entrance next to it. With
     * the position of a raid spawner it takes that spawner's own setup (as export does) and links it.
     */
    private static int newFile(CommandSourceStack source, ResourceLocation id, @Nullable BlockPos pos) {
        if (RaidFiles.FILES.get(id) != null) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.raid_file.new.exists",
                "A raid file %s is already loaded (/arenasld raid list).", id.toString()));
            return 0;
        }
        // 4.61.0 (audit M1): a clear error for ids that may not name a file, and never overwrite a copy on disk.
        if (!ActivityFiles.safeFileId(id)) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.activity_file.bad_id",
                "The file id %s is not allowed: use only a-z, 0-9, _ and - (and / between folders), no dots.",
                id.toString()));
            return 0;
        }
        if (RaidFiles.FILES.configCopyExists(id)) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.activity_file.new.file_exists",
                "%s already exists. Edit that file, or delete it first.", RaidFiles.FILES.configWhere(id)));
            return 0;
        }
        RaidFile file = new RaidFile(Optional.empty(), Optional.empty(), new BlockPos(0, 1, 2), List.of(),
            new DungeonFile.Spawn(BlockPos.ZERO, "minecraft:zombie", 0, List.of(), 1, List.of(),
                new net.ledok.arenas_ld.util.EquipmentData(), "", 100, "", true, false));
        RaidBossSpawnerBlockEntity spawner = null;
        if (pos != null) {
            spawner = spawnerAt(source, source.getLevel(), pos);
            if (spawner == null) {
                return 0;
            }
            List<ResourceLocation> owners = net.ledok.arenas_ld.activity.InstanceCheck.linkedTo(source.getServer(),
                source.getLevel().dimension(), pos);
            file = RaidFileExport.export(spawner, owners.size() == 1 ? Optional.of(owners.getFirst()) : Optional.empty()).file();
        }
        try {
            save(source.getServer(), id, file);
        } catch (IOException e) {
            source.sendFailure(Component.translatable("message.arenas_ld.dungeon_file.export.failed",
                String.valueOf(e.getMessage())));
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.new.done",
            "Made %s.", RaidFiles.FILES.configWhere(id)), true);
        if (spawner != null && setLink(source, source.getLevel(), pos, id)) {
            source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.new.linked",
                "Linked the raid spawner at %s to it (the file starts as a copy of its own setup).",
                pos.toShortString()), true);
        }
        return 1;
    }

    /** {@code edit <id> …}: one change to the loaded file, written to the working copy. */
    private static int edit(CommandContext<CommandSourceStack> ctx, UnaryOperator<RaidFile> change) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = rl(ctx, "id");
        ActivityFiles.Entry<RaidFile> entry = loaded(source, id);
        if (entry == null) {
            return 0;
        }
        try {
            save(source.getServer(), id, change.apply(entry.file()));
        } catch (IOException e) {
            source.sendFailure(Component.translatable("message.arenas_ld.dungeon_file.export.failed",
                String.valueOf(e.getMessage())));
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.edit.done",
            "Saved %s.", RaidFiles.FILES.configWhere(id)), true);
        return 1;
    }

    // ---- legacy doors ----

    /**
     * {@code doors [activity] [radius]}: the legacy raid doors (old Linker phase blocks) of every raid instance, or of one
     * activity's. Loads the chunks it searches, {@link RaidLegacyDoors#CHUNKS_PER_TICK} a tick, so the answer comes
     * after a while (about {@code instances × (2·radius+1)² / 40} seconds). Ends with one JSON line for agents.
     */
    private static int doors(CommandSourceStack source, @Nullable ResourceLocation only, int radius) {
        if (RaidLegacyDoors.scanning()) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.raid_file.doors.busy",
                "A legacy door search is already going; wait for its result."));
            return 0;
        }
        List<RaidLegacyDoors.Target> targets = new ArrayList<>();
        for (var known : ActivityRegistry.knownControllers(source.getServer())) {
            if (known.type() != ArenasApi.ActivityType.RAID || (only != null && !only.equals(known.id()))) {
                continue;
            }
            if (!(ActivityRegistry.resolve(source.getServer(), known.id()) instanceof RaidControllerBlockEntity controller)) {
                continue;
            }
            var instances = controller.getInstances();
            for (int index = 0; index < instances.size(); index++) {
                var instance = instances.get(index);
                targets.add(new RaidLegacyDoors.Target(known.id(), index + 1, instance.dimension(), instance.spawnerPos()));
            }
        }
        int side = 2 * Math.min(radius, RaidLegacyDoors.MAX_RADIUS) + 1;
        long seconds = Math.max(1, (long) targets.size() * side * side / (RaidLegacyDoors.CHUNKS_PER_TICK * 20L));
        RaidLegacyDoors.startScan(targets, radius, (found, searched) -> report(source, found, searched, radius));
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.doors.started",
            "Searching %s raid instances for legacy doors (about %s s, %s chunks a tick)...", targets.size(), seconds,
            RaidLegacyDoors.CHUNKS_PER_TICK).withStyle(ChatFormatting.GRAY), false);
        return targets.size();
    }

    private static void report(CommandSourceStack source, List<RaidLegacyDoors.Found> found, int searched, int radius) {
        JsonArray rows = new JsonArray();
        int total = 0;
        for (RaidLegacyDoors.Found f : found) {
            var t = f.target();
            total += f.doors().size();
            StringBuilder line = new StringBuilder();
            JsonArray mains = new JsonArray();
            for (RaidLegacyDoors.Door door : f.doors()) {
                line.append(line.isEmpty() ? "" : "; ").append(door.main().toShortString())
                    .append(" (").append(door.blocks()).append(" blocks)");
                JsonObject d = new JsonObject();
                d.addProperty("main", door.main().getX() + " " + door.main().getY() + " " + door.main().getZ());
                d.addProperty("blocks", door.blocks());
                mains.add(d);
            }
            String text = t.raid() + " #" + t.instance() + " " + t.spawner().toShortString() + " ("
                + t.dimension().location() + "): " + line;
            source.sendSuccess(() -> Component.literal(text).withStyle(ChatFormatting.GOLD), false);
            JsonObject row = new JsonObject();
            row.addProperty("raid", t.raid().toString());
            row.addProperty("instance", t.instance());
            row.addProperty("dimension", t.dimension().location().toString());
            row.addProperty("spawner", t.spawner().getX() + " " + t.spawner().getY() + " " + t.spawner().getZ());
            row.add("doors", mains);
            rows.add(row);
        }
        int doors = total;
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.raid_file.doors.done",
            "%s legacy raid doors in %s raid instances (searched %s chunks each way).", doors, searched, radius)
            .withStyle(doors > 0 ? ChatFormatting.GOLD : ChatFormatting.GREEN), false);
        JsonObject json = new JsonObject();
        json.addProperty("radiusChunks", radius);
        json.addProperty("instances", searched);
        json.add("rows", rows);
        source.sendSuccess(() -> Component.literal(json.toString()).withStyle(ChatFormatting.DARK_GRAY), false);
    }
}
