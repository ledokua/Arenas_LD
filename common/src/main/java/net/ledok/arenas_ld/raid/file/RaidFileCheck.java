package net.ledok.arenas_ld.raid.file;

import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFileCheck;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Checks a raid file (4.56.0, {@code /arenasld raid check}): the file on its own ({@link #checkFile}), then each instance
 * of its activity in the world ({@link #checkInstance}). Same report as the dungeon file check (text lines and one JSON
 * line, stable codes); codes that mean the same thing are shared. Never loads a chunk.
 */
public final class RaidFileCheck {
    /** Wider than this (blocks, x or z) and the chunk preload only covers the middle of the box. */
    static final int BIG_BOX = 512;

    private RaidFileCheck() {
    }

    private static String pos(BlockPos pos) {
        return DungeonFileCheck.pos(pos);
    }

    /** Checks the file on its own. */
    public static void checkFile(RaidFile file, Predicate<String> mobKnown, DungeonFileCheck.Report report) {
        DungeonFile.Spawn boss = file.boss();
        if (!mobKnown.test(boss.mobId())) {
            report.error("boss_unknown_mob", "The boss has an unknown mob %s", boss.mobId());
        }
        if (boss.spawnCount() > 1 || boss.spawnOffsets().size() > 1) {
            report.warn("boss_extra_spawns", "A raid spawns one boss: spawnCount and all spawnOffsets after the first "
                + "are not used");
        }
        if (file.activity().isEmpty()) {
            report.warn("no_activity", "The file names no activity, so no instances are checked in the world");
        }
        if (file.respawns().isEmpty()) {
            report.note("no_respawns_raid", "No respawn points: downed players come back at the entrance");
        }
        if (file.box().isEmpty()) {
            report.note("no_arena_box", "No arena box: the stray-boss sweep and the chunk preload use their fixed sizes "
                + "around the spawner");
            return;
        }
        DungeonFile.Box box = file.box().get();
        if (!box.contains(file.entrance())) {
            report.warn("entrance_outside_box", "The entrance %s is outside the arena box", pos(file.entrance()));
        }
        if (!box.contains(file.bossPos())) {
            report.warn("boss_outside_box", "The boss appears at %s, outside the arena box", pos(file.bossPos()));
        }
        for (BlockPos respawn : file.respawns()) {
            if (!box.contains(respawn)) {
                report.warn("respawn_outside_arena", "Respawn %s is outside the arena box", pos(respawn));
            }
        }
        BlockPos size = box.max().subtract(box.min());
        if (size.getX() >= BIG_BOX || size.getZ() >= BIG_BOX) {
            report.warn("box_too_big", "The arena box is %s x %s blocks; the chunk preload only covers its middle %s "
                + "blocks", size.getX() + 1, size.getZ() + 1, BIG_BOX + 16);
        }
    }

    /**
     * Checks one instance (1-based {@code number}) whose raid spawner is at {@code anchor}: every position the file uses
     * must be loaded (else a note and nothing else), the anchor is a raid boss spawner, and the boss, the entrance and
     * the respawn points aren't inside blocks.
     */
    public static void checkInstance(RaidFile file, ServerLevel level, BlockPos anchor, int number,
                                     DungeonFileCheck.Report report) {
        List<BlockPos> positions = new ArrayList<>();
        positions.add(anchor);
        positions.add(anchor.offset(file.entrance()));
        positions.add(anchor.offset(file.bossPos()));
        file.respawns().forEach(respawn -> positions.add(anchor.offset(respawn)));
        for (BlockPos needed : positions) {
            if (!BuilderAccess.ready(level, needed)) {
                report.note("instance_unloaded", "Instance %s at %s is not loaded, so it was not checked (stand near it "
                    + "and check again)", number, pos(anchor));
                return;
            }
        }
        if (!(level.getBlockEntity(anchor) instanceof RaidBossSpawnerBlockEntity)) {
            report.error("anchor_not_raid_spawner", "Instance %s: %s is not a raid boss spawner", number, pos(anchor));
        }
        if (DungeonFileCheck.solid(level, anchor.offset(file.entrance()))) {
            report.warn("entrance_in_block", "Instance %s: the entrance %s is inside a block", number, pos(file.entrance()));
        }
        if (DungeonFileCheck.solid(level, anchor.offset(file.bossPos()))) {
            report.warn("boss_in_block", "Instance %s: the boss appears inside a block at %s", number, pos(file.bossPos()));
        }
        for (BlockPos respawn : file.respawns()) {
            if (DungeonFileCheck.solid(level, anchor.offset(respawn))) {
                report.warn("respawn_in_block_raid", "Instance %s: respawn %s is inside a block", number, pos(respawn));
            }
        }
    }

    /**
     * What differs between a spawner's own setup and the file (as the run would see them): the parts' ids
     * ({@code mob}, {@code attributes}, {@code equipment}, {@code summon}, {@code scale_minions}, {@code boss_position},
     * {@code entrance}, {@code respawns}). Empty when linking the file changes nothing in this instance.
     */
    public static List<String> differences(RaidFile file, RaidBossSpawnerBlockEntity spawner) {
        List<String> parts = new ArrayList<>();
        EntityDefinition own = spawner.getEntityDefinition();
        DungeonFile.Spawn boss = file.boss();
        add(parts, "mob", own.mobId(), boss.mobId());
        add(parts, "attributes", own.attributes(), boss.attributes());
        add(parts, "equipment", own.equipment(), boss.equipment());
        add(parts, "summon", own.nbt(), boss.nbt());
        add(parts, "summon", own.splitStrength(), boss.splitStrength());
        add(parts, "scale_minions", spawner.scalesMinions(), boss.scaleMinions());
        add(parts, "team", spawner.getGroupId().trim(), file.team().trim());
        BlockPos ownBoss = own.spawnOffsets().isEmpty() ? BlockPos.ZERO.above() : own.spawnOffsets().getFirst();
        add(parts, "boss_position", ownBoss, file.bossPos());
        boolean sameDimension = spawner.getLevel() == null
            || spawner.getLevel().dimension().equals(spawner.getEntranceDimension());
        add(parts, "entrance", spawner.getEntranceOffset(), file.entrance());
        if (!sameDimension && !parts.contains("entrance")) {
            parts.add("entrance");
        }
        add(parts, "respawns", new HashSet<>(spawner.getRespawnPointOffsets()), new HashSet<>(file.respawns()));
        return parts;
    }

    private static void add(List<String> parts, String part, Object a, Object b) {
        if (!Objects.equals(a, b) && !parts.contains(part)) {
            parts.add(part);
        }
    }
}
