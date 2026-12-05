# Plan: dungeons defined by files

Status: approved by LeDok 2026-12-05 (tool edits a config copy). Phase 1 = 4.51.0, phase 2 = 4.52.0, phase 3 = 4.53.0, phase 4 = 4.54.0, phase 5 = 4.55.0 (built).

## Goal

A dungeon is one small JSON file in a datapack instead of dozens of placed blocks. Builders and AI agents create,
edit, diff and check dungeons as text; one file serves every copy of the building.

LeDok's decisions (2026-12-05):

| Question | Decision |
|---|---|
| Where files live | Datapack: `data/<namespace>/arenas_ld/dungeons/<name>.json`, applied by `/reload` |
| What stays a block | The dungeon controller (lobby), the boss spawner (the anchor), and the phase-block doors |
| Old dungeons | `/arenasld dungeon export` writes the file from a block-built dungeon; both kinds work side by side |
| Scope | Dungeons first, end to end; raids later on the same format |
| Tool edits | The Dungeon Tool edits a copy in `config/arenas_ld/dungeons/`; LeDok moves it into the datapack with git |

Room controller blocks and mob spawner blocks go away for file dungeons. Their settings move into the file.

## The file

Built in phase 2; the format reference is [DUNGEON-FILES.md](DUNGEON-FILES.md) and the schema
[dungeon-file.schema.json](dungeon-file.schema.json). In short: `activity`, `startRoom`, `finalRoom`, and `rooms` by
key, each with `name`, `box`, `doors`, `respawns`, `objective`, `reward` and `spawns`. Every position is relative to
the boss spawner. Field names are the block codecs' own (camelCase), so export and import round-trip. A boss is a
spawn with `"boss": true` (there is no separate top-level boss entry).

## How it runs

The run engine stays; only the source of rooms changes.

1. **Room state out of the block.** The wave machine (alive mobs, current wave, timers, protect target, zone
   progress) moves from `RoomControllerBlockEntity` into a plain `RoomState` class. The block entity keeps a
   `RoomState` and delegates, so block dungeons work exactly as before. This is the biggest step (21 files
   touch room and spawner blocks), and it lands first, on its own, with every existing game test passing.
2. **A room source.** `RoomSource` gives the run its rooms: block-built (from the boss spawner's links, as today) or
   file-built (from the JSON plus the boss spawner's position). The lifecycle and room graph ask the source and
   never `instanceof` a room block again.
3. **File spawns.** A file spawn spawns through the same code as a mob spawner block (`EntityDefinition`), at its
   position plus the anchor.
4. **The link.** The boss spawner gets one new field: the dungeon file id. Set → file dungeon; empty → block dungeon.

## Tools

- **`/arenasld dungeon export <activity> [instance] [id] [replace]`** writes the working copy
  `config/arenas_ld/dungeons/<namespace>/<path>.json` from a placed block dungeon (the convert step; built 4.54.0 —
  straight into the working-copy folder instead of a separate `exports/`, so export → check → link needs no file
  move, and it never overwrites without `replace`). Room boxes can't be guessed; export fills them from the furthest spawn, door
  and respawn of each room plus a margin, and marks them `"boxGuessed": true` for a builder to check.
- **`/arenasld dungeon check <id>`** validates a file against every instance: unknown mobs and loot tables, spawns
  or respawns outside their room box, doors that aren't phase blocks, rooms not reachable from the start, a missing
  final room, overlapping boxes. Output is plain text plus one JSON line, so an agent can read it.
- **The Dungeon Tool** gets a file mode: it shows room boxes, spawns, doors and respawns in the world from the
  file. Clicking adds or moves a spawn, door or respawn, and drag sets a box corner. It writes the change to the config copy
  (`config/arenas_ld/dungeons/`, ops only) and reloads that one dungeon. That covers your "make a room, then put mob
  spawns in it with the tool".
- **Agent docs:** `docs/DUNGEON-FILES.md` covers the format, the schema, check output, and a worked example.

## Phases

| # | What | Ships as |
|---|---|---|
| 1 | `RoomState` extracted; block dungeons unchanged (all game tests pass) | 4.51.0, no visible change |
| 2 | File format, codecs, datapack loader, schema, `dungeon check` | 4.52.0 |
| 3 | `RoomSource`; file dungeons run (spawns, doors, objectives, rewards, auto start) | 4.53.0 |
| 4 | `dungeon export` (convert) and agent docs | 4.54.0 |
| 5 | Dungeon Tool file mode (draw + edit in world) | 4.55.0 |
| 6 | Raids on the same format | later, own plan |

Each phase goes to TEST on its own. Convert the 3 linear templates after phase 4 and compare runs.

## Open points for LeDok

- ~~Tool writes~~ Decided: the tool edits a copy in `config/arenas_ld/dungeons/<name>.json` (a config copy wins over
  the datapack file of the same id until removed), and LeDok moves it into the datapack with git.
- **Instance copies:** with files, a copy only needs the building plus the boss spawner, door blocks and controller
  link. The existing copy/paste tooling would still copy room and spawner blocks for block dungeons.

## Later (not in this plan)

- Room boxes could replace door-touch entry detection (a room starts when enough players stand inside its box);
  see `docs/room-presence-gating-v1.md`.
