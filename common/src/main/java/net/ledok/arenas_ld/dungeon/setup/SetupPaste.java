package net.ledok.arenas_ld.dungeon.setup;

import net.ledok.arenas_ld.activity.AdminLog;
import net.ledok.arenas_ld.activity.InstanceOverview;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.networking.SpawnerPacketHandlers;
import net.ledok.arenas_ld.util.ConfigCopy;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * The paste itself (4.48.0), in two steps so the preview shows exactly what Apply writes:
 * <ol>
 *   <li>{@link #pasteRoom} / {@link #pasteSpawner} are pure: from the clipboard's snapshot and the target's current
 *       snapshot they build the target's snapshot after the paste, plus the preview lines.</li>
 *   <li>{@link #writeRoom} / {@link #writeSpawner} put a snapshot onto the blocks through the block entities' own
 *       setters (never raw NBT, so runtime state stays the block's). Undo writes the before-snapshot the same way.</li>
 * </ol>
 * Every written block is recorded in the admin change log first and refreshes open Instance Overviews and editors.
 */
public final class SetupPaste {
    private SetupPaste() {
    }

    /** Lines a preview shows at most (the rest is counted). */
    static final int MAX_LINES = 40;

    // ---- pure: build the result ----

    /**
     * The target room after pasting {@code src} onto {@code dst} with {@code mask}; adds the preview lines (one per
     * changed block, plus skipped spawners) to {@code lines} and returns the number of changed blocks in {@code changed[0]}.
     */
    static RoomSnapshot pasteRoom(RoomSnapshot src, RoomSnapshot dst, int mask, List<Component> lines, int[] changed) {
        boolean positions = PasteOption.POSITIONS.in(mask);
        RoomObjectiveConfig from = src.objective();
        RoomObjectiveConfig base = PasteOption.OBJECTIVE.in(mask) ? from : dst.objective();
        RoomObjectiveConfig place = positions ? from : dst.objective();
        RoomObjectiveConfig objective = new RoomObjectiveConfig(base.type(), base.surviveSeconds(),
            base.surviveWaveIntervalSeconds(), base.protectMobId(), base.protectStationary(), place.protectOffset(),
            List.copyOf(base.protectAttributes()), base.entryPercent(), place.zoneCornerA(), place.zoneCornerB(),
            base.maxAliveMobs(), base.autoStart());
        String name = PasteOption.NAME.in(mask) ? src.name() : dst.name();
        // Only what is taken from the clipboard is sanitized: the target's own values stay exactly as they are, so a
        // part left off is never reported (or written) as changed, and undo puts back the exact old values.
        RoomRewardConfig reward = PasteOption.REWARD.in(mask) ? RoomRewardConfig.sanitized(src.reward()) : dst.reward();
        List<BlockPos> respawns = positions ? src.respawnOffsets() : dst.respawnOffsets();

        List<SpawnerSnapshot> spawners = new ArrayList<>(dst.spawners());
        List<SpawnerMatcher.Match> matches = SpawnerMatcher.match(src.pos(), src.spawners(), dst.pos(), dst.spawners());
        List<Component> spawnerLines = new ArrayList<>();
        int spawnerMask = mask & ~PasteOption.NAME.bit();
        if (PasteOption.SPAWNER_NAMES.in(mask)) {
            spawnerMask |= PasteOption.NAME.bit();
        }
        for (SpawnerMatcher.Match match : matches) {
            SpawnerSnapshot before = dst.spawners().get(match.target());
            SpawnerSnapshot source = src.spawners().get(match.source());
            SpawnerSnapshot after = pasteSpawner(source, before, spawnerMask, positions);
            spawners.set(match.target(), after);
            ConfigCopy parts = spawnerParts(before, after);
            if (parts.any()) {
                changed[0]++;
                spawnerLines.add(Component.translatable("screen.arenas_ld.setup.line.spawner", before.label(),
                    before.pos().toShortString(), source.label(),
                    Component.translatable("screen.arenas_ld.setup.match." + match.how().id()), parts.summary()));
            }
        }
        RoomSnapshot after = new RoomSnapshot(dst.pos(), name, objective, reward, List.copyOf(respawns),
            List.copyOf(spawners), dst.unloaded());
        ConfigCopy roomParts = roomParts(dst, after);
        if (roomParts.any()) {
            changed[0]++;
            lines.add(Component.translatable("screen.arenas_ld.setup.line.room", dst.label(), roomParts.summary()));
        }
        lines.addAll(spawnerLines);
        int unmatched = src.spawners().size() - matches.size();
        if (unmatched > 0) {
            lines.add(Component.translatable("screen.arenas_ld.setup.line.unmatched", unmatched)
                .withStyle(ChatFormatting.YELLOW));
        }
        if (!dst.unloaded().isEmpty()) {
            lines.add(Component.translatable("screen.arenas_ld.setup.line.target_unloaded", dst.unloaded().size())
                .withStyle(ChatFormatting.YELLOW));
        }
        if (!src.unloaded().isEmpty()) {
            lines.add(Component.translatable("screen.arenas_ld.setup.line.source_unloaded", src.unloaded().size())
                .withStyle(ChatFormatting.YELLOW));
        }
        return after;
    }

    /**
     * {@code dst} after taking {@code src}'s setup: {@link PasteOption#MOBS} mob id, attributes, equipment, summon data,
     * split strength and minion scaling; {@link PasteOption#WAVES} the wave; {@link PasteOption#COUNTS} the count (not
     * for a boss spawner); {@link PasteOption#NAME} the name (mob spawners only); {@code positions} the spawn positions.
     */
    static SpawnerSnapshot pasteSpawner(SpawnerSnapshot src, SpawnerSnapshot dst, int mask, boolean positions) {
        // The clipboard's values are sanitized; the target's own stay as they are (see pasteRoom).
        EntityDefinition s = src.def().sanitized();
        EntityDefinition d = dst.def();
        boolean mobs = PasteOption.MOBS.in(mask);
        EntityDefinition def = new EntityDefinition(
            mobs ? s.mobId() : d.mobId(),
            new ArrayList<>(mobs ? s.attributes() : d.attributes()),
            (mobs ? s.equipment() : d.equipment()).copy(),
            PasteOption.COUNTS.in(mask) && !dst.boss() ? s.spawnCount() : d.spawnCount(),
            List.copyOf(positions ? s.spawnOffsets() : d.spawnOffsets()),
            PasteOption.WAVES.in(mask) ? s.wave() : d.wave(),
            mobs ? s.nbt() : d.nbt(),
            mobs ? s.splitStrength() : d.splitStrength());
        String name = PasteOption.NAME.in(mask) && !dst.boss() ? src.name() : dst.name();
        return new SpawnerSnapshot(dst.pos(), dst.boss(), name, def, mobs ? src.scaleMinions() : dst.scaleMinions());
    }

    /** Which parts of a spawner differ between {@code a} and {@code b}. */
    static ConfigCopy spawnerParts(SpawnerSnapshot a, SpawnerSnapshot b) {
        ConfigCopy parts = new ConfigCopy();
        parts.compare("mob", a.def().mobId(), b.def().mobId());
        parts.compare("attributes", a.def().attributes(), b.def().attributes());
        parts.compare("equipment", a.def().equipment(), b.def().equipment());
        parts.compare("summon", a.def().nbt(), b.def().nbt());
        parts.compare("summon", a.def().splitStrength(), b.def().splitStrength());
        parts.compare("count", a.def().spawnCount(), b.def().spawnCount());
        parts.compare("wave", a.def().wave(), b.def().wave());
        parts.compare("spawn_positions", a.def().spawnOffsets(), b.def().spawnOffsets());
        parts.compare("scale_minions", a.scaleMinions(), b.scaleMinions());
        parts.compare("name", a.name(), b.name());
        return parts;
    }

    /** Which room-level parts differ between {@code a} and {@code b} (not its spawners). */
    static ConfigCopy roomParts(RoomSnapshot a, RoomSnapshot b) {
        ConfigCopy parts = new ConfigCopy();
        parts.compare("name", a.name(), b.name());
        RoomObjectiveConfig x = a.objective();
        RoomObjectiveConfig y = b.objective();
        parts.compare("objective", settingsOnly(x), settingsOnly(y));
        parts.compare("entry_percent", x.entryPercent(), y.entryPercent());
        parts.compare("reward", a.reward(), b.reward());
        parts.compare("respawns", a.respawnOffsets(), b.respawnOffsets());
        parts.compare("protect_position", x.protectOffset(), y.protectOffset());
        parts.compare("goal_zone", List.of(x.zoneCornerA(), x.zoneCornerB()), List.of(y.zoneCornerA(), y.zoneCornerB()));
        return parts;
    }

    private static RoomObjectiveConfig settingsOnly(RoomObjectiveConfig cfg) {
        return new RoomObjectiveConfig(cfg.type(), cfg.surviveSeconds(), cfg.surviveWaveIntervalSeconds(),
            cfg.protectMobId(), cfg.protectStationary(), Optional.empty(), cfg.protectAttributes(),
            RoomObjectiveConfig.DEFAULT_ENTRY_PERCENT, Optional.empty(), Optional.empty(), cfg.maxAliveMobs(),
            cfg.autoStart());
    }

    // ---- undo: revert only what the paste changed ----

    /**
     * What an undo writes for a room: per room part and per spawner part, the {@code before} value only where the
     * paste changed it ({@code before} differs from {@code after}) and nobody changed it since ({@code now} still equals
     * {@code after}). Parts edited since the paste keep their current value and are added to {@code kept}; parts the
     * paste never touched are left alone. Only the spawners the paste changed are listed; {@code nowSpawner} gives a
     * spawner's current snapshot (null when not loaded or no longer that kind: it is then written as before, which
     * counts as skipped).
     */
    static RoomSnapshot revertRoom(RoomSnapshot before, RoomSnapshot after, RoomSnapshot now,
                                   Function<SpawnerSnapshot, SpawnerSnapshot> nowSpawner, ConfigCopy kept) {
        RoomObjectiveConfig b = before.objective();
        RoomObjectiveConfig a = after.objective();
        RoomObjectiveConfig n = now.objective();
        // The objective's settings go back as one part; pick() hands back its own argument, so identity tells which.
        RoomObjectiveConfig oldSettings = settingsOnly(b);
        RoomObjectiveConfig settings = pick(oldSettings, settingsOnly(a), settingsOnly(n), "objective", kept)
            == oldSettings ? b : n;
        int entry = pick(b.entryPercent(), a.entryPercent(), n.entryPercent(), "entry_percent", kept);
        Optional<BlockPos> protect = pick(b.protectOffset(), a.protectOffset(), n.protectOffset(), "protect_position", kept);
        List<Optional<BlockPos>> zone = pick(List.of(b.zoneCornerA(), b.zoneCornerB()),
            List.of(a.zoneCornerA(), a.zoneCornerB()), List.of(n.zoneCornerA(), n.zoneCornerB()), "goal_zone", kept);
        RoomObjectiveConfig objective = new RoomObjectiveConfig(settings.type(), settings.surviveSeconds(),
            settings.surviveWaveIntervalSeconds(), settings.protectMobId(), settings.protectStationary(), protect,
            List.copyOf(settings.protectAttributes()), entry, zone.get(0), zone.get(1), settings.maxAliveMobs(),
            settings.autoStart());

        List<SpawnerSnapshot> spawners = new ArrayList<>();
        for (SpawnerSnapshot pasted : after.spawners()) {
            SpawnerSnapshot old = before.spawnerAt(pasted.pos());
            if (old == null || !spawnerParts(old, pasted).any()) {
                continue; // the paste did not write this spawner
            }
            SpawnerSnapshot current = nowSpawner.apply(old);
            spawners.add(current == null ? old : revertSpawner(old, pasted, current, kept));
        }
        return new RoomSnapshot(now.pos(),
            pick(before.name(), after.name(), now.name(), "name", kept),
            objective,
            pick(before.reward(), after.reward(), now.reward(), "reward", kept),
            pick(before.respawnOffsets(), after.respawnOffsets(), now.respawnOffsets(), "respawns", kept),
            List.copyOf(spawners), now.unloaded());
    }

    /** What an undo writes for one spawner: see {@link #revertRoom}. */
    static SpawnerSnapshot revertSpawner(SpawnerSnapshot before, SpawnerSnapshot after, SpawnerSnapshot now,
                                         ConfigCopy kept) {
        EntityDefinition b = before.def();
        EntityDefinition a = after.def();
        EntityDefinition n = now.def();
        List<Object> summon = pick(List.of(b.nbt(), b.splitStrength()), List.of(a.nbt(), a.splitStrength()),
            List.of(n.nbt(), n.splitStrength()), "summon", kept);
        EntityDefinition def = new EntityDefinition(
            pick(b.mobId(), a.mobId(), n.mobId(), "mob", kept),
            new ArrayList<>(pick(b.attributes(), a.attributes(), n.attributes(), "attributes", kept)),
            pick(b.equipment(), a.equipment(), n.equipment(), "equipment", kept).copy(),
            pick(b.spawnCount(), a.spawnCount(), n.spawnCount(), "count", kept),
            List.copyOf(pick(b.spawnOffsets(), a.spawnOffsets(), n.spawnOffsets(), "spawn_positions", kept)),
            pick(b.wave(), a.wave(), n.wave(), "wave", kept),
            (String) summon.get(0),
            (Integer) summon.get(1));
        return new SpawnerSnapshot(now.pos(), now.boss(), pick(before.name(), after.name(), now.name(), "name", kept),
            def, pick(before.scaleMinions(), after.scaleMinions(), now.scaleMinions(), "scale_minions", kept));
    }

    /**
     * One part for an undo: unchanged by the paste → {@code now}; changed by it and not since → {@code before};
     * changed since → {@code now}, and the part goes into {@code kept} (when given).
     */
    private static <T> T pick(T before, T after, T now, String part, @Nullable ConfigCopy kept) {
        if (Objects.equals(before, after)) {
            return now;
        }
        if (Objects.equals(now, after)) {
            return before;
        }
        if (kept != null) {
            kept.compare(part, after, now);
        }
        return now;
    }

    /** The current snapshot of the spawner {@code like} was taken from: loaded and still the same kind, else null. */
    static @Nullable SpawnerSnapshot current(ServerLevel level, SpawnerSnapshot like) {
        BlockEntity be = BuilderAccess.ifLoaded(level, like.pos());
        return like.fits(be) ? SpawnerSnapshot.capture(be) : null;
    }

    // ---- writing ----

    /** Result of a write: blocks changed, and blocks skipped because they were gone or not loaded. */
    record Written(int changed, int skipped) {
        Written plus(Written other) {
            return new Written(changed + other.changed, skipped + other.skipped);
        }
    }

    /**
     * Puts {@code snapshot} onto its room and the room's spawners it lists. Only loaded blocks of the right type are
     * written (nothing is loaded); unchanged blocks are not touched. Runtime state is left alone, so a room with a
     * run on it takes the new setup from its next wave.
     */
    static Written writeRoom(ServerPlayer actor, ServerLevel level, RoomSnapshot snapshot, String via) {
        if (!(BuilderAccess.ifLoaded(level, snapshot.pos()) instanceof RoomControllerBlockEntity room)) {
            return new Written(0, 1 + snapshot.spawners().size());
        }
        Written result = new Written(0, 0);
        RoomSnapshot now = RoomSnapshot.capture(level, room);
        if (roomParts(now, snapshot).any()) {
            touch(actor, level, room, via);
            room.setRoomName(snapshot.name());
            room.setObjective(snapshot.objective());
            room.setRoomReward(snapshot.reward()); // sanitized in pasteRoom when it came from the clipboard
            room.setRespawnPointOffsets(snapshot.respawnOffsets());
            result = result.plus(new Written(1, 0));
        }
        for (SpawnerSnapshot spawner : snapshot.spawners()) {
            result = result.plus(writeSpawner(actor, level, spawner, via));
        }
        SpawnerPacketHandlers.broadcastRoomControllerSnapshot(actor, room);
        return result;
    }

    /** Puts {@code snapshot} onto its spawner, when loaded and of the same kind; unchanged spawners are not touched. */
    static Written writeSpawner(ServerPlayer actor, ServerLevel level, SpawnerSnapshot snapshot, String via) {
        BlockEntity be = BuilderAccess.ifLoaded(level, snapshot.pos());
        if (!snapshot.fits(be)) {
            return new Written(0, 1);
        }
        SpawnerSnapshot now = SpawnerSnapshot.capture(be);
        if (now == null || !spawnerParts(now, snapshot).any()) {
            return new Written(0, 0);
        }
        touch(actor, level, be, via);
        // A paste result's clipboard parts were sanitized in pasteSpawner; the rest (and an undo's before-snapshot)
        // came from the block itself and is written back exactly.
        EntityDefinition def = SpawnerSnapshot.copy(snapshot.def());
        if (be instanceof MobSpawnerBlockEntity spawner) {
            spawner.setEntityDefinition(def);
            spawner.setSpawnerName(snapshot.name());
            spawner.setScalesMinions(snapshot.scaleMinions()); // also sends the block update
            SpawnerPacketHandlers.broadcastMobSpawnerSnapshot(actor, spawner);
        } else if (be instanceof DungeonBossSpawnerBlockEntity dbs) {
            dbs.setEntityDefinition(def);
            dbs.setScalesMinions(snapshot.scaleMinions());
            SpawnerPacketHandlers.broadcastDungeonBossSpawnerSnapshot(actor, dbs);
        }
        return new Written(1, 0);
    }

    /** Admin change log first (old values kept), then open overviews refresh; an overview's chunks stay held. */
    private static void touch(ServerPlayer actor, ServerLevel level, BlockEntity be, String via) {
        AdminLog.touch(actor.getGameProfile().getName(), actor.getUUID().toString(), be, via);
        InstanceOverview.changed(level, be.getBlockPos());
        InstanceOverview.touched(actor, level.dimension(), be.getBlockPos());
    }

    /** The block entity at {@code pos} if loaded, else null (shared by the service). */
    static @Nullable BlockEntity loaded(ServerLevel level, BlockPos pos) {
        return BuilderAccess.ifLoaded(level, pos);
    }
}
