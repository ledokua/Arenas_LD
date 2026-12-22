package net.ledok.arenas_ld.dungeon.run;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.file.FileDungeon;
import net.ledok.arenas_ld.dungeon.file.FileRoom;
import net.ledok.arenas_ld.dungeon.proximity.ProximityMachine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 4.63.0: {@code /arenasld dungeon proximity <x y z>} for staff: the proximity run at a boss spawner, its current
 * encounter and state, who stands in its triggers, and where its live mobs are. Reads only (never loads a chunk).
 */
public final class ProximityDebug {
    private ProximityDebug() {
    }

    /**
     * The report.
     *
     * @param lines one chat line each (plain text, English: a staff tool)
     * @param json  the same as one JSON object, for agents
     */
    public record Report(List<Component> lines, JsonObject json) {
    }

    /** The report for the run at {@code anchor} in {@code level}, or null when no proximity run is there. */
    public static @Nullable Report describe(ServerLevel level, BlockPos anchor) {
        DungeonRun run = null;
        for (DungeonRun candidate : ArenasLdMod.DUNGEON_MANAGER.activeRuns()) {
            if (candidate.dbsPos().equals(anchor) && candidate.dbsDimension().equals(level.dimension())) {
                run = candidate;
                break;
            }
        }
        if (run == null || run.proximity() == null || !level.isLoaded(anchor)
                || !(level.getBlockEntity(anchor) instanceof DungeonBossSpawnerBlockEntity dbs)) {
            return null;
        }
        ProximityRun progress = run.proximity();
        FileDungeon dungeon = ProximityProgression.proximityFile(RoomSource.of(level, dbs));
        List<Component> lines = new ArrayList<>();
        JsonObject json = new JsonObject();
        json.addProperty("run", ProximityProgression.runId(run));
        json.addProperty("phase", run.phase().name().toLowerCase(Locale.ROOT));
        json.addProperty("tick", level.getGameTime());
        lines.add(Component.literal("Proximity run " + ProximityProgression.runId(run) + " (" + run.phase() + ", "
            + run.participants().size() + " players" + (run.testNoPayout() ? ", testNoPayout" : "") + ")"));
        if (dungeon == null) {
            lines.add(Component.literal("The boss spawner's file is not a proximity file now."));
            json.addProperty("file", "");
            return new Report(lines, json);
        }
        json.addProperty("file", dungeon.id().toString());
        ProximityMachine machine = progress.machine();
        String key = progress.current();
        FileRoom room = key.isEmpty() ? null : dungeon.room(key);
        List<String> encounters = dungeon.file().encounters();
        int index = encounters.indexOf(key);
        json.addProperty("encounter", key);
        json.addProperty("encounterIndex", index + 1);
        json.addProperty("encounters", encounters.size());
        json.addProperty("state", machine.state().id());
        json.addProperty("warningLeft", machine.warningLeft());
        json.addProperty("retryLeft", machine.retryLeft());
        json.addProperty("blockedTries", machine.blockedCount());
        JsonArray cleared = new JsonArray();
        progress.cleared().forEach(cleared::add);
        json.add("cleared", cleared);
        lines.add(Component.literal("Encounter " + (key.isEmpty() ? "-" : key) + " (" + (index + 1) + "/"
            + encounters.size() + "): " + machine.state().id()
            + (machine.state() == ProximityMachine.State.WARNING ? ", spawns in " + machine.warningLeft() + " ticks" : "")
            + (machine.state() == ProximityMachine.State.BLOCKED ? ", retry in " + machine.retryLeft() + " ticks" : "")
            + (machine.blockedCount() > 0 ? ", blocked tries " + machine.blockedCount() : "")));
        lines.add(Component.literal("Cleared: " + (progress.cleared().isEmpty() ? "none" : String.join(", ", progress.cleared()))));
        List<String> inside = room == null ? List.of() : ProximityProgression.insideNames(level, run, dungeon, progress);
        JsonArray insideJson = new JsonArray();
        inside.forEach(insideJson::add);
        json.add("inside", insideJson);
        lines.add(Component.literal("In its triggers: " + (inside.isEmpty() ? "nobody" : String.join(", ", inside))));
        UUID boss = progress.boss();
        json.addProperty("boss", boss == null ? "" : boss.toString());
        json.addProperty("bossDied", progress.bossDied());
        if (boss != null) {
            lines.add(Component.literal("Final boss " + boss + (progress.bossDied() ? ": death recorded" : "")));
        }
        JsonArray mobs = new JsonArray();
        int summons = 0;
        if (room != null) {
            for (UUID uuid : room.getAliveMobs()) {
                Entity entity = level.getEntity(uuid);
                JsonObject mob = new JsonObject();
                mob.addProperty("uuid", uuid.toString());
                mob.addProperty("boss", room.getBossMobs().contains(uuid));
                int minions = net.ledok.arenas_ld.util.RunMinions.minionCount(uuid);
                summons += minions;
                mob.addProperty("summons", minions);
                String text;
                if (entity == null) {
                    mob.addProperty("loaded", false);
                    text = "not loaded";
                } else {
                    BlockPos pos = entity.blockPosition();
                    mob.addProperty("loaded", true);
                    mob.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
                    mob.addProperty("x", pos.getX());
                    mob.addProperty("y", pos.getY());
                    mob.addProperty("z", pos.getZ());
                    String health = "";
                    if (entity instanceof LivingEntity living) {
                        mob.addProperty("health", living.getHealth());
                        health = String.format(Locale.ROOT, " %.0f/%.0f HP", living.getHealth(), living.getMaxHealth());
                    }
                    text = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()) + " at " + pos.getX() + " " + pos.getY()
                        + " " + pos.getZ() + health;
                }
                mobs.add(mob);
                lines.add(Component.literal(" - " + (room.getBossMobs().contains(uuid) ? "[boss] " : "") + text
                    + (minions > 0 ? ", " + minions + " summons" : "")));
            }
        }
        json.add("mobs", mobs);
        json.addProperty("summons", summons);
        lines.add(Component.literal("Live mobs: " + mobs.size() + ", summons: " + summons));
        return new Report(lines, json);
    }
}
