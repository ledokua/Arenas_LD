package net.ledok.arenas_ld.dungeon.setup;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Bulk edits across rooms (4.48.0): one {@link BulkOp} on the rooms a builder ticked in the Instance Overview.
 * <ol>
 *   <li><b>Preview</b>: every ticked room of that boss spawner whose chunk is loaded (nothing is loaded here; the open
 *       overview holds the instance's chunks) is captured, the op is applied to the snapshot, and the differences go
 *       back as a before → after table with absolute values. The plan is kept under a random token for
 *       {@link BuilderSetup#PLAN_TICKS} ticks.</li>
 *   <li><b>Apply</b> carries only the token. If any target (or the clipboard the op reads) changed since, nothing is
 *       written and a fresh preview is sent. Writes go through {@link SetupPaste#writeRoom} (admin change log, open
 *       overviews and editors refresh) and the whole edit is one entry on the paste undo stack.</li>
 * </ol>
 * Permission level 2 on every packet. Live edits are allowed (LeDok 2026-11-28): a room with a run on it takes the new
 * setup from its next wave. "Apply to copies" is not offered (LeDok 2026-11-28: copies are re-pasted from the template).
 */
public final class BulkEdit {
    static final String VIA = "setup_bulk";

    /** A previewed bulk edit, applied only by its token. */
    private record Plan(long token, ResourceKey<Level> dimension, BlockPos dbsPos, List<BlockPos> rooms, BulkOp op,
                        @Nullable Object clip, List<RoomSnapshot> before, List<RoomSnapshot> after, Component label,
                        long tick) {
    }

    private static final Map<UUID, Plan> PLANS = new HashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    private BulkEdit() {
    }

    static void forget(UUID player) {
        PLANS.remove(player);
    }

    static void clear() {
        PLANS.clear();
    }

    // ---- preview ----

    /** Plans {@code op} on {@code rooms} of the boss spawner at {@code dbsPos} (the builder's dimension). */
    public static void preview(ServerPlayer player, BlockPos dbsPos, List<BlockPos> rooms, BulkOp op) {
        preview(player, dbsPos, rooms, op, null);
    }

    private static void preview(ServerPlayer player, BlockPos dbsPos, List<BlockPos> rooms, BulkOp rawOp,
                                @Nullable Component note) {
        if (!BuilderSetup.allowed(player)) {
            return;
        }
        BulkOp op = rawOp.sanitized();
        ServerLevel level = player.serverLevel();
        if (!(BuilderAccess.ifLoaded(level, dbsPos) instanceof DungeonBossSpawnerBlockEntity dbs)) {
            BuilderSetup.tell(player, Component.translatable("message.arenas_ld.overview.dbs_not_loaded", dbsPos.toShortString()));
            return;
        }
        Component refusal = refusal(player, op);
        if (refusal != null) {
            BuilderSetup.tell(player, refusal);
            return;
        }
        BuilderSetup.Clip clip = op.usesClipboard() ? BuilderSetup.clip(player.getUUID()) : null;
        BulkOp.Inputs inputs = clip == null ? BulkOp.Inputs.NONE
            : new BulkOp.Inputs(clip.spawner(), clip.room() == null ? null : clip.room().reward());

        // Only rooms of this instance, each once, in the instance's order.
        List<BlockPos> instanceRooms = dbs.getRooms();
        LinkedHashSet<BlockPos> wanted = new LinkedHashSet<>();
        for (BlockPos pos : instanceRooms) {
            if (rooms.contains(pos)) {
                wanted.add(pos.immutable());
            }
        }
        int foreign = (int) rooms.stream().distinct().filter(pos -> !instanceRooms.contains(pos)).count();
        if (wanted.isEmpty()) {
            BuilderSetup.tell(player, Component.translatable("message.arenas_ld.bulk.no_rooms"));
            return;
        }

        List<RoomSnapshot> before = new ArrayList<>();
        List<RoomSnapshot> after = new ArrayList<>();
        List<SetupPayloads.BulkRow> rows = new ArrayList<>();
        int[] totals = new int[3]; // rows, rooms changed, spawners changed
        int notLoaded = 0;
        int spawnersUnloaded = 0;
        int live = 0;
        int noZone = 0;
        int noProtectPos = 0;
        for (BlockPos pos : wanted) {
            if (!(BuilderAccess.ifLoaded(level, pos) instanceof RoomControllerBlockEntity room)) {
                notLoaded++;
                continue;
            }
            RoomSnapshot was = RoomSnapshot.capture(level, room);
            RoomSnapshot now = op.apply(was, inputs);
            spawnersUnloaded += was.unloaded().size();
            int index = instanceRooms.indexOf(pos) + 1;
            if (diff(index, was, now, rows, totals)) {
                before.add(was);
                after.add(now);
                if (room.isActivated() && !room.isCleared()) {
                    live++;
                }
                // A new type that needs positions placed in-world, which the room lacks: say so before Apply.
                if (now.objective().type() != was.objective().type()) {
                    if (now.objective().type() == RoomObjectiveConfig.Type.REACH_ZONE && !now.objective().hasZone()) {
                        noZone++;
                    } else if (now.objective().type() == RoomObjectiveConfig.Type.PROTECT
                        && now.objective().protectOffset().isEmpty()) {
                        noProtectPos++;
                    }
                }
            }
        }

        List<Component> notes = new ArrayList<>();
        if (note != null) {
            notes.add(note);
        }
        if (notLoaded > 0) {
            notes.add(Component.translatable("message.arenas_ld.bulk.rooms_not_loaded", notLoaded));
        }
        if (spawnersUnloaded > 0) {
            notes.add(Component.translatable("message.arenas_ld.bulk.spawners_not_loaded", spawnersUnloaded));
        }
        if (foreign > 0) {
            notes.add(Component.translatable("message.arenas_ld.bulk.foreign", foreign));
        }
        if (live > 0) {
            notes.add(Component.translatable("message.arenas_ld.bulk.live", live));
        }
        if (noZone > 0) {
            notes.add(Component.translatable("message.arenas_ld.bulk.no_zone", noZone).withStyle(ChatFormatting.YELLOW));
        }
        if (noProtectPos > 0) {
            notes.add(Component.translatable("message.arenas_ld.bulk.no_protect_pos", noProtectPos)
                .withStyle(ChatFormatting.YELLOW));
        }
        if (op instanceof BulkOp.ScaleCounts) {
            notes.add(Component.translatable("message.arenas_ld.bulk.counts_note"));
        }
        if ((op instanceof BulkOp.PasteMob paste && paste.filter().mobId().isBlank())
            || (op instanceof BulkOp.Waves waves && waves.filter().mobId().isBlank())) {
            notes.add(Component.translatable("message.arenas_ld.bulk.boss_skipped"));
        }
        if (totals[0] == 0) {
            notes.add(Component.translatable("screen.arenas_ld.setup.nothing"));
        }

        Component label = Component.translatable("message.arenas_ld.bulk.label", describe(op), wanted.size());
        long token = RANDOM.nextLong();
        PLANS.put(player.getUUID(), new Plan(token, level.dimension(), dbsPos.immutable(), List.copyOf(wanted), op, clip,
            List.copyOf(before), List.copyOf(after), label, player.server.getTickCount()));
        List<SetupPayloads.BulkRow> shown = rows.size() > SetupPayloads.MAX_BULK_ROWS
            ? List.copyOf(rows.subList(0, SetupPayloads.MAX_BULK_ROWS)) : List.copyOf(rows);
        ArenasNetwork.sendToPlayer(player, new SetupPayloads.BulkPlan(token, label, shown, totals[0], totals[1],
            totals[2], List.copyOf(notes)));
    }

    /** Why {@code op} can't be planned now (a bad mob id, the wrong clipboard), or null. */
    private static @Nullable Component refusal(ServerPlayer player, BulkOp op) {
        switch (op) {
            case BulkOp.ReplaceMob replace -> {
                if (replace.from().isBlank()) {
                    return Component.translatable("message.arenas_ld.bulk.need_from");
                }
                if (!knownMob(replace.to())) {
                    return Component.translatable("message.arenas_ld.bulk.unknown_mob", replace.to());
                }
            }
            case BulkOp.SetObjective objective -> {
                if (objective.fields() == 0) {
                    return Component.translatable("message.arenas_ld.bulk.no_fields");
                }
                if ((objective.fields() & BulkOp.F_PROTECT_MOB) != 0 && !knownMob(objective.values().protectMobId())) {
                    return Component.translatable("message.arenas_ld.bulk.unknown_mob", objective.values().protectMobId());
                }
            }
            case BulkOp.PasteMob paste -> {
                BuilderSetup.Clip clip = BuilderSetup.clip(player.getUUID());
                if (clip == null || clip.spawner() == null) {
                    return Component.translatable("message.arenas_ld.bulk.need_spawner_clip");
                }
            }
            case BulkOp.SetReward reward -> {
                BuilderSetup.Clip clip = BuilderSetup.clip(player.getUUID());
                if (clip == null || clip.room() == null) {
                    return Component.translatable("message.arenas_ld.bulk.need_room_clip");
                }
            }
            default -> {
            }
        }
        return null;
    }

    private static boolean knownMob(String id) {
        ResourceLocation location = ResourceLocation.tryParse(id);
        return location != null && BuiltInRegistries.ENTITY_TYPE.containsKey(location);
    }

    // ---- apply ----

    /** Writes the bulk edit previewed under {@code token}, if nothing changed since; else sends a fresh preview. */
    public static void apply(ServerPlayer player, long token) {
        if (!BuilderSetup.allowed(player)) {
            return;
        }
        UUID uuid = player.getUUID();
        Plan plan = PLANS.get(uuid);
        if (plan == null || plan.token() != token || player.server.getTickCount() - plan.tick() > BuilderSetup.PLAN_TICKS) {
            PLANS.remove(uuid);
            BuilderSetup.tell(player, Component.translatable("message.arenas_ld.bulk.plan_expired"));
            return;
        }
        ServerLevel level = player.serverLevel();
        if (!level.dimension().equals(plan.dimension())) {
            PLANS.remove(uuid);
            BuilderSetup.tell(player, Component.translatable("message.arenas_ld.bulk.plan_expired"));
            return;
        }
        if (plan.op().usesClipboard() && BuilderSetup.clip(uuid) != plan.clip()) {
            PLANS.remove(uuid);
            BuilderSetup.tell(player, Component.translatable("message.arenas_ld.setup.clipboard_changed"));
            return;
        }
        // Every target must still be exactly as previewed (and loaded), or the builder sees the new preview instead.
        for (RoomSnapshot was : plan.before()) {
            RoomSnapshot now = BuilderAccess.ifLoaded(level, was.pos()) instanceof RoomControllerBlockEntity room
                ? RoomSnapshot.capture(level, room) : null;
            if (!was.equals(now)) {
                PLANS.remove(uuid);
                preview(player, plan.dbsPos(), plan.rooms(), plan.op(), Component.translatable(
                    "message.arenas_ld.bulk.changed_since").withStyle(ChatFormatting.YELLOW));
                return;
            }
        }
        PLANS.remove(uuid);
        SetupPaste.Written written = new SetupPaste.Written(0, 0);
        for (RoomSnapshot target : plan.after()) {
            written = written.plus(SetupPaste.writeRoom(player, level, target, VIA));
        }
        int dropped = written.changed() > 0
            ? BuilderSetup.pushBulkUndo(uuid, plan.dimension(), plan.before(), plan.after(), plan.label()) : 0;
        ArenasLdMod.LOGGER.info("{} applied a bulk edit ({}) in the instance at {}: {} blocks changed",
            player.getGameProfile().getName(), plan.label().getString(), plan.dbsPos().toShortString(), written.changed());
        MutableComponent message = Component.translatable("message.arenas_ld.bulk.applied", plan.label(), written.changed());
        if (written.skipped() > 0) {
            message.append(" ").append(Component.translatable("message.arenas_ld.setup.skipped", written.skipped()));
        }
        if (written.changed() > 0) {
            message.append(" ").append(BuilderSetup.undoLink());
        }
        if (dropped > 0) {
            message.append(" ").append(Component.translatable("message.arenas_ld.setup.undo.dropped", dropped)
                .withStyle(ChatFormatting.YELLOW));
        }
        player.sendSystemMessage(message.withStyle(ChatFormatting.GREEN));
        BuilderSetup.sendState(player, message, false);
    }

    // ---- the preview table ----

    /**
     * Adds a row per changed value of room {@code index} ({@code was} → {@code now}) to {@code rows}; counts rows,
     * changed rooms and changed spawners in {@code totals}. Returns whether anything changed.
     */
    static boolean diff(int index, RoomSnapshot was, RoomSnapshot now, List<SetupPayloads.BulkRow> rows, int[] totals) {
        Component room = Component.literal(index + ". " + was.label());
        int before = totals[0];
        Component self = Component.translatable("screen.arenas_ld.bulk.block.room");
        boolean roomChanged = false;
        roomChanged |= row(rows, totals, room, self, "name", text(was.name()), text(now.name()));
        RoomObjectiveConfig a = was.objective();
        RoomObjectiveConfig b = now.objective();
        roomChanged |= row(rows, totals, room, self, "type", type(a.type()), type(b.type()));
        roomChanged |= row(rows, totals, room, self, "survive", num(a.surviveSeconds()), num(b.surviveSeconds()));
        roomChanged |= row(rows, totals, room, self, "interval", num(a.surviveWaveIntervalSeconds()),
            num(b.surviveWaveIntervalSeconds()));
        roomChanged |= row(rows, totals, room, self, "protect_mob", text(a.protectMobId()), text(b.protectMobId()));
        roomChanged |= row(rows, totals, room, self, "entry", num(a.entryPercent()), num(b.entryPercent()));
        roomChanged |= row(rows, totals, room, self, "mob_cap", num(a.maxAliveMobs()), num(b.maxAliveMobs()));
        roomChanged |= row(rows, totals, room, self, "auto_start", onOff(a.autoStart()), onOff(b.autoStart()));
        if (!Objects.equals(was.reward(), now.reward())) {
            roomChanged |= row(rows, totals, room, self, "reward", reward(was.reward()), reward(now.reward()), true);
        }
        if (roomChanged) {
            totals[1]++;
        }
        for (int i = 0; i < was.spawners().size() && i < now.spawners().size(); i++) {
            SpawnerSnapshot x = was.spawners().get(i);
            SpawnerSnapshot y = now.spawners().get(i);
            if (x.equals(y)) {
                continue;
            }
            MutableComponent block = Component.literal(x.label() + " (" + x.pos().toShortString() + ")");
            if (x.boss()) {
                block.append(Component.translatable("screen.arenas_ld.bulk.boss_suffix"));
            }
            boolean changed = false;
            changed |= row(rows, totals, room, block, "mob", text(x.def().mobId()), text(y.def().mobId()));
            changed |= row(rows, totals, room, block, "count", num(x.def().spawnCount()), num(y.def().spawnCount()));
            changed |= row(rows, totals, room, block, "wave", num(x.def().wave()), num(y.def().wave()));
            if (!x.def().attributes().equals(y.def().attributes())) {
                changed |= row(rows, totals, room, block, "attributes", num(x.def().attributes().size()),
                    num(y.def().attributes().size()), true);
            }
            if (!x.def().equipment().equals(y.def().equipment())) {
                changed |= row(rows, totals, room, block, "equipment", equipment(x.def().equipment()),
                    equipment(y.def().equipment()), true);
            }
            if (!Objects.equals(x.def().nbt(), y.def().nbt()) || x.def().splitStrength() != y.def().splitStrength()) {
                changed |= row(rows, totals, room, block, "summon", summon(x.def()), summon(y.def()), true);
            }
            changed |= row(rows, totals, room, block, "scale_minions", yesNo(x.scaleMinions()), yesNo(y.scaleMinions()));
            changed |= row(rows, totals, room, block, "name", text(x.name()), text(y.name()));
            if (changed) {
                totals[2]++;
            }
        }
        return totals[0] > before;
    }

    private static boolean row(List<SetupPayloads.BulkRow> rows, int[] totals, Component room, Component block,
                               String field, Component before, Component after) {
        return row(rows, totals, room, block, field, before, after, false);
    }

    /** One row when the shown values differ, or {@code force} (the values are summaries of a deeper change). */
    private static boolean row(List<SetupPayloads.BulkRow> rows, int[] totals, Component room, Component block,
                               String field, Component before, Component after, boolean force) {
        if (!force && before.getString().equals(after.getString())) {
            return false;
        }
        totals[0]++;
        if (rows.size() < SetupPayloads.MAX_BULK_ROWS) {
            rows.add(new SetupPayloads.BulkRow(room, block, Component.translatable("screen.arenas_ld.bulk.field." + field),
                before, after));
        }
        return true;
    }

    private static Component text(String value) {
        return value == null || value.isBlank() ? Component.literal("—") : Component.literal(value);
    }

    private static Component onOff(boolean value) {
        return Component.translatable(value ? "options.on" : "options.off");
    }

    private static Component num(long value) {
        return Component.literal(Long.toString(value));
    }

    private static Component yesNo(boolean value) {
        return Component.translatable(value ? "screen.arenas_ld.bulk.value.on" : "screen.arenas_ld.bulk.value.off");
    }

    private static Component type(RoomObjectiveConfig.Type type) {
        return Component.translatable("screen.arenas_ld.overview.objective." + type.getSerializedName());
    }

    private static Component equipment(EquipmentData equipment) {
        return Component.translatable(equipment.equals(new EquipmentData()) ? "screen.arenas_ld.bulk.value.none"
            : "screen.arenas_ld.bulk.value.set");
    }

    private static Component summon(EntityDefinition def) {
        String nbt = def.nbt() == null ? "" : def.nbt();
        return Component.translatable("screen.arenas_ld.bulk.value.summon", nbt.length(), def.splitStrength());
    }

    private static Component reward(RoomRewardConfig reward) {
        if (reward.isEmpty()) {
            return Component.translatable("screen.arenas_ld.bulk.value.none");
        }
        return Component.translatable("screen.arenas_ld.bulk.value.reward", reward.currency(), reward.skillXp(),
            reward.lootTableId().isBlank() ? "—" : reward.lootTableId(), reward.effects().size(), reward.commands().size());
    }

    /** "Mob cap 40, Entry 50%" — a short name of the op for the undo button and chat. */
    static Component describe(BulkOp op) {
        return switch (op) {
            case BulkOp.SetObjective o -> {
                MutableComponent out = Component.translatable("screen.arenas_ld.bulk.op.objective").append(":");
                RoomObjectiveConfig v = o.values();
                if ((o.fields() & BulkOp.F_TYPE) != 0) {
                    out.append(" ").append(type(v.type()));
                }
                if ((o.fields() & BulkOp.F_SURVIVE) != 0) {
                    out.append(" ").append(Component.translatable("screen.arenas_ld.bulk.field.survive")).append(" " + v.surviveSeconds());
                }
                if ((o.fields() & BulkOp.F_INTERVAL) != 0) {
                    out.append(" ").append(Component.translatable("screen.arenas_ld.bulk.field.interval")).append(" " + v.surviveWaveIntervalSeconds());
                }
                if ((o.fields() & BulkOp.F_PROTECT_MOB) != 0) {
                    out.append(" ").append(Component.translatable("screen.arenas_ld.bulk.field.protect_mob")).append(" " + v.protectMobId());
                }
                if ((o.fields() & BulkOp.F_ENTRY) != 0) {
                    out.append(" ").append(Component.translatable("screen.arenas_ld.bulk.field.entry")).append(" " + v.entryPercent());
                }
                if ((o.fields() & BulkOp.F_MOB_CAP) != 0) {
                    out.append(" ").append(Component.translatable("screen.arenas_ld.bulk.field.mob_cap")).append(" " + v.maxAliveMobs());
                }
                if ((o.fields() & BulkOp.F_AUTO_START) != 0) {
                    out.append(" ").append(Component.translatable("screen.arenas_ld.bulk.field.auto_start"))
                        .append(" ").append(Component.translatable(v.autoStart() ? "options.on" : "options.off"));
                }
                yield out;
            }
            case BulkOp.ReplaceMob r -> Component.translatable("screen.arenas_ld.bulk.desc.replace_mob", r.from(), r.to());
            case BulkOp.ScaleCounts s -> Component.translatable("screen.arenas_ld.bulk.desc.scale_counts", s.percent());
            case BulkOp.Waves w -> Component.translatable(w.set() ? "screen.arenas_ld.bulk.desc.waves_set"
                : "screen.arenas_ld.bulk.desc.waves_shift", (w.set() || w.value() < 0 ? "" : "+") + w.value());
            case BulkOp.PasteMob p -> Component.translatable("screen.arenas_ld.bulk.op.paste_mob");
            case BulkOp.SetReward r -> Component.translatable("screen.arenas_ld.bulk.op.reward");
        };
    }
}
