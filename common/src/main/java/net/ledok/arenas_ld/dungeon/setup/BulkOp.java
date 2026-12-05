package net.ledok.arenas_ld.dungeon.setup;

import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One bulk edit across the rooms ticked in the Instance Overview (4.48.0). Every op is a pure function from a room's
 * {@link RoomSnapshot} to the snapshot after the edit ({@link #apply}), so the preview is a diff of the two and Apply
 * and Undo reuse the paste's write and undo code. Positions, links and runtime state are never changed.
 *
 * <p>Sent C2S with a type tag ({@link #STREAM_CODEC}); every value is clamped again on the server ({@link #sanitized}).
 */
public sealed interface BulkOp {
    /** Type tags on the wire, and lang keys {@code screen.arenas_ld.bulk.op.<id>}. */
    int OBJECTIVE = 0;
    int REPLACE_MOB = 1;
    int SCALE_COUNTS = 2;
    int WAVES = 3;
    int PASTE_MOB = 4;
    int REWARD = 5;
    List<String> IDS = List.of("objective", "replace_mob", "scale_counts", "waves", "paste_mob", "reward");

    /** Bits of {@link SetObjective#fields}: which objective values are set. */
    int F_TYPE = 1;
    int F_SURVIVE = 2;
    int F_INTERVAL = 4;
    int F_PROTECT_MOB = 8;
    int F_ENTRY = 16;
    int F_MOB_CAP = 32;
    int F_AUTO_START = 64;
    int F_ALL = 127;

    /** Scale factor bounds, in percent. */
    int MIN_PERCENT = 10;
    int MAX_PERCENT = 1000;

    /** This op's type tag. */
    int tag();

    /** Whether the op reads the builder's clipboard ({@link Inputs}). */
    default boolean usesClipboard() {
        return false;
    }

    /** The room after the op. {@code in}: the clipboard parts the op may read (checked before planning). */
    RoomSnapshot apply(RoomSnapshot room, Inputs in);

    /** This op with every value clamped to what an editor accepts. */
    BulkOp sanitized();

    /** What the clipboard ops read: a copied spawner's setup, a copied room's reward (either may be null). */
    record Inputs(@Nullable SpawnerSnapshot spawner, @Nullable RoomRewardConfig reward) {
        public static final Inputs NONE = new Inputs(null, null);
    }

    /**
     * Which spawners an op touches: {@code mobId} blank = any mob, else the same entity id ("zombie" matches
     * "minecraft:zombie"); {@code wave} 0 = any wave.
     */
    record SpawnerFilter(String mobId, int wave) {
        public static final SpawnerFilter ANY = new SpawnerFilter("", 0);

        public boolean matches(SpawnerSnapshot spawner) {
            return (mobId.isBlank() || sameMob(mobId, spawner.def().mobId()))
                && (wave <= 0 || spawner.def().wave() == wave);
        }

        /**
         * {@link #matches}, but a boss spawner only when the filter names its mob: "any mob" must not turn mini-bosses
         * linked as room spawners into the pasted mob (Paste mob, Shift/Set waves).
         */
        public boolean matchesSkippingBosses(SpawnerSnapshot spawner) {
            return matches(spawner) && (!spawner.boss() || !mobId.isBlank());
        }

        SpawnerFilter sanitized() {
            return new SpawnerFilter(cut(mobId), Math.clamp(wave, 0, EntityDefinition.MAX_WAVE));
        }

        void write(RegistryFriendlyByteBuf buf) {
            buf.writeUtf(mobId, 256);
            buf.writeVarInt(wave);
        }

        static SpawnerFilter read(RegistryFriendlyByteBuf buf) {
            return new SpawnerFilter(buf.readUtf(256), buf.readVarInt());
        }
    }

    /** Sets the objective values whose bit is in {@code fields} (from {@code values}); the rest stay each room's own. */
    record SetObjective(int fields, RoomObjectiveConfig values) implements BulkOp {
        @Override
        public int tag() {
            return OBJECTIVE;
        }

        @Override
        public RoomSnapshot apply(RoomSnapshot room, Inputs in) {
            RoomObjectiveConfig o = room.objective();
            RoomObjectiveConfig v = values;
            RoomObjectiveConfig result = new RoomObjectiveConfig(
                has(F_TYPE) ? v.type() : o.type(),
                has(F_SURVIVE) ? v.surviveSeconds() : o.surviveSeconds(),
                has(F_INTERVAL) ? v.surviveWaveIntervalSeconds() : o.surviveWaveIntervalSeconds(),
                has(F_PROTECT_MOB) ? v.protectMobId() : o.protectMobId(),
                o.protectStationary(), o.protectOffset(), o.protectAttributes(),
                has(F_ENTRY) ? v.entryPercent() : o.entryPercent(),
                o.zoneCornerA(), o.zoneCornerB(),
                has(F_MOB_CAP) ? v.maxAliveMobs() : o.maxAliveMobs(),
                has(F_AUTO_START) ? v.autoStart() : o.autoStart());
            return withRoom(room, result, room.reward());
        }

        private boolean has(int bit) {
            return (fields & bit) != 0;
        }

        @Override
        public BulkOp sanitized() {
            // Only the values are clamped: the rooms' own unset fields stay exactly as they are.
            return new SetObjective(fields & F_ALL, values.sanitized(values));
        }
    }

    /** Spawners of mob {@code from} (in wave {@code wave}, 0 = any) get mob {@code to}; attributes and the rest stay. */
    record ReplaceMob(String from, String to, int wave) implements BulkOp {
        @Override
        public int tag() {
            return REPLACE_MOB;
        }

        @Override
        public RoomSnapshot apply(RoomSnapshot room, Inputs in) {
            SpawnerFilter filter = new SpawnerFilter(from, wave);
            if (from.isBlank()) {
                return room; // "replace any mob" is what Paste mob is for
            }
            return mapSpawners(room, s -> !filter.matches(s) ? s : withDef(s, new EntityDefinition(to,
                new ArrayList<>(s.def().attributes()), s.def().equipment().copy(), s.def().spawnCount(),
                s.def().spawnOffsets(), s.def().wave(), s.def().nbt(), s.def().splitStrength())));
        }

        @Override
        public BulkOp sanitized() {
            return new ReplaceMob(cut(from), cut(to), Math.clamp(wave, 0, EntityDefinition.MAX_WAVE));
        }
    }

    /**
     * Mob counts × {@code percent}/100, rounded, at least 1 and at most {@link EntityDefinition#MAX_SPAWN_COUNT}. A count
     * of 0 ("unset": the spawner spawns one) stays 0; boss spawners have no count. {@code capAtPositions}: never above
     * the spawner's number of spawn positions (or its current count, when that is already higher).
     */
    record ScaleCounts(int percent, SpawnerFilter filter, boolean capAtPositions) implements BulkOp {
        @Override
        public int tag() {
            return SCALE_COUNTS;
        }

        @Override
        public RoomSnapshot apply(RoomSnapshot room, Inputs in) {
            return mapSpawners(room, s -> {
                if (s.boss() || !filter.matches(s) || s.def().spawnCount() <= 0) {
                    return s;
                }
                int count = scaled(s.def().spawnCount(), percent);
                if (capAtPositions && !s.def().spawnOffsets().isEmpty()) {
                    count = Math.min(count, Math.max(s.def().spawnOffsets().size(), s.def().spawnCount()));
                }
                return count == s.def().spawnCount() ? s : withDef(s, new EntityDefinition(s.def().mobId(),
                    new ArrayList<>(s.def().attributes()), s.def().equipment().copy(), count, s.def().spawnOffsets(),
                    s.def().wave(), s.def().nbt(), s.def().splitStrength()));
            });
        }

        @Override
        public BulkOp sanitized() {
            return new ScaleCounts(Math.clamp(percent, MIN_PERCENT, MAX_PERCENT), filter.sanitized(), capAtPositions);
        }
    }

    /** {@code set}: the matching spawners go to wave {@code value}; else their wave moves by {@code value}. Clamped 1–100. */
    record Waves(boolean set, int value, SpawnerFilter filter) implements BulkOp {
        @Override
        public int tag() {
            return WAVES;
        }

        @Override
        public RoomSnapshot apply(RoomSnapshot room, Inputs in) {
            return mapSpawners(room, s -> {
                if (!filter.matchesSkippingBosses(s)) {
                    return s;
                }
                int wave = Math.clamp(set ? value : (long) s.def().wave() + value, 1, EntityDefinition.MAX_WAVE);
                return wave == s.def().wave() ? s : withDef(s, s.def().withWave(wave));
            });
        }

        @Override
        public BulkOp sanitized() {
            int max = EntityDefinition.MAX_WAVE;
            return new Waves(set, set ? Math.clamp(value, 1, max) : Math.clamp(value, -max, max), filter.sanitized());
        }
    }

    /**
     * The copied spawner's mob setup (mob id, attributes, equipment, summon data, split strength, minion scaling) onto
     * every matching spawner; their counts, waves, names and spawn positions stay.
     */
    record PasteMob(SpawnerFilter filter) implements BulkOp {
        @Override
        public int tag() {
            return PASTE_MOB;
        }

        @Override
        public boolean usesClipboard() {
            return true;
        }

        @Override
        public RoomSnapshot apply(RoomSnapshot room, Inputs in) {
            if (in.spawner() == null) {
                return room;
            }
            int mask = PasteOption.MOBS.bit();
            return mapSpawners(room, s -> filter.matchesSkippingBosses(s) ? SetupPaste.pasteSpawner(in.spawner(), s, mask, false) : s);
        }

        @Override
        public BulkOp sanitized() {
            return new PasteMob(filter.sanitized());
        }
    }

    /** The copied room's reward onto every ticked room. */
    record SetReward() implements BulkOp {
        @Override
        public int tag() {
            return REWARD;
        }

        @Override
        public boolean usesClipboard() {
            return true;
        }

        @Override
        public RoomSnapshot apply(RoomSnapshot room, Inputs in) {
            return in.reward() == null ? room : withRoom(room, room.objective(), RoomRewardConfig.sanitized(in.reward()));
        }

        @Override
        public BulkOp sanitized() {
            return this;
        }
    }

    // ---- helpers ----

    /** Round half up, at least 1 for a positive count, at most {@link EntityDefinition#MAX_SPAWN_COUNT}. */
    static int scaled(int count, int percent) {
        long value = Math.round(count * (double) percent / 100.0);
        return (int) Math.clamp(value, 1, EntityDefinition.MAX_SPAWN_COUNT);
    }

    /** Whether two entity ids name the same mob ("zombie" and "minecraft:zombie" do). */
    static boolean sameMob(String a, String b) {
        ResourceLocation x = ResourceLocation.tryParse(a.trim().toLowerCase(Locale.ROOT));
        ResourceLocation y = ResourceLocation.tryParse(b.trim().toLowerCase(Locale.ROOT));
        return x != null ? x.equals(y) : a.trim().equalsIgnoreCase(b.trim());
    }

    private static String cut(@Nullable String text) {
        String t = text == null ? "" : text.trim();
        return t.length() > 256 ? t.substring(0, 256) : t;
    }

    private static RoomSnapshot withRoom(RoomSnapshot room, RoomObjectiveConfig objective, RoomRewardConfig reward) {
        return new RoomSnapshot(room.pos(), room.name(), objective, reward, room.respawnOffsets(), room.spawners(),
            room.unloaded());
    }

    private static SpawnerSnapshot withDef(SpawnerSnapshot s, EntityDefinition def) {
        return new SpawnerSnapshot(s.pos(), s.boss(), s.name(), def, s.scaleMinions());
    }

    private static RoomSnapshot mapSpawners(RoomSnapshot room, java.util.function.UnaryOperator<SpawnerSnapshot> map) {
        List<SpawnerSnapshot> out = new ArrayList<>(room.spawners().size());
        for (SpawnerSnapshot spawner : room.spawners()) {
            out.add(map.apply(spawner));
        }
        return new RoomSnapshot(room.pos(), room.name(), room.objective(), room.reward(), room.respawnOffsets(),
            List.copyOf(out), room.unloaded());
    }

    StreamCodec<RegistryFriendlyByteBuf, BulkOp> STREAM_CODEC = StreamCodec.of(
        (buf, op) -> {
            buf.writeVarInt(op.tag());
            switch (op) {
                case SetObjective o -> {
                    buf.writeVarInt(o.fields());
                    RoomObjectiveConfig.STREAM_CODEC.encode(buf, o.values());
                }
                case ReplaceMob r -> {
                    buf.writeUtf(r.from(), 256);
                    buf.writeUtf(r.to(), 256);
                    buf.writeVarInt(r.wave());
                }
                case ScaleCounts s -> {
                    buf.writeVarInt(s.percent());
                    s.filter().write(buf);
                    buf.writeBoolean(s.capAtPositions());
                }
                case Waves w -> {
                    buf.writeBoolean(w.set());
                    buf.writeVarInt(w.value());
                    w.filter().write(buf);
                }
                case PasteMob p -> p.filter().write(buf);
                case SetReward r -> {
                }
            }
        },
        buf -> {
            int tag = buf.readVarInt();
            return switch (tag) {
                case OBJECTIVE -> new SetObjective(buf.readVarInt(), RoomObjectiveConfig.STREAM_CODEC.decode(buf));
                case REPLACE_MOB -> new ReplaceMob(buf.readUtf(256), buf.readUtf(256), buf.readVarInt());
                case SCALE_COUNTS -> new ScaleCounts(buf.readVarInt(), SpawnerFilter.read(buf), buf.readBoolean());
                case WAVES -> new Waves(buf.readBoolean(), buf.readVarInt(), SpawnerFilter.read(buf));
                case PASTE_MOB -> new PasteMob(SpawnerFilter.read(buf));
                case REWARD -> new SetReward();
                default -> throw new IllegalArgumentException("Unknown bulk op " + tag);
            };
        });
}
