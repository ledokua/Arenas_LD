package net.ledok.arenas_ld.dungeon.run;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.util.EndRewardPerks;
import net.minecraft.core.UUIDUtil;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The per-player state every run kind shares (4.47.0): who is in the run and how they stand (participants,
 * return points, downed and disconnected players), the run modifiers the lobby picked and the reward perks captured
 * for each player. {@link DungeonRun}, {@code RaidRun} and {@code ArenaRun} each hold one, so a field all three need
 * is added here once instead of three times.
 *
 * <p>{@link #MAP_CODEC} is flattened into each run's codec with the keys the runs always used, so saves from earlier
 * builds load unchanged and a run saved now still loads in an earlier build.
 *
 * <p>The mutators are public because the three run classes live in different packages; the runs keep their core
 * private and expose only package-private delegates, so outside code still cannot change run state directly.
 * Not thread-safe: runs tick on the server thread only.
 */
public final class RunCore {

    /** Hardcore raids and arenas (LeDok 2026-12-23): away longer than this counts as falling. */
    public static final int HARDCORE_REJOIN_TICKS = 60 * 20;

    /** In join order: the first entry is who started the run, and the HUD lists players in this order. */
    private final Map<UUID, RunParticipant> participants;
    private final Map<UUID, PlayerReturnPoint> returnPoints;
    private final Map<UUID, DownedPlayer> downedPlayers;
    private final Map<UUID, Long> disconnectedAt;
    /**
     * Hardcore raids and arenas (4.62.2): who dropped mid-run, and since when. Not saved on purpose: after a server
     * restart nobody is out for being away, only the usual disconnect grace counts.
     */
    private final Map<UUID, Long> hardcoreAwaySince = new HashMap<>();
    /** The run modifiers the lobby picked (config run_modifiers ids), fixed at run start. */
    private final List<String> runModifiers;
    /** LuckPerms reward perks captured while each player was online in this run (see EndRewardPerks). */
    private final Map<UUID, EndRewardPerks> perkSnapshots;

    public RunCore() {
        this(Map.of(), Map.of(), Map.of(), Map.of(), List.of(), Map.of());
    }

    private RunCore(
        Map<UUID, RunParticipant> participants,
        Map<UUID, PlayerReturnPoint> returnPoints,
        Map<UUID, DownedPlayer> downedPlayers,
        Map<UUID, Long> disconnectedAt,
        List<String> runModifiers,
        Map<UUID, EndRewardPerks> perkSnapshots
    ) {
        this.participants = new LinkedHashMap<>(participants);
        this.returnPoints = new HashMap<>(returnPoints);
        this.downedPlayers = new HashMap<>(downedPlayers);
        this.disconnectedAt = new HashMap<>(disconnectedAt);
        this.runModifiers = new ArrayList<>(runModifiers);
        this.perkSnapshots = new HashMap<>(perkSnapshots);
    }

    // ---- Reads ----

    public Map<UUID, RunParticipant> participants() { return Collections.unmodifiableMap(participants); }
    public Map<UUID, PlayerReturnPoint> returnPoints() { return Collections.unmodifiableMap(returnPoints); }
    public Map<UUID, DownedPlayer> downedPlayers() { return Collections.unmodifiableMap(downedPlayers); }
    public Map<UUID, Long> disconnectedAt() { return Collections.unmodifiableMap(disconnectedAt); }
    public List<String> runModifiers() { return Collections.unmodifiableList(runModifiers); }
    /** Mutable on purpose: the lifecycle snapshots at run start and refreshes at payout. */
    public Map<UUID, EndRewardPerks> perkSnapshots() { return perkSnapshots; }

    /**
     * How many players started the run (the party-size reward factor). The participants map is only added to at
     * the start; a player who leaves stays in it as REMOVED, so its size never shrinks mid-run (and it is saved
     * with the run, so a restart keeps it).
     */
    public int startPartySize() { return participants.size(); }

    /**
     * How many players are still in the run (not REMOVED: those who left, forfeited or died in hardcore), the
     * winners a payout pays. Paired with {@link #startPartySize} so leavers can neither raise nor keep a party-size
     * factor (see {@link net.ledok.arenas_ld.rewards.RunRewardContext}).
     */
    public int finishPartySize() {
        return (int) participants.values().stream().filter(RunParticipant::isEligibleForLoot).count();
    }

    /** True if the player is currently within their disconnect grace window. */
    public boolean isDisconnected(UUID uuid) { return disconnectedAt.containsKey(uuid); }

    /** Dropped mid-run in hardcore and not back yet (also once they are out for it). */
    public boolean isHardcoreAway(UUID uuid) { return hardcoreAwaySince.containsKey(uuid); }

    /** Away in hardcore for longer than {@link #HARDCORE_REJOIN_TICKS}. */
    public boolean isHardcoreAwayOver(UUID uuid, long now) {
        Long since = hardcoreAwaySince.get(uuid);
        return since != null && now - since > HARDCORE_REJOIN_TICKS;
    }

    /** True if the player has an active downed (awaiting-respawn) entry. */
    public boolean isDowned(UUID uuid) { return downedPlayers.containsKey(uuid); }

    /** UUIDs of participants whose status is exactly ACTIVE. */
    public Set<UUID> activeParticipantUuids() {
        return participants.values().stream()
            .filter(p -> p.status() == ParticipantStatus.ACTIVE)
            .map(RunParticipant::playerUuid)
            .collect(Collectors.toUnmodifiableSet());
    }

    /** UUIDs of participants eligible for loot at win — any status except REMOVED. */
    public Set<UUID> lootEligibleUuids() {
        return participants.values().stream()
            .filter(RunParticipant::isEligibleForLoot)
            .map(RunParticipant::playerUuid)
            .collect(Collectors.toUnmodifiableSet());
    }

    // ---- Writes (reached only through the runs' package-private delegates) ----

    public void setRunModifiers(Collection<String> ids) { runModifiers.clear(); runModifiers.addAll(ids); }
    public void putParticipant(RunParticipant p) { participants.put(p.playerUuid(), p); }
    public void removeParticipant(UUID uuid) { participants.remove(uuid); }
    public void setReturnPoint(UUID uuid, PlayerReturnPoint rp) { returnPoints.put(uuid, rp); }
    public void removeReturnPoint(UUID uuid) { returnPoints.remove(uuid); }
    public void setDowned(DownedPlayer dp) { downedPlayers.put(dp.playerUuid(), dp); }
    public void clearDowned(UUID uuid) { downedPlayers.remove(uuid); }
    public void markDisconnected(UUID uuid, long tick) { disconnectedAt.put(uuid, tick); }
    public void clearDisconnected(UUID uuid) { disconnectedAt.remove(uuid); hardcoreAwaySince.remove(uuid); }
    public void markHardcoreAway(UUID uuid, long tick) { hardcoreAwaySince.put(uuid, tick); }

    /**
     * Called once on load with the run's saved hardcore flag: a run saved before hardcore became the hardcore_run
     * modifier has only the flag, which alone means that modifier.
     */
    public void applyLegacyHardcore(boolean hardcore) {
        setRunModifiers(net.ledok.arenas_ld.rewards.RunModifierCatalog.withLegacyHardcore(List.copyOf(runModifiers), hardcore));
    }

    // ---- Serialization ----

    /**
     * Flattened into each run's codec: these keys sit at the top level of a saved run, exactly where the runs kept
     * them before RunCore existed. participants, returnPoints and downedPlayers stay required, as they always were.
     */
    public static final MapCodec<RunCore> MAP_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
        Codec.unboundedMap(UUIDUtil.STRING_CODEC, RunParticipant.CODEC)
            .fieldOf("participants").forGetter(RunCore::participants),
        Codec.unboundedMap(UUIDUtil.STRING_CODEC, PlayerReturnPoint.CODEC)
            .fieldOf("returnPoints").forGetter(RunCore::returnPoints),
        Codec.unboundedMap(UUIDUtil.STRING_CODEC, DownedPlayer.CODEC)
            .fieldOf("downedPlayers").forGetter(RunCore::downedPlayers),
        Codec.unboundedMap(UUIDUtil.STRING_CODEC, Codec.LONG)
            .optionalFieldOf("disconnectedAt", Map.of()).forGetter(RunCore::disconnectedAt),
        Codec.STRING.listOf().optionalFieldOf("runModifiers", List.of()).forGetter(RunCore::runModifiers),
        EndRewardPerks.SNAPSHOT_CODEC.optionalFieldOf("perkSnapshots", Map.of()).forGetter(RunCore::perkSnapshots)
    ).apply(instance, RunCore::new));
}
