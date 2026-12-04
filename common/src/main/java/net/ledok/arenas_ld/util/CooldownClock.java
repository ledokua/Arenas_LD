package net.ledok.arenas_ld.util;

import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * Instance cooldowns count down in one-second steps instead of one tick at a time: a controller
 * used to rewrite (and mark dirty) every cooling instance on every tick, though screens only show
 * whole seconds. A step lands on game ticks divisible by {@link #STEP_TICKS} and takes that many
 * ticks off; a cooldown that starts between steps gets the part of the second already gone added
 * back ({@link #aligned}), so it still lasts its full length. The saved field stays "remaining
 * ticks", and like before a cooldown only counts while its controller ticks. A staff reset sets a
 * cooldown to one tick and asks for an extra pass on the next tick ({@link #advance}).
 */
public final class CooldownClock {
    public static final int STEP_TICKS = 20;

    private CooldownClock() {
    }

    /** Whether cooldowns count down this tick. */
    public static boolean isStep(Level level) {
        return isStep(level.getGameTime());
    }

    /**
     * {@code ticks} for a cooldown starting now, padded so the first step doesn't cut it short.
     * {@code steppedThisTick} says whether the controller already counted its cooldowns this
     * tick: a cooldown that starts on a step tick before that (a boss dying in the entity tick,
     * which runs before block entities) would lose a whole second to the step later in the tick.
     */
    public static int aligned(int ticks, @Nullable Level level, boolean steppedThisTick) {
        if (ticks <= 0 || level == null) {
            return ticks;
        }
        return aligned(ticks, level.getGameTime(), steppedThisTick);
    }

    /** {@link #aligned(int, Level, boolean)} at game tick {@code gameTime}. */
    public static int aligned(int ticks, long gameTime, boolean steppedThisTick) {
        if (ticks <= 0) {
            return ticks;
        }
        long pad = Math.floorMod(gameTime, STEP_TICKS);
        if (pad == 0 && !steppedThisTick) {
            pad = STEP_TICKS;
        }
        return (int) Math.min(Integer.MAX_VALUE, ticks + pad);
    }

    /** Whether game tick {@code gameTime} is a step. */
    public static boolean isStep(long gameTime) {
        return gameTime % STEP_TICKS == 0;
    }

    /**
     * What is left of {@code remaining} after this tick: a step takes a second off; between steps
     * only a cooldown a staff reset cut to one tick ends, so a reset frees the instance on the next
     * tick rather than at the next whole second.
     */
    public static int advance(int remaining, boolean step) {
        if (step) {
            return Math.max(0, remaining - STEP_TICKS);
        }
        return remaining <= 1 ? 0 : remaining;
    }
}
