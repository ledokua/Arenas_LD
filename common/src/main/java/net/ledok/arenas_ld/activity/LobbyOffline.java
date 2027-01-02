package net.ledok.arenas_ld.activity;

import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Who stays in a lobby and who owns it when members leave or stay offline: one rule for dungeons, raids and arenas. */
public final class LobbyOffline {
    private LobbyOffline() {
    }

    /** Who the lobby goes to when {@code leaving} (its owner) goes: the first member who is online, else the first. */
    public static UUID nextOwner(@Nullable MinecraftServer server, Lobby lobby, UUID leaving) {
        List<UUID> others = lobby.members().stream().filter(member -> !member.equals(leaving)).toList();
        return others.stream().filter(member -> online(server, member)).findFirst()
            .orElse(others.isEmpty() ? leaving : others.getFirst());
    }

    /**
     * {@code lobby} without the members who have been offline for {@code timeout} ticks ({@code since} keeps the tick
     * each went offline): itself when nobody goes, null when nobody is left.
     */
    public static @Nullable Lobby dropTimedOut(MinecraftServer server, Lobby lobby, Map<UUID, Long> since, long now, int timeout) {
        Lobby left = lobby;
        for (UUID member : List.copyOf(lobby.members())) {
            if (online(server, member)) {
                since.remove(member);
                continue;
            }
            if (now - since.computeIfAbsent(member, id -> now) < timeout) {
                continue;
            }
            since.remove(member);
            if (left.members().size() <= 1) {
                return null;
            }
            Lobby without = left.withMemberRemoved(member);
            left = left.isOwner(member) ? without.withOwner(nextOwner(server, left, member)) : without;
        }
        return left;
    }

    private static boolean online(@Nullable MinecraftServer server, UUID member) {
        return server != null && server.getPlayerList().getPlayer(member) != null;
    }
}
