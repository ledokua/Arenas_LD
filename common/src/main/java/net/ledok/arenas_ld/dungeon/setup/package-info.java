/**
 * Room and spawner copy/paste with undo (4.48.0): server-side snapshots of a room's or spawner's setup, a
 * per-builder clipboard, previewed pastes held under a token, and a per-builder undo stack. Runtime state (alive mobs,
 * waves, activation, timers) is never captured or written; door links, the boss spawner's room list and the
 * Start/Final markers (topology) are never pasted.
 */
package net.ledok.arenas_ld.dungeon.setup;
