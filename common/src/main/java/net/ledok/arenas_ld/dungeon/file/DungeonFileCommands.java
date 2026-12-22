package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * {@code /arenasld dungeon list}, {@code check <id>} (4.52.0), {@code link <id> [pos]} and
 * {@code unlink <pos> | all <activity>} (4.53.0), {@code export <activity> [instance [id [replace]]]} (4.54.0),
 * {@code new <id> [pos]} and {@code edit <id> …} (4.55.0). The check prints one line per
 * finding and ends with one JSON line ({@code {"id", "where", "ok", "errors", "warnings", "issues": [...]}}) for agents.
 */
public final class DungeonFileCommands {
    private static final SuggestionProvider<CommandSourceStack> IDS = (ctx, builder) ->
        SharedSuggestionProvider.suggestResource(DungeonFiles.all().keySet(), builder);

    private DungeonFileCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return literal("dungeon")
            .requires(source -> source.hasPermission(2))
            .then(literal("list").executes(ctx -> list(ctx.getSource())))
            .then(literal("check")
                .then(argument("id", ResourceLocationArgument.id()).suggests(IDS)
                    .executes(DungeonFileCommands::check)))
            .then(literal("link")
                .then(argument("id", ResourceLocationArgument.id()).suggests(IDS)
                    .executes(ctx -> linkAll(ctx.getSource(), ResourceLocationArgument.getId(ctx, "id")))
                    .then(argument("pos", BlockPosArgument.blockPos())
                        .executes(ctx -> linkOne(ctx.getSource(), ResourceLocationArgument.getId(ctx, "id"),
                            BlockPosArgument.getLoadedBlockPos(ctx, "pos"))))))
            .then(literal("export")
                .then(argument("activity", ResourceLocationArgument.id())
                    .executes(ctx -> export(ctx.getSource(), ResourceLocationArgument.getId(ctx, "activity"), 1, null, false))
                    .then(argument("instance", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                        .executes(ctx -> export(ctx.getSource(), ResourceLocationArgument.getId(ctx, "activity"),
                            com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "instance"), null, false))
                        .then(argument("id", ResourceLocationArgument.id())
                            .executes(ctx -> export(ctx.getSource(), ResourceLocationArgument.getId(ctx, "activity"),
                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "instance"),
                                ResourceLocationArgument.getId(ctx, "id"), false))
                            .then(literal("replace")
                                .executes(ctx -> export(ctx.getSource(), ResourceLocationArgument.getId(ctx, "activity"),
                                    com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "instance"),
                                    ResourceLocationArgument.getId(ctx, "id"), true)))))))
            .then(newNode())
            .then(editNode())
            // 4.63.0: the proximity run at a boss spawner (its encounter, state, triggers, live mobs).
            .then(literal("proximity")
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> proximity(ctx.getSource(), BlockPosArgument.getBlockPos(ctx, "pos")))))
            .then(literal("unlink")
                .then(literal("all")
                    .then(argument("activity", ResourceLocationArgument.id())
                        .executes(ctx -> unlinkAll(ctx.getSource(), ResourceLocationArgument.getId(ctx, "activity")))))
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> linkOne(ctx.getSource(), null, BlockPosArgument.getLoadedBlockPos(ctx, "pos")))));
    }

    /**
     * Writes a block dungeon's instance as a config copy (4.54.0) and checks it: the file id defaults to the activity
     * id. Refuses to overwrite an existing copy unless {@code replace}.
     */
    private static int export(CommandSourceStack source, ResourceLocation activity, int instance,
                              @org.jetbrains.annotations.Nullable ResourceLocation id, boolean replace) {
        DungeonControllerBlockEntity controller = controllerOf(source, activity);
        if (controller == null) {
            return 0;
        }
        List<BlockPos> instances = controller.getInstances();
        if (instance > instances.size()) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.export.no_instance",
                "%s has %s instances; there is no instance %s.", activity.toString(), instances.size(), instance));
            return 0;
        }
        BlockPos anchor = instances.get(instance - 1);
        ServerLevel level = source.getServer().getLevel(controller.getInstanceDimension(anchor));
        if (level == null || !(level.getBlockEntity(anchor)
                instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity dbs)) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.link.not_spawner",
                "There is no Dungeon Boss Spawner at %s.", anchor.toShortString()));
            return 0;
        }
        ResourceLocation fileId = id != null ? id : activity;
        java.nio.file.Path target = DungeonFiles.configDir().resolve(fileId.getNamespace()).resolve(fileId.getPath() + ".json");
        if (!replace && java.nio.file.Files.exists(target)) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.export.exists",
                "config/arenas_ld/dungeons/%s/%s.json already exists. Add the id and \"replace\" to overwrite it: "
                    + "/arenasld dungeon export %s %s %s replace", fileId.getNamespace(), fileId.getPath(),
                activity.toString(), instance, fileId.toString()));
            return 0;
        }
        DungeonFileExport.Result result = DungeonFileExport.export(level, dbs, activity);
        try {
            DungeonFiles.writeConfigCopy(fileId, result.file(),
                DungeonFileExport.toJson(result.file(), source.getServer().registryAccess()));
        } catch (Exception e) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.export.failed",
                "Could not write the file: %s", String.valueOf(e.getMessage())));
            return 0;
        }
        int rooms = result.file().rooms().size();
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.dungeon_file.export.done",
            "Exported %s rooms of %s (instance %s at %s) to config/arenas_ld/dungeons/%s/%s.json. Nothing runs it "
                + "until you link it: /arenasld dungeon link %s", rooms, activity.toString(), instance,
            anchor.toShortString(), fileId.getNamespace(), fileId.getPath(), fileId.toString())
            .withStyle(ChatFormatting.GREEN), true);
        for (String note : result.notes()) {
            source.sendSuccess(() -> Component.literal("· " + note).withStyle(ChatFormatting.GRAY), false);
        }
        ActivityFiles.Entry<DungeonFile> entry = DungeonFiles.get(fileId);
        if (entry != null) {
            print(source, entry, check(source.getServer(), entry));
        }
        return rooms;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> newNode() {
        return literal("new")
            .then(argument("id", ResourceLocationArgument.id())
                .executes(ctx -> newFile(ctx.getSource(), ResourceLocationArgument.getId(ctx, "id"), null))
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> newFile(ctx.getSource(), ResourceLocationArgument.getId(ctx, "id"),
                        BlockPosArgument.getLoadedBlockPos(ctx, "pos")))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> editNode() {
        var room = literal("room");
        room.then(literal("add").then(argument("key", StringArgumentType.word())
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.addRoom(file, word(ctx, "key"), "").getKey()))
            .then(argument("name", StringArgumentType.greedyString())
                .executes(ctx -> edit(ctx, file -> DungeonFileEdit.addRoom(file, word(ctx, "key"),
                    StringArgumentType.getString(ctx, "name")).getKey())))));
        room.then(literal("remove").then(roomArg()
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.removeRoom(file, word(ctx, "room"))))));
        room.then(literal("name").then(roomArg().then(argument("name", StringArgumentType.greedyString())
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.rename(file, word(ctx, "room"),
                StringArgumentType.getString(ctx, "name")))))));

        var number = argument("number", IntegerArgumentType.integer(1));
        number.then(literal("remove")
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.removeSpawn(file, word(ctx, "room"), number(ctx)))));
        number.then(literal("mob").then(argument("mob", ResourceLocationArgument.id())
            .suggests((c, b) -> SharedSuggestionProvider.suggestResource(BuiltInRegistries.ENTITY_TYPE.keySet(), b))
            .executes(ctx -> spawn(ctx, s -> DungeonFileEdit.withMob(s,
                ResourceLocationArgument.getId(ctx, "mob").toString())))));
        number.then(literal("count").then(argument("count", IntegerArgumentType.integer(0, 64))
            .executes(ctx -> spawn(ctx, s -> DungeonFileEdit.withCount(s, IntegerArgumentType.getInteger(ctx, "count"))))));
        number.then(literal("wave").then(argument("wave", IntegerArgumentType.integer(1, 100))
            .executes(ctx -> spawn(ctx, s -> DungeonFileEdit.withWave(s, IntegerArgumentType.getInteger(ctx, "wave"))))));
        number.then(literal("boss").then(argument("on", BoolArgumentType.bool())
            .executes(ctx -> spawn(ctx, s -> DungeonFileEdit.withBoss(s, BoolArgumentType.getBool(ctx, "on"))))));

        var id = argument("id", ResourceLocationArgument.id()).suggests(IDS);
        id.then(room);
        id.then(literal("start").then(roomArg()
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.setStart(file, word(ctx, "room"))))));
        id.then(literal("final").then(roomArg()
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.setFinal(file, word(ctx, "room"))))));
        id.then(literal("startbutton").then(argument("on", BoolArgumentType.bool())
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.setStartButton(file, BoolArgumentType.getBool(ctx, "on"))))));
        id.then(literal("autostart").then(roomArg().then(argument("on", BoolArgumentType.bool())
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.setAutoStart(file, word(ctx, "room"),
                BoolArgumentType.getBool(ctx, "on")))))));
        id.then(literal("spawn").then(roomArg().then(number)));
        // 4.63.0: proximity progression (the triggers and spawn alternatives are edited in the JSON).
        id.then(literal("progression")
            .then(literal("doors").executes(ctx -> edit(ctx, file -> DungeonFileEdit.setProgression(file,
                DungeonFile.Progression.DOORS))))
            .then(literal("proximity").executes(ctx -> edit(ctx, file -> DungeonFileEdit.setProgression(file,
                DungeonFile.Progression.PROXIMITY)))));
        id.then(literal("encounters").then(argument("rooms", StringArgumentType.greedyString())
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.setEncounters(file,
                List.of(StringArgumentType.getString(ctx, "rooms").trim().split("\\s+")))))));
        id.then(literal("testnopayout").then(argument("on", BoolArgumentType.bool())
            .executes(ctx -> edit(ctx, file -> DungeonFileEdit.setTestNoPayout(file, BoolArgumentType.getBool(ctx, "on"))))));
        return literal("edit").then(id);
    }

    /** {@code proximity <pos>}: prints the proximity run at that boss spawner, then one JSON line. */
    private static int proximity(CommandSourceStack source, BlockPos pos) {
        net.ledok.arenas_ld.dungeon.run.ProximityDebug.Report report =
            net.ledok.arenas_ld.dungeon.run.ProximityDebug.describe(source.getLevel(), pos);
        if (report == null) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.proximity.none",
                "No proximity run is going on at %s (stand in its dimension).", pos.toShortString()));
            return 0;
        }
        for (Component line : report.lines()) {
            source.sendSuccess(() -> line, false);
        }
        String json = report.json().toString();
        source.sendSuccess(() -> Component.literal(json).withStyle(ChatFormatting.DARK_GRAY), false);
        return 1;
    }

    private static int spawn(CommandContext<CommandSourceStack> ctx, java.util.function.UnaryOperator<DungeonFile.Spawn> change) {
        return edit(ctx, file -> DungeonFileEdit.editSpawn(file, word(ctx, "room"), number(ctx), change));
    }

    private static String word(CommandContext<CommandSourceStack> ctx, String name) {
        return StringArgumentType.getString(ctx, name);
    }

    private static int number(CommandContext<CommandSourceStack> ctx) {
        return IntegerArgumentType.getInteger(ctx, "number");
    }

    /** A room key of the command's file id, suggested from the loaded file. */
    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> roomArg() {
        return argument("room", StringArgumentType.word()).suggests((ctx, builder) -> {
            ActivityFiles.Entry<DungeonFile> entry = DungeonFiles.get(ResourceLocationArgument.getId(ctx, "id"));
            return SharedSuggestionProvider.suggest(entry == null || !entry.ok() ? Set.of() : entry.file().rooms().keySet(),
                builder);
        });
    }

    /**
     * {@code edit}: applies one change to the loaded file and writes the working copy (4.55.0). Builders and agents
     * can also edit the JSON and {@code /reload}.
     */
    private static int edit(CommandContext<CommandSourceStack> ctx, java.util.function.UnaryOperator<DungeonFile> change) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        ActivityFiles.Entry<DungeonFile> entry = DungeonFiles.get(id);
        if (entry == null || !entry.ok()) {
            source.sendFailure(entry == null
                ? Component.translatable("message.arenas_ld.dungeon_file.unknown", id.toString(),
                    "data/" + id.getNamespace() + "/" + DungeonFiles.DIRECTORY + "/" + id.getPath() + ".json",
                    "config/arenas_ld/dungeons/" + id.getNamespace() + "/" + id.getPath() + ".json")
                : Component.translatable("message.arenas_ld.dungeon_file.list.broken", id.toString(), entry.where(),
                    entry.error()));
            return 0;
        }
        DungeonFile changed;
        try {
            changed = change.apply(entry.file());
            DungeonFileTool.save(source.getServer(), id, changed);
        } catch (DungeonFileEdit.EditException e) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.edit." + e.code(),
                e.getMessage(), e.args()));
            return 0;
        } catch (java.io.IOException e) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.export.failed",
                "Could not write the file: %s", String.valueOf(e.getMessage())));
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.dungeon_file.edit.done",
            "Saved config/arenas_ld/dungeons/%s/%s.json (%s rooms).", id.getNamespace(), id.getPath(),
            changed.rooms().size()), true);
        return 1;
    }

    /**
     * {@code new <id> [pos]}: an empty dungeon file as a working copy (4.55.0). With the position of a boss spawner it
     * also links that spawner, and takes its activity when one controller lists it. Then the Dungeon Tool's file mode
     * draws the rooms.
     */
    private static int newFile(CommandSourceStack source, ResourceLocation id, @org.jetbrains.annotations.Nullable BlockPos pos) {
        if (DungeonFiles.get(id) != null) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.new.exists",
                "A dungeon file %s is already loaded (/arenasld dungeon list).", id.toString()));
            return 0;
        }
        // 4.61.0 (audit M1): a clear error for ids that may not name a file, and never overwrite a copy on disk
        // (one that did not load, e.g. a broken JSON is still listed, but a file in a wrong folder is not).
        if (!ActivityFiles.safeFileId(id)) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.activity_file.bad_id",
                "The file id %s is not allowed: use only a-z, 0-9, _ and - (and / between folders), no dots.",
                id.toString()));
            return 0;
        }
        if (DungeonFiles.FILES.configCopyExists(id)) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.activity_file.new.file_exists",
                "%s already exists. Edit that file, or delete it first.", DungeonFiles.FILES.configWhere(id)));
            return 0;
        }
        java.util.Optional<ResourceLocation> activity = java.util.Optional.empty();
        if (pos != null) {
            if (!(source.getLevel().getBlockEntity(pos) instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity)) {
                source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.link.not_spawner",
                    "There is no Dungeon Boss Spawner at %s.", pos.toShortString()));
                return 0;
            }
            List<ResourceLocation> owners = net.ledok.arenas_ld.activity.InstanceCheck.linkedTo(source.getServer(),
                source.getLevel().dimension(), pos);
            if (owners.size() == 1) {
                activity = java.util.Optional.of(owners.getFirst());
            }
        }
        DungeonFile file = new DungeonFile(activity, "", "", java.util.Map.of());
        try {
            DungeonFileTool.save(source.getServer(), id, file);
        } catch (java.io.IOException e) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.export.failed",
                "Could not write the file: %s", String.valueOf(e.getMessage())));
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.dungeon_file.new.done",
            "Made config/arenas_ld/dungeons/%s/%s.json (no rooms yet).", id.getNamespace(), id.getPath()), true);
        if (pos != null && setLink(source, source.getLevel(), pos, id)) {
            source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.dungeon_file.new.linked",
                "Linked the boss spawner at %s to it. Take the Dungeon Tool, pick \"Dungeon file\" mode, click the "
                    + "boss spawner, then right-click the air to add rooms.", pos.toShortString()), true);
        }
        return 1;
    }

    /** The dungeon controller of {@code activity}, loading its chunk; null (with a message) when there is none. */
    @org.jetbrains.annotations.Nullable
    private static DungeonControllerBlockEntity controllerOf(CommandSourceStack source, ResourceLocation activity) {
        if (ActivityRegistry.resolve(source.getServer(), activity) instanceof DungeonControllerBlockEntity controller) {
            return controller;
        }
        source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.link.no_activity",
            "%s is not a dungeon activity.", activity.toString()));
        return null;
    }

    /**
     * Links (or with a null id unlinks) one boss spawner. Refused while a run is in that instance: the run's room
     * states would go.
     */
    private static boolean setLink(CommandSourceStack source, ServerLevel level, BlockPos pos,
                                   @org.jetbrains.annotations.Nullable ResourceLocation id) {
        if (!(level.getBlockEntity(pos) instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity dbs)) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.link.not_spawner",
                "There is no Dungeon Boss Spawner at %s.", pos.toShortString()));
            return false;
        }
        if (runIn(level, pos)) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.link.running",
                "A run is in the instance at %s; try again when it ends.", pos.toShortString()));
            return false;
        }
        dbs.setDungeonFileId(id);
        return true;
    }

    private static boolean runIn(ServerLevel level, BlockPos pos) {
        for (var entry : ActivityRegistry.knownControllers(level.getServer())) {
            ServerLevel controllerLevel = level.getServer().getLevel(entry.dimension());
            if (controllerLevel != null && BuilderAccess.ready(controllerLevel, entry.pos())
                    && controllerLevel.getBlockEntity(entry.pos()) instanceof DungeonControllerBlockEntity controller
                    && controller.getActiveRuns().containsKey(pos)
                    && controller.getInstanceDimension(pos).equals(level.dimension())) {
                return true;
            }
        }
        return false;
    }

    private static int linkOne(CommandSourceStack source, @org.jetbrains.annotations.Nullable ResourceLocation id,
                               BlockPos pos) {
        if (id != null && !DungeonFiles.all().containsKey(id)) {
            source.sendFailure(Component.translatable("message.arenas_ld.dungeon_file.unknown", id.toString(),
                "data/" + id.getNamespace() + "/" + DungeonFiles.DIRECTORY + "/" + id.getPath() + ".json",
                "config/arenas_ld/dungeons/" + id.getNamespace() + "/" + id.getPath() + ".json"));
            return 0;
        }
        if (!setLink(source, source.getLevel(), pos, id)) {
            return 0;
        }
        source.sendSuccess(() -> id == null
            ? Component.translatableWithFallback("message.arenas_ld.dungeon_file.unlinked", "The dungeon at %s uses its "
                + "linked Room Controllers again.", pos.toShortString())
            : Component.translatableWithFallback("message.arenas_ld.dungeon_file.linked_one", "The dungeon at %s now "
                + "runs the file %s. Check it with /arenasld dungeon check %s.", pos.toShortString(), id.toString(),
                id.toString()), true);
        return 1;
    }

    private static int linkAll(CommandSourceStack source, ResourceLocation id) {
        ActivityFiles.Entry<DungeonFile> entry = DungeonFiles.get(id);
        if (entry == null || !entry.ok()) {
            source.sendFailure(entry == null
                ? Component.translatable("message.arenas_ld.dungeon_file.unknown", id.toString(),
                    "data/" + id.getNamespace() + "/" + DungeonFiles.DIRECTORY + "/" + id.getPath() + ".json",
                    "config/arenas_ld/dungeons/" + id.getNamespace() + "/" + id.getPath() + ".json")
                : Component.translatable("message.arenas_ld.dungeon_file.list.broken", id.toString(), entry.where(),
                    entry.error()));
            return 0;
        }
        if (entry.file().activity().isEmpty()) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.dungeon_file.link.no_activity_field",
                "%s has no \"activity\": link one boss spawner with /arenasld dungeon link %s <x y z>.", id.toString(),
                id.toString()));
            return 0;
        }
        ResourceLocation activity = entry.file().activity().get();
        DungeonControllerBlockEntity controller = controllerOf(source, activity);
        if (controller == null) {
            return 0;
        }
        int linked = 0;
        for (BlockPos anchor : controller.getInstances()) {
            ServerLevel level = source.getServer().getLevel(controller.getInstanceDimension(anchor));
            if (level != null && setLink(source, level, anchor, id)) {
                linked++;
            }
        }
        int count = linked;
        int total = controller.getInstances().size();
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.dungeon_file.linked_all",
            "Linked %s of %s instances of %s to the file %s. Check it with /arenasld dungeon check %s.", count, total,
            activity.toString(), id.toString(), id.toString()), true);
        return count;
    }

    private static int unlinkAll(CommandSourceStack source, ResourceLocation activity) {
        DungeonControllerBlockEntity controller = controllerOf(source, activity);
        if (controller == null) {
            return 0;
        }
        int unlinked = 0;
        for (BlockPos anchor : controller.getInstances()) {
            ServerLevel level = source.getServer().getLevel(controller.getInstanceDimension(anchor));
            if (level != null && setLink(source, level, anchor, null)) {
                unlinked++;
            }
        }
        int count = unlinked;
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.dungeon_file.unlinked_all",
            "%s instances of %s use their linked Room Controllers again.", count, activity.toString()), true);
        return count;
    }

    private static int list(CommandSourceStack source) {
        var all = DungeonFiles.all();
        if (all.isEmpty()) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.dungeon_file.list.none",
                "data/<namespace>/" + DungeonFiles.DIRECTORY + "/", "config/arenas_ld/dungeons/<namespace>/"), false);
            return 0;
        }
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.dungeon_file.list.header", all.size())
            .withStyle(ChatFormatting.GOLD), false);
        for (ActivityFiles.Entry<DungeonFile> entry : all.values()) {
            Component line = entry.ok()
                ? Component.translatable("message.arenas_ld.dungeon_file.list.entry", entry.id().toString(), entry.where(),
                    entry.file().rooms().size())
                : Component.translatable("message.arenas_ld.dungeon_file.list.broken", entry.id().toString(), entry.where(),
                    entry.error()).withStyle(ChatFormatting.RED);
            source.sendSuccess(() -> line, false);
        }
        return all.size();
    }

    private static int check(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        ActivityFiles.Entry<DungeonFile> entry = DungeonFiles.get(id);
        if (entry == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.dungeon_file.unknown", id.toString(),
                "data/" + id.getNamespace() + "/" + DungeonFiles.DIRECTORY + "/" + id.getPath() + ".json",
                "config/arenas_ld/dungeons/" + id.getNamespace() + "/" + id.getPath() + ".json"));
            return 0;
        }
        DungeonFileCheck.Report report = check(source.getServer(), entry);
        print(source, entry, report);
        return report.count(DungeonFileCheck.Severity.ERROR) == 0 ? 1 : 0;
    }

    /** Checks a loaded entry: parse error, the file, then every loaded instance of its activity. */
    public static DungeonFileCheck.Report check(MinecraftServer server, ActivityFiles.Entry<DungeonFile> entry) {
        DungeonFileCheck.Report report = new DungeonFileCheck.Report();
        if (!entry.ok()) {
            report.error("parse", "The file does not parse: %s", entry.error());
            return report;
        }
        DungeonFile file = entry.file();
        Set<ResourceLocation> lootTables = Set.copyOf(server.reloadableRegistries()
            .getKeys(net.minecraft.core.registries.Registries.LOOT_TABLE));
        Predicate<String> mobKnown = mob -> {
            ResourceLocation key = ResourceLocation.tryParse(mob == null ? "" : mob.trim());
            return key != null && BuiltInRegistries.ENTITY_TYPE.containsKey(key);
        };
        Predicate<String> lootKnown = table -> {
            ResourceLocation key = ResourceLocation.tryParse(table.trim());
            return key != null && lootTables.contains(key);
        };
        DungeonFileCheck.checkFile(file, mobKnown, lootKnown, report);
        file.activity().ifPresent(activity -> checkInstances(server, entry.id(), file, activity, report));
        return report;
    }

    private static void checkInstances(MinecraftServer server, ResourceLocation id, DungeonFile file,
                                       ResourceLocation activity, DungeonFileCheck.Report report) {
        // The index, not ActivityRegistry.resolve: resolve can load a chunk.
        var entry = ActivityRegistry.knownControllers(server).stream()
            .filter(candidate -> activity.equals(candidate.id())).findFirst().orElse(null);
        if (entry == null) {
            report.error("unknown_activity", "Activity %s does not exist (no controller has it)", activity);
            return;
        }
        if (entry.type() != ArenasApi.ActivityType.DUNGEON) {
            report.error("not_a_dungeon", "Activity %s is not a dungeon", activity);
            return;
        }
        ServerLevel controllerLevel = server.getLevel(entry.dimension());
        if (controllerLevel == null || !BuilderAccess.ready(controllerLevel, entry.pos())
                || !(controllerLevel.getBlockEntity(entry.pos()) instanceof DungeonControllerBlockEntity controller)) {
            report.note("controller_unloaded", "The controller of %s at %s is not loaded, so no instance was checked",
                activity, DungeonFileCheck.pos(entry.pos()));
            return;
        }
        List<BlockPos> instances = controller.getInstances();
        if (instances.isEmpty()) {
            report.warn("no_instances", "Activity %s has no instances yet", activity);
        }
        for (int index = 0; index < instances.size(); index++) {
            BlockPos anchor = instances.get(index);
            ServerLevel level = server.getLevel(controller.getInstanceDimension(anchor));
            if (level == null) {
                report.note("instance_unloaded", "Instance %s at %s is not loaded, so it was not checked (stand near it "
                    + "and check again)", index + 1, DungeonFileCheck.pos(anchor));
                continue;
            }
            DungeonFileCheck.checkInstance(file, level, anchor, index + 1, report);
            if (BuilderAccess.ready(level, anchor)
                    && level.getBlockEntity(anchor) instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity dbs
                    && !id.equals(dbs.getDungeonFileId())) {
                report.warn("instance_not_linked", "Instance %s at %s doesn't run this file yet (/arenasld dungeon link %s)",
                    index + 1, DungeonFileCheck.pos(anchor), id);
            }
        }
    }

    private static void print(CommandSourceStack source, ActivityFiles.Entry<DungeonFile> entry, DungeonFileCheck.Report report) {
        print(source, "message.arenas_ld.dungeon_file.check.header", entry, report);
    }

    /**
     * Prints a check report: a header ({@code headerKey} with the id, where, and the error, warning and note counts),
     * one line per finding (lang key {@code message.arenas_ld.dungeon_file.<code>}) and one JSON line for agents. The
     * raid file check (4.56.0) prints with it too.
     */
    public static void print(CommandSourceStack source, String headerKey, ActivityFiles.Entry<?> entry,
                             DungeonFileCheck.Report report) {
        long errors = report.count(DungeonFileCheck.Severity.ERROR);
        long warnings = report.count(DungeonFileCheck.Severity.WARNING);
        long notes = report.count(DungeonFileCheck.Severity.NOTE);
        source.sendSuccess(() -> Component.translatable(headerKey,
            entry.id().toString(), entry.where(), errors, warnings, notes)
            .withStyle(errors > 0 ? ChatFormatting.RED : ChatFormatting.GREEN), false);
        for (DungeonFileCheck.Issue issue : report.issues()) {
            MutableComponent text = Component.translatableWithFallback("message.arenas_ld.dungeon_file." + issue.code(),
                issue.english(), issue.args().toArray());
            MutableComponent line = switch (issue.severity()) {
                case ERROR -> Component.literal("✖ ").append(text).withStyle(ChatFormatting.RED);
                case WARNING -> Component.literal("⚠ ").append(text).withStyle(ChatFormatting.GOLD);
                case NOTE -> Component.literal("· ").append(text).withStyle(ChatFormatting.GRAY);
            };
            source.sendSuccess(() -> line, false);
        }
        JsonObject json = new JsonObject();
        json.addProperty("id", entry.id().toString());
        json.addProperty("where", entry.where());
        json.addProperty("ok", errors == 0);
        json.addProperty("errors", errors);
        json.addProperty("warnings", warnings);
        JsonArray issues = new JsonArray();
        report.issues().forEach(issue -> issues.add(issue.toJson()));
        json.add("issues", issues);
        source.sendSuccess(() -> Component.literal(json.toString()).withStyle(ChatFormatting.DARK_GRAY), false);
    }
}
