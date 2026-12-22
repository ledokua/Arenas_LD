package net.ledok.arenas_ld.dungeon.run;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.dungeon.proximity.ProximityMachine;
import net.minecraft.core.UUIDUtil;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 4.63.0: a proximity run's progress, saved with the run by room key (never by position): the current encounter, the
 * cleared ones, its activation state, the pack it spawned and the final boss. A WARNING or BLOCKED state reads back as
 * DORMANT ({@link ProximityMachine#restore}); an ACTIVE pack is matched with its saved UUIDs once the entities load.
 */
public final class ProximityRun {
    public static final Codec<ProximityRun> CODEC = RecordCodecBuilder.create(i -> i.group(
        Codec.STRING.optionalFieldOf("current", "").forGetter(run -> run.current),
        Codec.STRING.listOf().optionalFieldOf("cleared", List.of()).forGetter(run -> List.copyOf(run.cleared)),
        Codec.STRING.optionalFieldOf("state", ProximityMachine.State.DORMANT.id()).forGetter(run -> run.machine.state().id()),
        Codec.INT.optionalFieldOf("blocked", 0).forGetter(run -> run.machine.blockedCount()),
        UUIDUtil.CODEC.listOf().optionalFieldOf("spawned", List.of()).forGetter(run -> List.copyOf(run.spawned)),
        UUIDUtil.CODEC.optionalFieldOf("boss").forGetter(run -> Optional.ofNullable(run.boss)),
        Codec.BOOL.optionalFieldOf("bossDied", false).forGetter(run -> run.bossDied)
    ).apply(i, ProximityRun::new));

    /** The current encounter's room key; "" when none is left. */
    private String current;
    private final List<String> cleared;
    private final ProximityMachine machine = new ProximityMachine();
    /** The current encounter's pack (empty until it spawns). */
    private final List<UUID> spawned;
    /** The final encounter's boss, once it spawned. */
    @Nullable private UUID boss;
    /** The boss's death was recorded: the only way a proximity run is won. */
    private boolean bossDied;
    /** Not saved: the restored state was logged and reconciled. */
    private transient boolean restoreLogged;
    /** Not saved: the most summons the pack had alive at once (logs). */
    private transient int peakSummons;

    private ProximityRun(String current, List<String> cleared, String state, int blocked, List<UUID> spawned,
                         Optional<UUID> boss, boolean bossDied) {
        this.current = current;
        this.cleared = new ArrayList<>(cleared);
        this.spawned = new ArrayList<>(spawned);
        this.boss = boss.orElse(null);
        this.bossDied = bossDied;
        this.machine.restore(ProximityMachine.State.of(state), blocked);
    }

    /** A new run, its first encounter current. */
    public static ProximityRun start(String firstEncounter) {
        ProximityRun run = new ProximityRun(firstEncounter, List.of(), ProximityMachine.State.DORMANT.id(), 0, List.of(),
            Optional.empty(), false);
        run.restoreLogged = true;
        return run;
    }

    public String current() {
        return current;
    }

    public List<String> cleared() {
        return List.copyOf(cleared);
    }

    public ProximityMachine machine() {
        return machine;
    }

    public List<UUID> spawned() {
        return List.copyOf(spawned);
    }

    @Nullable
    public UUID boss() {
        return boss;
    }

    public boolean bossDied() {
        return bossDied;
    }

    public int peakSummons() {
        return peakSummons;
    }

    void notePeakSummons(int summons) {
        peakSummons = Math.max(peakSummons, summons);
    }

    /** The pack spawned (or was adopted after a restart). */
    void packSpawned(List<UUID> mobs, @Nullable UUID finalBoss) {
        spawned.clear();
        spawned.addAll(mobs);
        if (finalBoss != null) {
            boss = finalBoss;
        }
        peakSummons = 0;
    }

    void recordBossDeath() {
        bossDied = true;
    }

    /** The current encounter was cleared; {@code next} becomes current ("" when none is left). */
    void advance(String next) {
        if (!current.isEmpty() && !cleared.contains(current)) {
            cleared.add(current);
        }
        current = next;
        spawned.clear();
        peakSummons = 0;
        machine.reset();
    }

    /** Whether the restore was handled (first tick after a load). */
    boolean takeRestore() {
        if (restoreLogged) {
            return false;
        }
        restoreLogged = true;
        return true;
    }

    /** For the run's save cadence: changes that a restart must keep. */
    public int saveHash() {
        return java.util.Objects.hash(current, cleared, machine.state(), machine.blockedCount(), spawned, boss, bossDied);
    }
}
