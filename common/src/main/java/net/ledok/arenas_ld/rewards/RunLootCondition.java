package net.ledok.arenas_ld.rewards;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.registry.RegistryBridge;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemConditionType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The {@code arenas_ld:run} loot condition (4.47.0): lets an ordinary loot table gate entries or pools on the run
 * it pays for, so one shared gear table can carry hardcore-only, modifier-only or party-size-gated entries instead
 * of one copy per combination. Every field is optional and all given ones must hold:
 * <pre>{@code
 * { "condition": "arenas_ld:run",
 *   "hardcore": true,                       // or false: only non-hardcore runs
 *   "modes": ["dungeon", "raid"],           // dungeon | raid | arena
 *   "activities": ["arenas_ld:crypt"],
 *   "difficulties": ["hard", "nightmare"],  // dungeons and raids; arena runs have none
 *   "modifiers": ["frozen_ground"],         // all of these run modifiers were picked
 *   "excluded_modifiers": ["items_to_xp"],  // none of these were picked
 *   "min_party": 3, "max_party": 5 }        // players who started the run
 * }</pre>
 *
 * <p>Vanilla loot contexts don't carry run data, so the run is handed over through a thread-local that
 * {@link net.ledok.arenas_ld.util.RewardDelivery#rollLoot} sets around the roll ({@link #with}). Outside an Arenas
 * reward roll (a chest, a mob drop, another mod rolling the table) there is no run and the condition is false; wrap
 * it in {@code minecraft:inverted} for "only outside runs". Rolls must stay synchronous on the rolling thread or
 * the context is missing.
 *
 * <p>A party bound fails when the party size is unknown (0, an old run), so a bonus never leaks to runs it can't
 * check. Per-tier gating needs no condition: each tier already names its own loot table.
 */
public record RunLootCondition(Optional<Boolean> hardcore, List<RewardModifiers.Mode> modes,
                               List<ResourceLocation> activities, List<String> difficulties,
                               List<String> modifiers, List<String> excludedModifiers,
                               Optional<Integer> minParty, Optional<Integer> maxParty) implements LootItemCondition {

    private static final Codec<RewardModifiers.Mode> MODE_CODEC = StringRepresentable.fromValues(() -> new ModeName[]{
        ModeName.DUNGEON, ModeName.RAID, ModeName.ARENA}).xmap(ModeName::mode, ModeName::of);

    public static final MapCodec<RunLootCondition> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
        Codec.BOOL.optionalFieldOf("hardcore").forGetter(RunLootCondition::hardcore),
        MODE_CODEC.listOf().optionalFieldOf("modes", List.of()).forGetter(RunLootCondition::modes),
        ResourceLocation.CODEC.listOf().optionalFieldOf("activities", List.of()).forGetter(RunLootCondition::activities),
        Codec.STRING.listOf().optionalFieldOf("difficulties", List.of()).forGetter(RunLootCondition::difficulties),
        Codec.STRING.listOf().optionalFieldOf("modifiers", List.of()).forGetter(RunLootCondition::modifiers),
        Codec.STRING.listOf().optionalFieldOf("excluded_modifiers", List.of()).forGetter(RunLootCondition::excludedModifiers),
        Codec.intRange(1, Integer.MAX_VALUE).optionalFieldOf("min_party").forGetter(RunLootCondition::minParty),
        Codec.intRange(1, Integer.MAX_VALUE).optionalFieldOf("max_party").forGetter(RunLootCondition::maxParty)
    ).apply(i, RunLootCondition::new));

    public static final LootItemConditionType TYPE = RegistryBridge.register(BuiltInRegistries.LOOT_CONDITION_TYPE,
        ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "run"), new LootItemConditionType(CODEC));

    /** The run whose reward is being rolled on this thread, or null outside an Arenas reward roll. */
    private static final ThreadLocal<RunRewardContext> CURRENT = new ThreadLocal<>();

    public RunLootCondition {
        modes = List.copyOf(modes);
        activities = List.copyOf(activities);
        difficulties = List.copyOf(difficulties);
        modifiers = List.copyOf(modifiers);
        excludedModifiers = List.copyOf(excludedModifiers);
    }

    /** Called from {@code registerContent} so the type registers in the loader's registration window. */
    public static void initialize() {
        // Touching the class runs the static registration above.
    }

    /**
     * Runs {@code roll} with {@code run} as the current run, then restores whatever was current before (so a nested
     * roll can't clear an outer payout's context). A null {@code run} keeps the current one.
     */
    public static <T> T with(@Nullable RunRewardContext run, Supplier<T> roll) {
        if (run == null) {
            return roll.get();
        }
        RunRewardContext previous = CURRENT.get();
        CURRENT.set(run);
        try {
            return roll.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /** The run being rolled for on this thread, or null. */
    public static @Nullable RunRewardContext current() {
        return CURRENT.get();
    }

    @Override
    public LootItemConditionType getType() {
        return TYPE;
    }

    @Override
    public boolean test(LootContext context) {
        return matches(CURRENT.get());
    }

    /** Whether {@code run} satisfies every given field; false without a run. */
    public boolean matches(@Nullable RunRewardContext run) {
        if (run == null) {
            return false;
        }
        if (hardcore.isPresent() && hardcore.get() != isHardcore(run)) {
            return false;
        }
        if (!modes.isEmpty() && !modes.contains(run.mode())) {
            return false;
        }
        if (!activities.isEmpty() && (run.activity() == null || !activities.contains(run.activity()))) {
            return false;
        }
        if (!difficulties.isEmpty() && (run.difficulty() == null
                || difficulties.stream().noneMatch(d -> d.equalsIgnoreCase(run.difficulty())))) {
            return false;
        }
        for (String id : modifiers) {
            if (!run.runModifiers().contains(id)) {
                return false;
            }
        }
        for (String id : excludedModifiers) {
            if (run.runModifiers().contains(id)) {
                return false;
            }
        }
        if (minParty.isPresent() || maxParty.isPresent()) {
            if (run.partySize() <= 0) {
                return false;
            }
            // The size that is harder to meet: those still in for a minimum, those who started for a maximum, so
            // alts that /exit neither fill a big party nor turn a group into a "solo" run.
            if (minParty.isPresent() && run.finishPartySize() < minParty.get()) {
                return false;
            }
            if (maxParty.isPresent() && run.partySize() > maxParty.get()) {
                return false;
            }
        }
        return true;
    }

    /** Hardcore is the {@code hardcore_run} modifier now; old runs carry the flag instead. Either counts. */
    private static boolean isHardcore(RunRewardContext run) {
        return run.hardcore() || run.runModifiers().contains(RunModifierCatalog.HARDCORE);
    }

    /** Lower-case JSON names for {@link RewardModifiers.Mode}, which has no serialized form of its own. */
    private enum ModeName implements StringRepresentable {
        DUNGEON(RewardModifiers.Mode.DUNGEON), RAID(RewardModifiers.Mode.RAID), ARENA(RewardModifiers.Mode.ARENA);

        private final RewardModifiers.Mode mode;

        ModeName(RewardModifiers.Mode mode) {
            this.mode = mode;
        }

        RewardModifiers.Mode mode() {
            return mode;
        }

        static ModeName of(RewardModifiers.Mode mode) {
            return valueOf(mode.name());
        }

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
