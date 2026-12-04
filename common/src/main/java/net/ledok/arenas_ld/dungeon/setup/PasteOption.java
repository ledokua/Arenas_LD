package net.ledok.arenas_ld.dungeon.setup;

/**
 * The parts a paste can write (4.48.0), as bits of one mask. Lang keys: {@code screen.arenas_ld.setup.option.<id>}
 * and {@code ….hint}.
 */
public enum PasteOption {
    /** Room: objective type and numbers (protect mob and its attributes, entry share, mob cap). */
    OBJECTIVE("objective"),
    /** Room: the clear reward. */
    REWARD("reward"),
    /** Room name, or a single spawner's name. */
    NAME("name"),
    /** Spawners: mob id, attributes, equipment, summon data, split strength, minion scaling. */
    MOBS("mobs"),
    /** Spawners: wave. */
    WAVES("waves"),
    /** Spawners: mob count. */
    COUNTS("counts"),
    /** Room paste: each matched spawner's name. */
    SPAWNER_NAMES("spawner_names"),
    /** Room paste onto the same layout: respawn points, protect position, goal zone, spawn positions. */
    POSITIONS("positions");

    private final String id;

    PasteOption(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public int bit() {
        return 1 << ordinal();
    }

    public boolean in(int mask) {
        return (mask & bit()) != 0;
    }

    /** Every option's bit. */
    public static final int ALL = (1 << values().length) - 1;

    /** The mask of {@code options}. */
    public static int mask(PasteOption... options) {
        int mask = 0;
        for (PasteOption option : options) {
            mask |= option.bit();
        }
        return mask;
    }
}
