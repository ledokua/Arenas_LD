package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.mixin.ChunkMapSaveInvoker;
import net.ledok.arenas_ld.mixin.PlayerListSaveInvoker;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * When a controller with runs marks its chunk unsaved (audit L22, L17). Until 4.61.0 every controller with a run did it
 * every tick, so its chunk (with the runs' stats and event JSON) was serialized at every eager chunk save, about every
 * 10 s. Now, at the end of the controller's tick:
 * <ul>
 *   <li>a run ended (its outcome is set) or went away: the controller's chunk and the online players of the ended runs
 *       are written to disk at once ({@link #saveNow}), so a crash right after a payout can't bring the run back
 *       before its end and pay it again (L17);</li>
 *   <li>what a restart must not lose changed (a phase, an outcome, a participant's status or deaths, a downed or
 *       disconnected player, the room / wave / boss progress; see {@link Signature}): marked unsaved now;</li>
 *   <li>else (only timers counting): marked unsaved every {@link #INTERVAL_TICKS};</li>
 *   <li>at server stop every controller with runs is marked once more, so the shutdown save has the last tick.</li>
 * </ul>
 * A crash (no clean stop) can so lose up to {@link #INTERVAL_TICKS} of timer progress, nothing else.
 *
 * <p>One instance per controller block entity; server thread only.
 */
public final class RunSaveCadence {
    /** Ticks between saves of runs whose timers are all that changed (60 s). */
    public static final int INTERVAL_TICKS = 1200;

    /** Controllers that had runs at their last tick, for the stop (weak: a removed block entity just drops out). */
    private static final Set<RunSaveCadence> WITH_RUNS = Collections.newSetFromMap(new WeakHashMap<>());

    private long signature;
    private long markedAt = Long.MIN_VALUE;
    private int runs = -1;
    private int ended = -1;
    private @Nullable ServerLevel level;
    private @Nullable BlockPos pos;

    /** What a controller's runs look like this tick; build one per tick with {@link #run}. */
    public static final class Signature {
        private long hash = 17;
        private int runs;
        private int ended;
        private @Nullable List<Map<UUID, RunParticipant>> endedParticipants;

        /**
         * Adds one run.
         *
         * @param phase        the run's phase
         * @param outcome      the run's outcome
         * @param over         the outcome is set (won or lost): the payout has happened
         * @param participants its participants (status and deaths count, not the last-seen tick)
         * @param downed       its downed players (the keys count)
         * @param disconnected its disconnected players (the keys count)
         * @param progress     anything else a restart must keep (room, wave, boss); compared by {@code hashCode}
         */
        public Signature run(Enum<?> phase, Enum<?> outcome, boolean over, Map<UUID, RunParticipant> participants,
                             Map<UUID, ?> downed, Map<UUID, ?> disconnected, Object... progress) {
            long h = 31 * phase.ordinal() + outcome.ordinal();
            for (RunParticipant participant : participants.values()) {
                // Summed, so the map's order doesn't matter.
                h += mix(participant.playerUuid()) * (31L * participant.status().ordinal() + participant.deaths() + 1);
            }
            h = 31 * h + keys(downed);
            h = 31 * h + keys(disconnected);
            h = 31 * h + java.util.Arrays.hashCode(progress);
            hash = 31 * hash + h;
            runs++;
            if (over) {
                ended++;
                if (endedParticipants == null) {
                    endedParticipants = new ArrayList<>(1);
                }
                endedParticipants.add(participants);
            }
            return this;
        }

        long hash() {
            return hash;
        }

        private static long mix(UUID uuid) {
            long h = uuid.getMostSignificantBits() * 0x9E3779B97F4A7C15L + uuid.getLeastSignificantBits();
            return h ^ (h >>> 31);
        }

        /** The key set, order-free, its size included (a key could mix to 0). */
        private static long keys(Map<UUID, ?> map) {
            long h = map.size();
            for (UUID uuid : map.keySet()) {
                h += mix(uuid) * 1_000_003L;
            }
            return h;
        }

        /** The players of the runs that are over, still taking part. */
        List<UUID> endedPlayers() {
            if (endedParticipants == null) {
                return List.of();
            }
            List<UUID> out = new ArrayList<>();
            for (Map<UUID, RunParticipant> participants : endedParticipants) {
                for (RunParticipant participant : participants.values()) {
                    if (participant.status() != RunParticipant.ParticipantStatus.REMOVED) {
                        out.add(participant.playerUuid());
                    }
                }
            }
            return out;
        }
    }

    /** What {@link #afterTick} decided, for tests. */
    public enum Action { NONE, MARK, SAVE_NOW }

    /**
     * Call at the end of the controller's tick whenever it has runs, and on the tick its last run went away.
     *
     * @return what was done
     */
    public Action afterTick(ServerLevel level, BlockPos pos, Signature now) {
        Action action = decide(level.getGameTime(), now);
        this.level = level;
        this.pos = pos.immutable();
        switch (action) {
            case SAVE_NOW -> saveNow(level, pos, now.endedPlayers());
            case MARK -> level.blockEntityChanged(pos);
            default -> {
            }
        }
        if (now.runs > 0) {
            WITH_RUNS.add(this);
        } else {
            WITH_RUNS.remove(this);
        }
        return action;
    }

    /** The decision alone (no world): updates the remembered state. */
    Action decide(long gameTime, Signature now) {
        boolean runEnded = ended >= 0 && (now.ended > ended || now.runs < runs);
        Action action;
        if (runEnded) {
            action = Action.SAVE_NOW;
        } else if (now.runs == 0 && runs <= 0) {
            action = Action.NONE;
        } else if (runs < 0 || now.hash() != signature || gameTime - markedAt >= INTERVAL_TICKS || gameTime < markedAt) {
            action = Action.MARK;
        } else {
            action = Action.NONE;
        }
        if (action != Action.NONE) {
            markedAt = gameTime;
        }
        signature = now.hash();
        runs = now.runs;
        ended = now.ended;
        return action;
    }

    /**
     * Writes the online {@code players}' files and the controller's chunk now. Skipped while saving is off
     * ({@code /save-off}); a failure is logged and the normal saves still follow.
     */
    public static void saveNow(ServerLevel level, BlockPos pos, List<UUID> players) {
        if (level.noSave()) {
            return;
        }
        MinecraftServer server = level.getServer();
        try {
            // The players first: the loot just paid sits in their inventories, and must be on disk with the run's end.
            for (UUID uuid : players) {
                ServerPlayer player = server.getPlayerList().getPlayer(uuid);
                if (player != null) {
                    ((PlayerListSaveInvoker) server.getPlayerList()).arenasLd$savePlayer(player);
                }
            }
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk != null) {
                level.blockEntityChanged(pos);
                ((ChunkMapSaveInvoker) level.getChunkSource().chunkMap).arenasLd$saveChunk(chunk);
            }
        } catch (RuntimeException e) {
            ArenasLdMod.LOGGER.warn("[Arenas] Could not save the controller at {} right after its run ended; "
                + "the next chunk save writes it", pos, e);
        }
    }

    /** At server stop, before the last save: every controller with runs saves its last tick. */
    public static void onStopping(MinecraftServer server) {
        for (RunSaveCadence cadence : List.copyOf(WITH_RUNS)) {
            ServerLevel level = cadence.level;
            if (level != null && cadence.pos != null && Objects.equals(server.getLevel(level.dimension()), level)) {
                level.blockEntityChanged(cadence.pos);
            }
        }
    }

    public static void clear() {
        WITH_RUNS.clear();
    }
}
