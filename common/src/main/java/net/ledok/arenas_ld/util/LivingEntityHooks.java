package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.GameType;
import net.minecraft.world.scores.PlayerTeam;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Loader-neutral implementations of the LivingEntity behaviour hooks. On Fabric
 * these are driven by LivingEntityMixin; on NeoForge by the corresponding
 * NeoForge events (LivingIncomingDamageEvent / LivingDeathEvent / LivingDropsEvent).
 */
public final class LivingEntityHooks {
    private LivingEntityHooks() {}

    /**
     * Scales damage a player takes by the dungeon tier's damage multiplier (subject
     * to the configured damage-source filter) or the raid tier's. Arena runs don't scale
     * player damage. Returns the (possibly unchanged) amount.
     */
    public static float modifyPlayerHurtAmount(ServerPlayer player, DamageSource source, float amount) {
        double multiplier = switch (RunIndex.active(player.server, player.getUUID())) {
            case RunIndex.DungeonRef dungeon -> matchesDungeonDamageFilter(source)
                ? dungeon.run().resolvedTierConfig().damageMultiplier() : 1.0;
            case RunIndex.RaidRef raid -> raid.run().resolvedTierConfig().damageMultiplier();
            case RunIndex.ArenaRef arena -> 1.0;
            case null -> 1.0;
        };
        return multiplier == 1.0 ? amount : (float) (amount * multiplier);
    }

    /**
     * Damage any living entity takes: a player's run scaling ({@link #modifyPlayerHurtAmount}), then the run
     * modifiers' damage taken (run players) and dealt (by run players to anything but players).
     */
    public static float modifyHurtAmount(LivingEntity target, DamageSource source, float amount) {
        if (target instanceof ServerPlayer player) {
            amount = modifyPlayerHurtAmount(player, source, amount);
        }
        return net.ledok.arenas_ld.util.RunEffects.modifyDamage(target, source, amount);
    }

    private static boolean matchesDungeonDamageFilter(DamageSource source) {
        if (source == null) {
            return true;
        }
        String filter = net.ledok.arenas_ld.config.ArenasLdConfig.getInstance().dungeon_damage_source_filter;
        if (filter == null) {
            return true;
        }
        return switch (filter.toUpperCase(Locale.ROOT)) {
            case "LIVING" -> source.getEntity() instanceof LivingEntity;
            case "MOB" -> source.getEntity() instanceof Mob;
            default -> true;
        };
    }

