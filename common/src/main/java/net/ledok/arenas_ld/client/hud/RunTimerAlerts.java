package net.ledok.arenas_ld.client.hud;

import net.ledok.arenas_ld.client.ArenasClientConfig;
import net.ledok.arenas_ld.packet.RunHudPayload;
import net.ledok.arenas_ld.screen.ArenasUi;
import net.ledok.vectorlib.client.canvas.Colors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

/**
 * What both run-timer HUD looks share about time pressure (4.47.0): the warn / danger tint with a pulse as the run clock
 * runs low, the optional tick sound in the last seconds ({@code run_timer_tick}), and the "−0:30" flash when the server
 * timer jumps against the local countdown (a death penalty; a rise shows as "+").
 *
 * <p>{@link RunTimerHud#onPayload} feeds every payload here once, before it picks a look, so the jump is measured once
 * whichever look shows it, and switching looks mid-run keeps a running flash.
 */
final class RunTimerAlerts {
    /** A jump smaller than this (2 s) is drift between the client clock and the server's, not a real change. */
    private static final int JUMP_THRESHOLD_TICKS = 40;
    /** How long a jump flash stays (fully visible for the first half, then fades). */
    private static final int FLASH_TICKS = 50;
    /** Clocks shorter than this get no low-time tint (arena prepare and between-wave waits never do). */
    private static final int MIN_TINTED_TOTAL_TICKS = 60 * 20;
    private static final int WARN_MAX_TICKS = 60 * 20;
    private static final int DANGER_MAX_TICKS = 15 * 20;
    /** Mirrors the HUDs' own silence limit: an older payload is no baseline for a jump. */
    private static final long STALE_TICKS = 80;
    /**
     * The server sends once a second; a longer gap means it may have stopped its clock meanwhile (a raid waiting for a
     * missing boss sends nothing while paused, a lagging server ticks slower than the client's clock), so a rise after
     * such a gap is the clock having stood still, not time added.
     */
    private static final long REGULAR_GAP_TICKS = net.ledok.arenas_ld.util.RunHudSync.SEND_INTERVAL_TICKS + JUMP_THRESHOLD_TICKS / 2;
    /** Arena label keys of the countdowns before a wave: their clock is a wait, not time running out. */
    private static final String ARENA_PREPARE_KEY = "hud.arenas_ld.arena.prepare";
    private static final String ARENA_NEXT_WAVE_KEY = "hud.arenas_ld.arena.next_wave";
    private static final String ARENA_LABEL_PREFIX = "hud.arenas_ld.arena.";

    enum Level { NORMAL, WARN, DANGER }

    private static @Nullable RunHudPayload last;
    private static long lastAtTick;
    private static int flashDeltaTicks;
    private static long flashAtTick = Long.MIN_VALUE;
    private static int lastTickSecond = -1;

    private RunTimerAlerts() {
    }

    /** Measures the jump between where the local countdown was and what the server now says. */
    static void onPayload(RunHudPayload payload, long now) {
        if (payload.kind() == RunHudPayload.Kind.HIDDEN) {
            clear();
            return;
        }
        RunHudPayload previous = last;
        long since = now - lastAtTick;
        // A new phase (arena wave, prepare → wave, run → CLOSE) restarts the clock on purpose: no flash then. Arenas
        // send all their phases as RUN, often with the same total (no extra time per wave), so the phase is also told
        // by the label; a clock at its full total is a fresh one either way.
        if (previous != null && since >= 0 && since <= STALE_TICKS
            && previous.kind() == payload.kind() && previous.totalTicks() == payload.totalTicks()
            && payload.kind() == RunHudPayload.Kind.RUN
            && samePhase(previous, payload) && payload.remainingTicks() < payload.totalTicks()) {
            long expected = Math.max(0, previous.remainingTicks() - since);
            long delta = payload.remainingTicks() - expected;
            boolean pausedRise = delta > 0 && since > REGULAR_GAP_TICKS;
            // Hitting zero locally is not a jump (the local countdown stops at 0 too).
            if (Math.abs(delta) > JUMP_THRESHOLD_TICKS && !pausedRise
                && !(expected == 0 && payload.remainingTicks() == 0)) {
                flashDeltaTicks = (int) delta;
                flashAtTick = now;
            }
        }
        if (previous != null && previous.kind() != payload.kind()) {
            flashAtTick = Long.MIN_VALUE;
        }
        last = payload;
        lastAtTick = now;
    }

    /**
     * Whether two payloads are the same timer phase. Only arena labels carry the phase (prepare, next wave N, wave N);
     * their wave number is the first argument (the second, the mobs left, changes all the time). Dungeon and raid
     * labels change with rooms and countdowns while the one run clock keeps going, so they never mark a new phase.
     */
    static boolean samePhase(RunHudPayload a, RunHudPayload b) {
        String keyA = arenaKey(a);
        String keyB = arenaKey(b);
        if (keyA == null && keyB == null) {
            return true;
        }
        if (keyA == null || keyB == null || !keyA.equals(keyB)) {
            return false;
        }
        return firstArg(a).equals(firstArg(b));
    }

