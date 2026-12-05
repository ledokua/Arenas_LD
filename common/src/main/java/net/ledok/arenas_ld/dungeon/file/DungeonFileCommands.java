package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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
 * {@code unlink <pos> | all <activity>} (4.53.0). The check prints one line per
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
            .then(literal("unlink")
                .then(literal("all")
                    .then(argument("activity", ResourceLocationArgument.id())
                        .executes(ctx -> unlinkAll(ctx.getSource(), ResourceLocationArgument.getId(ctx, "activity")))))
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> linkOne(ctx.getSource(), null, BlockPosArgument.getLoadedBlockPos(ctx, "pos")))));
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
        DungeonFiles.Entry entry = DungeonFiles.get(id);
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
        for (DungeonFiles.Entry entry : all.values()) {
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
        DungeonFiles.Entry entry = DungeonFiles.get(id);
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
    public static DungeonFileCheck.Report check(MinecraftServer server, DungeonFiles.Entry entry) {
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

    private static void print(CommandSourceStack source, DungeonFiles.Entry entry, DungeonFileCheck.Report report) {
        long errors = report.count(DungeonFileCheck.Severity.ERROR);
        long warnings = report.count(DungeonFileCheck.Severity.WARNING);
        long notes = report.count(DungeonFileCheck.Severity.NOTE);
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.dungeon_file.check.header",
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
