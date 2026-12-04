package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * Keeps the saved {@code State} tag of a block entity whose save failed to parse, and writes its settings back
 * unchanged.
 *
 * <p>Controllers and spawners save everything into one {@code State} compound, parsed by one codec. One bad element
 * (a removed registry id, a field a newer version wrote wrongly) fails the whole parse: the block entity keeps its
 * defaults or only the part that decoded, and the next save used to write that over the good data, so one corrupt
 * entry could empty a controller for good. With this the original tag goes back to disk until someone deals with it:
 * once the cause is fixed (a missing mod is back, a bug is fixed) the next restart loads everything again. The price:
 * changes made while the data is kept are not saved; {@code /arenasld instance check} says so, and
 * {@code /arenasld instance accept_loaded} (or an activity restore) drops the kept tag.
 *
 * <p>Only settings stay frozen. The same State also holds live run data (active runs and their return points, lobbies,
 * invites, cooldowns, leaderboards, a room's progress), and the part of a failed parse that did decode is applied, so
 * runs go on in memory. Writing all of that back frozen would bring a finished run (and its days-old return points)
 * back at every restart, and lose every run started since. So holders pass their freshly encoded State and the names
 * of those runtime keys ({@link #writeTo(CompoundTag, String, Optional, Collection, BiConsumer)}): they are taken from
 * memory, everything else from the kept tag. When nothing decoded at all the kept tag goes back whole, since then
 * nothing from it is running either.
 *
 * <p>Transient: nothing about it is saved besides the original tag itself, so the save format doesn't change.
 */
public final class BrokenSave {
    /** Longest codec error kept for the check line; a list of bad entries can produce kilobytes of it. */
    private static final int MAX_ERROR_CHARS = 300;

    private @Nullable Tag raw;
    private String error = "";
    /** True once the partial result of the failed parse was applied, so the in-memory runtime state is the real one. */
    private boolean applied;

    /** Block entities that keep their failed save; the instance check and {@code accept_loaded} go through this. */
    public interface Holder {
        BrokenSave brokenSave();
    }

    /**
     * Remembers {@code raw} (copied) after {@code be}'s parse of it failed with {@code error}; logs it as an ERROR.
     * Server side only: the client copy loads the update tag ({@link ControllerSyncTag}) and never saves, so it keeps
     * nothing.
     */
    public void keep(BlockEntity be, @Nullable Tag raw, String error) {
        if (raw == null || (be.getLevel() != null && be.getLevel().isClientSide())) {
            return;
        }
        this.raw = raw.copy();
        this.applied = false;
        this.error = error.length() > MAX_ERROR_CHARS ? error.substring(0, MAX_ERROR_CHARS) + "…" : error;
        ArenasLdMod.LOGGER.error("[Arenas] The save of {} at {} failed to load; its original settings are kept and"
            + " written back unchanged (live run data is still saved) until the cause is fixed or an admin runs /arenasld instance accept_loaded. Error: {}",
            be.getClass().getSimpleName(), be.getBlockPos().toShortString(), error);
    }

    public void clear() {
        raw = null;
        error = "";
        applied = false;
    }

    /**
     * Notes that the part of the failed parse that decoded was applied (call it from the load's {@code ifPresent}).
     * From then on the runtime keys are saved from memory; see the class comment.
     */
    public void markApplied() {
        if (raw != null) {
            applied = true;
        }
    }

    public boolean has() {
        return raw != null;
    }

    /** The (shortened) codec error of the failed parse; empty when nothing is kept. */
    public String error() {
        return error;
    }

    /**
     * Writes the kept tag under {@code key} and returns true, or returns false when nothing is kept (the caller then
     * saves its in-memory state as usual). Writes a copy, so nothing done to the written tag reaches the kept
     * original.
     */
    public boolean writeTo(CompoundTag nbt, String key) {
        if (raw == null) {
            return false;
        }
        nbt.put(key, raw.copy());
        return true;
    }

    /**
     * Like {@link #writeTo(CompoundTag, String)}, but the {@code liveKeys} of the written tag come from {@code fresh}
     * (the State encoded from memory) instead of the kept original: a key {@code fresh} lacks is removed. {@code
     * mergeExtra}, when given, then gets the written copy and {@code fresh} for runtime parts mixed into settings
     * entries (an instance's status). Only once the partial result was applied ({@link #markApplied}); before that,
     * or when either tag isn't a compound, the kept tag goes back whole. Returns false when nothing is kept.
     */
    public boolean writeTo(CompoundTag nbt, String key, Optional<Tag> fresh, Collection<String> liveKeys,
                           @Nullable BiConsumer<CompoundTag, CompoundTag> mergeExtra) {
        if (raw == null) {
            return false;
        }
        if (!applied || !(raw instanceof CompoundTag kept) || fresh.isEmpty()
            || !(fresh.get() instanceof CompoundTag freshTag)) {
            nbt.put(key, raw.copy());
            return true;
        }
        CompoundTag merged = kept.copy();
        for (String live : liveKeys) {
            Tag value = freshTag.get(live);
            if (value != null) {
                merged.put(live, value.copy());
            } else {
                merged.remove(live);
            }
        }
        if (mergeExtra != null) {
            mergeExtra.accept(merged, freshTag);
        }
        nbt.put(key, merged);
        return true;
    }

    /**
     * A {@code mergeExtra} for a settings list whose entries also carry runtime fields (raid and arena instances keep
     * their status and cooldown inside the instance entry). Each entry of the kept list under {@code listKey} that has
     * a twin in the fresh list (same {@code matchKeys} values) takes the twin's {@code liveFields}; an entry with no
     * twin (it didn't decode, or was unlinked since) gets {@code unmatched} instead, so it doesn't come back RUNNING
     * for a run that isn't saved.
     */
    public static BiConsumer<CompoundTag, CompoundTag> liveListFields(String listKey, Collection<String> matchKeys,
                                                                      Collection<String> liveFields,
                                                                      java.util.Map<String, Tag> unmatched) {
        return (merged, fresh) -> {
            if (!(merged.get(listKey) instanceof net.minecraft.nbt.ListTag keptList)
                || !(fresh.get(listKey) instanceof net.minecraft.nbt.ListTag freshList)) {
                return;
            }
            for (Tag keptEntry : keptList) {
                if (!(keptEntry instanceof CompoundTag kept)) {
                    continue;
                }
                CompoundTag twin = null;
                for (Tag freshEntry : freshList) {
                    if (freshEntry instanceof CompoundTag candidate && matchKeys.stream()
                        .allMatch(k -> kept.get(k) != null && kept.get(k).equals(candidate.get(k)))) {
                        twin = candidate;
                        break;
                    }
                }
                for (String field : liveFields) {
                    Tag value = twin != null ? twin.get(field) : unmatched.get(field);
                    if (value != null) {
                        kept.put(field, value.copy());
                    } else {
                        kept.remove(field);
                    }
                }
            }
        };
    }
}