    /** The arena label key of {@code payload}, or null for any other label. */
    private static @Nullable String arenaKey(RunHudPayload payload) {
        if (payload.label().getContents() instanceof TranslatableContents tc && tc.getKey().startsWith(ARENA_LABEL_PREFIX)) {
            return tc.getKey();
        }
        return null;
    }

    private static String firstArg(RunHudPayload payload) {
        if (payload.label().getContents() instanceof TranslatableContents tc && tc.getArgs().length > 0) {
            Object arg = tc.getArgs()[0];
            return arg instanceof net.minecraft.network.chat.Component c ? c.getString() : String.valueOf(arg);
        }
        return "";
    }

    /** An arena's prepare or between-wave wait: a countdown to the next fight, not the run running out. */
    private static boolean isArenaWait(RunHudPayload payload) {
        String key = arenaKey(payload);
        return ARENA_PREPARE_KEY.equals(key) || ARENA_NEXT_WAVE_KEY.equals(key);
    }

    static void clear() {
        last = null;
        flashAtTick = Long.MIN_VALUE;
        lastTickSecond = -1;
    }

    /** How low the clock is. Only real run clocks (a minute or longer) get tinted; the last 25% / 10% caps short ones. */
    static Level level(RunHudPayload payload, float remainingTicks) {
        if (payload.kind() != RunHudPayload.Kind.RUN || payload.totalTicks() < MIN_TINTED_TOTAL_TICKS
            || isArenaWait(payload)) {
            return Level.NORMAL;
        }
        int danger = Math.min(DANGER_MAX_TICKS, payload.totalTicks() / 10);
        int warn = Math.min(WARN_MAX_TICKS, payload.totalTicks() / 4);
        if (remainingTicks <= danger) {
            return Level.DANGER;
        }
        return remainingTicks <= warn ? Level.WARN : Level.NORMAL;
    }

    /** The timer digits' color: {@code base}, amber when low, a red pulse (twice a second) when nearly out. */
    static int timerColor(int base, Level level, long now, float partialTick) {
        int color = switch (level) {
            case NORMAL -> base;
            case WARN -> ArenasUi.WARN;
            case DANGER -> {
                float wave = 0.5f + 0.5f * Mth.cos((now + partialTick) * (Mth.TWO_PI / 10f));
                yield Colors.lerp(ArenasUi.DANGER, 0xFFFFD0C8, wave * 0.6f);
            }
        };
        // A fresh jump tints the digits for a moment too, so the eye lands on it.
        float flash = flashProgress(now, partialTick);
        if (flash >= 0 && flash < 0.3f) {
            color = flashColor();
        }
        return color;
    }

    /** The panel border while low (warn / danger), or {@code base}. */
    static int borderColor(int base, Level level) {
        return switch (level) {
            case NORMAL -> base;
            case WARN -> ArenasUi.WARN;
            case DANGER -> ArenasUi.DANGER;
        };
    }

    /** 0..1 through the current jump flash, or -1 when none shows. */
    static float flashProgress(long now, float partialTick) {
        if (flashAtTick == Long.MIN_VALUE) {
            return -1;
        }
        float t = (now - flashAtTick + partialTick) / FLASH_TICKS;
        return t < 0 || t >= 1 ? -1 : t;
    }

    /** The flash's opacity at {@code progress}: solid for the first half, then fading out. */
    static float flashOpacity(float progress) {
        return progress < 0.5f ? 1f : 1f - (progress - 0.5f) * 2f;
    }

    /** "−0:30" / "+0:15" for the last jump. */
    static String flashText() {
        int seconds = Math.round(Math.abs(flashDeltaTicks) / 20f);
        return (flashDeltaTicks < 0 ? "−" : "+") + (seconds / 60) + ":" + String.format(java.util.Locale.ROOT, "%02d", seconds % 60);
    }

    static int flashColor() {
        return flashDeltaTicks < 0 ? ArenasUi.DANGER : ArenasUi.GOOD;
    }

    /** The optional soft tick once per second while the clock is in danger ({@code run_timer_tick: "on"}). */
    static void tickSound(Level level, int secondsLeft) {
        if (level != Level.DANGER || secondsLeft <= 0 || !ArenasClientConfig.get().runTimerTick()) {
            lastTickSecond = -1;
            return;
        }
        if (secondsLeft == lastTickSecond) {
            return;
        }
        boolean first = lastTickSecond < 0;
        lastTickSecond = secondsLeft;
        Minecraft mc = Minecraft.getInstance();
        // Not on the first frame in danger (a rejoin or a style switch would tick at once), nor while paused.
        if (first || mc.isPaused()) {
            return;
        }
        // Higher in the last five seconds.
        float pitch = secondsLeft <= 5 ? 1.6f : 1.2f;
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_HAT.value(), pitch, 0.35f));
    }
}
