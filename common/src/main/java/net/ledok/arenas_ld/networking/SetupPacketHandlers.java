package net.ledok.arenas_ld.networking;

import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.dungeon.setup.BuilderSetup;
import net.ledok.arenas_ld.platform.ArenasNetwork;

/**
 * Server receivers of the room/spawner copy, paste preview, apply and undo packets, and of the bulk edit preview
 * and apply (4.48.0). Each one is checked for
 * permission level 2 inside {@link BuilderSetup}; pastes write only loaded blocks in the sender's dimension.
 */
final class SetupPacketHandlers {
    private SetupPacketHandlers() {
    }

    static void register() {
        ArenasNetwork.registerServerReceiver(SetupPayloads.Copy.TYPE, (payload, context) ->
            context.execute(() -> BuilderSetup.copy(context.player(), payload.dimension(), payload.pos())));
        ArenasNetwork.registerServerReceiver(SetupPayloads.Preview.TYPE, (payload, context) ->
            context.execute(() -> BuilderSetup.preview(context.player(), payload.target(), payload.mask())));
        ArenasNetwork.registerServerReceiver(SetupPayloads.Apply.TYPE, (payload, context) ->
            context.execute(() -> BuilderSetup.apply(context.player(), payload.token())));
        ArenasNetwork.registerServerReceiver(SetupPayloads.Undo.TYPE, (payload, context) ->
            context.execute(() -> BuilderSetup.undo(context.player())));
        ArenasNetwork.registerServerReceiver(SetupPayloads.BulkPreview.TYPE, (payload, context) ->
            context.execute(() -> net.ledok.arenas_ld.dungeon.setup.BulkEdit.preview(context.player(), payload.dbsPos(),
                payload.rooms(), payload.op())));
        ArenasNetwork.registerServerReceiver(SetupPayloads.BulkApply.TYPE, (payload, context) ->
            context.execute(() -> net.ledok.arenas_ld.dungeon.setup.BulkEdit.apply(context.player(), payload.token())));
    }
}