    /**
     * Routes a lethal hit on a player inside a dungeon/raid/arena run to the
     * corresponding down/hardcore-death handling (which restores health itself).
     * Returns true if the death was intercepted and vanilla death must be cancelled.
     *
     * <p>While the fight goes on, Prisms_LD's rescue module is asked first ({@link RescueCompat}): a player it puts on
     * the ground can be helped up, and is no death for the run until their time there is over.
     *
     * @param source the deadly hit, null when unknown (health set to 0 outside a hit)
     */
    public static boolean handlePlayerLethal(ServerPlayer player, @Nullable DamageSource source) {
        if (player.gameMode.getGameModeForPlayer() == GameType.SPECTATOR) {
            return false;
        }
        RunIndex.RunRef ref = RunIndex.active(player.server, player.getUUID());
        boolean fighting = switch (ref) {
            case RunIndex.DungeonRef dungeon -> net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle.stillPlaying(dungeon.run());
            case RunIndex.RaidRef raid -> !RaidRunLifecycle.fightOver(raid.run());
            case RunIndex.ArenaRef arena -> !ArenaRunLifecycle.fightOver(arena.run());
            case null -> false;
        };
        if (fighting && RescueCompat.goDown(player, source)) {
            if (ref instanceof RunIndex.ArenaRef arena) {
                ArenaRunLifecycle.onPlayerOnGround(arena.runLevel(), arena.run());
            }
            return true;
        }
        // A real death (down, one life or hardcore), which Minecraft never sees. Not after the fight: then they only stand up.
        if (fighting) RescueCompat.died(player);
        switch (ref) {
            case RunIndex.DungeonRef dungeon -> handleDungeonPlayerDown(player, dungeon.run());
            case RunIndex.RaidRef raid -> {
                if (RaidRunLifecycle.fightOver(raid.run())) {
                    // Audit L11: after the fight nobody is downed (no countdown would run): back on their feet.
                    RaidRunLifecycle.standUpAfterFight(raid.runLevel(), raid.controller(), raid.run(), player);
                } else if (raid.run().oneLife()) {
                    RaidRunLifecycle.handlePlayerHardcoreDeath(raid.runLevel(), raid.run(), player);
                } else {
                    RaidRunLifecycle.handlePlayerDown(raid.runLevel(), raid.controller(), raid.run(), player);
                }
            }
            case RunIndex.ArenaRef arena -> {
                if (ArenaRunLifecycle.fightOver(arena.run())) {
                    // Audit L11: the same for an arena run on its exit timer.
                    ArenaRunLifecycle.standUpAfterFight(arena.runLevel(), arena.controller(), arena.run(), player);
                } else if (arena.run().hardcoreEnabled()) {
                    ArenaRunLifecycle.handlePlayerHardcoreDeath(arena.runLevel(), arena.controller(), arena.run(), player);
                } else {
                    ArenaRunLifecycle.handlePlayerDown(arena.runLevel(), arena.controller(), arena.run(), player);
                }
            }
            case null -> {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether natural loot-table drops (bones, arrows, rotten flesh, …) should be
     * suppressed for this mob (arena "Enable drops" toggle off). Configured
     * equipment never drops regardless (its drop chance is forced to 0 at spawn).
     */
    public static boolean suppressNaturalLoot(LivingEntity entity) {
        return entity.getTags().contains(EntityEquipmentHelper.NO_NATURAL_LOOT_TAG);
    }

    /**
     * Whether a vanilla mob conversion (zombie → drowned, skeleton → stray, zombie-villager
     * curing, …) must be cancelled for this mob. Runs track their mobs by UUID, and conversion
     * replaces the entity: the tracked UUID vanishes (falsely counting a kill) and an untracked,
     * unscaled copy is left behind that room resets never discard. Driven by
     * {@code MobMixin#convertTo} on both loaders.
     */
    public static boolean blockMobConversion(Mob mob) {
        return mob.getTags().contains(EntityEquipmentHelper.RUN_MOB_TAG);
    }

    /**
     * Whether explosion damage to {@code target} must be suppressed because the explosion's
     * (indirect) source is an ally on a no-friendly-fire team — the explosion counterpart of
     * {@code ProjectileMixin}'s skeleton-arrow check, so a run creeper never blows up its wave
     * mates. Driven by {@code ExplosionDamageCalculatorMixin} on both loaders.
     */
    public static boolean suppressExplosionFriendlyFire(Explosion explosion, Entity target) {
        LivingEntity source = explosion.getIndirectSourceEntity();
        if (source == null || source == target || !source.isAlliedTo(target)) {
            return false;
        }
        return source.getTeam() instanceof PlayerTeam team && !team.isAllowFriendlyFire();
    }

    /**
     * Whether {@code explosion}'s block destruction must be suppressed because a run-spawned mob
     * caused it (creeper, ghast fireball, wither skull, …): dungeon and arena builds must survive
     * their own encounters. Filtering at shouldBlockExplode keeps the server's to-blow list empty,
     * so clients never predict-destroy blocks either. Driven by {@code EntityMixin}.
     */
    public static boolean suppressExplosionBlockDamage(Explosion explosion) {
        LivingEntity source = explosion.getIndirectSourceEntity();
        return source != null && source.getTags().contains(EntityEquipmentHelper.RUN_MOB_TAG);
    }

    /**
     * Whether this mob's block-griefing AI (enderman block take/place) must be disabled because
     * the mob belongs to a run. Driven by the {@code Enderman*BlockGoalMixin}s.
     */
    public static boolean suppressBlockGriefing(Mob mob) {
        return mob.getTags().contains(EntityEquipmentHelper.RUN_MOB_TAG);
    }

    private static void handleDungeonPlayerDown(ServerPlayer player, DungeonRun run) {
        if (!(player.level() instanceof ServerLevel sl)) {
            return;
        }
        // The controller may live in a different dimension than the player's run; scan all controllers.
        net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity controller =
            ArenasLdMod.DUNGEON_MANAGER.findControllerForRun(sl.getServer(), run);
        if (controller == null) {
            return;
        }
        net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle.handlePlayerDown(sl, controller, run, player);
    }
}
