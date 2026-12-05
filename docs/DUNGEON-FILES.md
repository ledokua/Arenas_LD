# Dungeon files

A dungeon described by one JSON file instead of placed Room Controller and Mob Spawner blocks
(docs/PLAN-dungeon-files.md). Status by Arenas_LD version:

| Version | What works |
|---|---|
| 4.52.0 | Files load and `/arenasld dungeon check` validates them. |
| 4.53.0 | Runs use a file once it's linked to the boss spawners (`/arenasld dungeon link`). |

## Where files live

| Place | Id | Notes |
|---|---|---|
| `data/<namespace>/arenas_ld/dungeons/<name>.json` in a datapack | `<namespace>:<name>` | The real one, kept in git. |
| `config/arenas_ld/dungeons/<namespace>/<name>.json` on the server | `<namespace>:<name>` | A working copy; it wins over the datapack file with the same id. The Dungeon Tool (phase 5) edits these. Move a finished copy into the datapack and delete it here. |

Both load on every `/reload`. A file that doesn't parse is still listed, with its error.

## Format

The JSON schema is [`dungeon-file.schema.json`](dungeon-file.schema.json). Every position is `[x, y, z]`
**relative to the dungeon's boss spawner** (the anchor), so one file serves every instance (copy) of the building.
Field names are the ones the Room Controller and Mob Spawner already save, so a block dungeon converts to a file
without renaming anything.

```json
{
  "activity": "falleneden:amber_quarry",
  "startRoom": "hall",
  "finalRoom": "throne",
  "rooms": {
    "hall": {
      "name": "Entrance hall",
      "box": [[-20, 0, -10], [-5, 8, 10]],
      "doors": [[-21, 1, 0], [-5, 1, 0]],
      "respawns": [[-18, 1, 0]],
      "objective": { "type": "kill_all" },
      "reward": { "lootTableId": "falleneden:rooms/small" },
      "spawns": [
        { "at": [-12, 0, 3], "mobId": "minecraft:zombie", "spawnCount": 3 },
        { "at": [-12, 0, -3], "mobId": "minecraft:skeleton", "wave": 2, "spawnOffsets": [[0, 1, 0], [2, 1, 0]] }
      ]
    },
    "throne": {
      "name": "Throne",
      "box": [[-4, 0, -10], [20, 12, 10]],
      "doors": [[-5, 1, 0]],
      "respawns": [[-2, 1, 0]],
      "objective": { "type": "kill_boss", "autoStart": true },
      "spawns": [{ "at": [10, 0, 0], "mobId": "mobs_ld:nameless_king", "boss": true }]
    }
  }
}
```

- **Rooms** are keyed by a short id (`"hall"`). `name` is what players see.
- **`box`**: two corner blocks of the room (inclusive). Optional, but the checks (spawns and respawns outside the
  room, overlapping rooms) and the Dungeon Tool use it.
- **`doors`**: any one phase block of each doorway; the doorway is the whole connected group of phase blocks, as
  today. Two rooms listing the same doorway (even different blocks of it) are connected. A doorway only one room
  lists is a boundary door: the start room needs one (the way in).
- **`respawns`**: entry and respawn points; the nearest one is used.
- **`objective`** and **`reward`**: as on the Room Controller screen; see the schema for every field. `protectOffset`
  and the zone corners are relative to the anchor.
- **`spawns`**: one entry per mob spawner. `at` is the spawner's position; mobs appear 1 block above it, or at
  `spawnOffsets` (relative to `at`), `spawnCount` mobs per wave. `boss: true` marks the boss (when every boss of a
  wave dies, the wave's adds go too).
- The door blocks stay in the world: place the phase blocks in the building.

## Using a file

A file does nothing until it's linked to the dungeon's boss spawners:

| Command | What it does |
|---|---|
| `/arenasld dungeon link <id>` | Links every instance of the file's `activity` (loads them). |
| `/arenasld dungeon link <id> <x y z>` | Links the boss spawner at x y z (for a file without `activity`). |
| `/arenasld dungeon unlink <x y z>` | That instance uses its linked Room Controllers again. |
| `/arenasld dungeon unlink all <activity>` | Every instance of the activity does. |

Linking is refused while a run is in the instance. The link is saved on the boss spawner, so a pasted copy keeps it.

In a linked instance:

- Runs take every room from the file; Room Controller and Mob Spawner blocks linked to the boss spawner are ignored
  (they can stay until you're sure).
- File dungeons always use the door graph: the start room's way in opens armed, crossing a door locks the party
  in, a cleared room opens its doors, the final room's clear wins. `autoStart` works as on the Room Controller.
- A spawn spawns like a Mob Spawner block standing at `at`. `boss: true` mobs count as bosses (KILL_BOSS, the HUD's
  boss bar, run stats) and ignore `maxAliveMobs`.
- After `/reload`, a changed file is used from the next run; a run in progress keeps the rooms it started with.
  Don't rename rooms or move their respawns or box while a run is in them.
- If the linked file isn't loaded (missing, or it doesn't parse), the run doesn't start and says why.
  `/arenasld instance check` on a linked instance runs the file's world checks.

## Checking a file

`/arenasld dungeon list` lists the loaded files and where each came from.

`/arenasld dungeon check <id>` checks the file, then every **loaded** instance of its `activity` (an instance that
isn't loaded is noted and skipped; the check never loads chunks). One line per finding:

- `✖` errors: the run would break (unknown mob or loot table, missing start or final room, a door that isn't a phase
  block, a room that can't be reached, a PROTECT room with no position, …).
- `⚠` warnings: likely mistakes (no box, a spawn outside its room's box or inside a block, overlapping boxes, no
  respawn point, …).
- `·` notes: what wasn't checked and why.

The last line is JSON for agents:

```json
{"id":"falleneden:amber_quarry","where":"data/falleneden/arenas_ld/dungeons/amber_quarry.json","ok":false,
 "errors":1,"warnings":2,"issues":[{"severity":"error","code":"unknown_mob","args":["hall","#2 (minecraft:skeletn)",
 "minecraft:skeletn"],"text":"Room hall: spawn #2 (minecraft:skeletn) has an unknown mob minecraft:skeletn"}]}
```

`code` is stable, and `args` are its values in order. The codes are in `DungeonFileCheck.java`. The check also
warns (`instance_not_linked`) about instances that don't run the file yet.
