package net.ledok.arenas_ld.client;

import net.ledok.arenas_ld.packet.DungeonFileViewPayload;
import net.ledok.arenas_ld.packet.RaidFileViewPayload;
import org.jetbrains.annotations.Nullable;

/**
 * The last file view the server sent: a dungeon file (4.55.0) or a raid file (4.57.0). The Dungeon Tool's file mode
 * draws and lists it. A new view of one kind clears the other (the tool has one selected spawner).
 */
public final class DungeonFileViewClient {
    @Nullable
    private static volatile DungeonFileViewPayload view;
    @Nullable
    private static volatile RaidFileViewPayload raidView;

    private DungeonFileViewClient() {
    }

    public static void accept(DungeonFileViewPayload payload) {
        view = payload.fileId().isEmpty() ? null : payload;
        if (view != null) {
            raidView = null;
        }
    }

    public static void acceptRaid(RaidFileViewPayload payload) {
        raidView = payload.fileId().isEmpty() ? null : payload;
        if (raidView != null) {
            view = null;
        }
    }

    /** Audit L21: on disconnect, so another server's tool doesn't draw this one's file. */
    public static void clear() {
        view = null;
        raidView = null;
    }

    @Nullable
    public static DungeonFileViewPayload view() {
        return view;
    }

    @Nullable
    public static RaidFileViewPayload raidView() {
        return raidView;
    }
}
