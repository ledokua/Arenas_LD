package net.ledok.arenas_ld.client;

import net.ledok.arenas_ld.activity.ActivityHost;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.packet.XpWindowPayload;
import net.ledok.arenas_ld.rewards.RewardMath;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/** The viewer's XP level window per controller and tier ({@link XpWindowPayload}), for the lobby's difficulty card. */
public final class XpWindowClient {
    private static final Map<BlockPos, XpWindowPayload> BY_CONTROLLER = new HashMap<>();

    private XpWindowClient() {
    }

    public static void onPayload(XpWindowPayload payload) {
        if (payload.above().isEmpty()) {
            BY_CONTROLLER.remove(payload.controller());
        } else {
            BY_CONTROLLER.put(payload.controller().immutable(), payload);
        }
    }

    public static void clear() {
        BY_CONTROLLER.clear();
    }

    /** "Your level is 7 above this tier: XP ×0.25", or null when the tier pays full XP (or nothing is known). */
    @Nullable
    public static Component note(@Nullable BlockPos controller, DifficultyTier tier) {
        XpWindowPayload payload = controller == null ? null : BY_CONTROLLER.get(controller);
        String id = ActivityHost.difficultyId(tier);
        if (payload == null || !payload.above().containsKey(id)) {
            return null;
        }
        double share = payload.share().getOrDefault(id, 1.0);
        if (share <= 0) {
            // 4.49.2: no XP, so "to XP" conversions are off (the server's fallback text for older lang files).
            return Component.translatableWithFallback("gui.arenas_ld.lobby.xp_window_none",
                "Your level is " + payload.above().get(id) + " above this tier: no XP, so loot and currency are not converted",
                payload.above().get(id));
        }
        return Component.translatable("gui.arenas_ld.lobby.xp_window", payload.above().get(id), RewardMath.number(share));
    }
}
