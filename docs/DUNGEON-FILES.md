# Dungeon files

A dungeon described by one JSON file instead of placed Room Controller and Mob Spawner blocks
(docs/PLAN-dungeon-files.md). Status by Arenas_LD version:

| Version | What works |
|---|---|
| 4.52.0 | Files load and `/arenasld dungeon check` validates them. |
| 4.53.0 | Runs use a file once it's linked to the boss spawners (`/arenasld dungeon link`). |
| 4.54.0 | `/arenasld dungeon export` writes the file from a block-built dungeon. |
| 4.55.0 | The Dungeon Tool edits files in the world; `/arenasld dungeon new` and `edit`. |
| 4.56.0 | Raid files: load, check, link, run, export ([Raid files](#raid-files) below). |
| 4.57.0 | The Dungeon Tool edits raid files in the world. |
| 4.59.0 | `startButton`: the run starts with a START button instead of the walk-in lock-in. |
| 4.60.0 | Raid files' `startButton`: the boss spawns when a party member presses START. |
| 4.63.0 | `"progression": "proximity"`: no doors; encounters spawn when the party walks into their triggers ([Proximity progression](#proximity-progression-4630)); `testNoPayout`. |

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

## Converting a block dungeon

`/arenasld dungeon export <activity> [instance] [id] [replace]` reads one instance of a block-built dungeon (instance
1 unless given) and writes `config/arenas_ld/dungeons/<namespace>/<path>.json`; the id is the activity id unless given.
The file loads at once (no `/reload`) and is checked right away. It never overwrites an existing file unless the
command ends with `replace`.

What it does:

- Every Room Controller linked to the boss spawner becomes a room, keyed by its name (`"Entrance Hall"` →
  `entrance_hall`), else `room1`, `room2`, … in link order. The Start and Final markers become `startRoom` /
  `finalRoom`. A linear dungeon (no markers) starts at its first room and wins at its last; since file dungeons follow
  doorways, each room then needs a doorway it shares with the next.
- Each room's linked Mob Spawners become its `spawns`, in link order (waves, counts, offsets, attributes, equipment,
  extra data, names and minion scaling carried over). The boss spawner, where a room links it, becomes a `"boss": true`
  spawn of one mob at its first offset.
- Doors, respawn points, the PROTECT position and the zone corners become offsets from the boss spawner.
- Room Controllers have no box, so each room gets a guessed one around its respawns, mobs, protect target and zone
  (1 block out, 3 up), with `"boxGuessed": true`. Look at it in the world (phase 5's tool draws it), fix it, and
  remove the flag.
- Broken links (a room or spawner link with no block) are skipped and listed.

The blocks stay as they were. Nothing runs the file until it's linked.

### Converting with an agent

1. `/arenasld dungeon export <activity>`: read the notes and the check that follows (the last line is JSON).
2. Fix what the check reports in `config/arenas_ld/dungeons/<namespace>/<path>.json`, `/reload`,
   `/arenasld dungeon check <id>` until it has no errors. `instance_not_linked` warnings are expected until step 3.
3. `/arenasld dungeon link <id>`, then play a run on a test server. `/arenasld dungeon unlink all <activity>` goes
   back to the blocks.
4. When it plays right, move the file into the datapack (`data/<namespace>/arenas_ld/dungeons/<path>.json`, in git)
   and delete the config copy.

## Building and editing in the world

**A new dungeon from a file:** place the boss spawner (and the dungeon controller, linked to it as an instance, as
for any dungeon), then `/arenasld dungeon new <id> <x y z of the boss spawner>`. That writes an empty working copy,
links the spawner to it, and takes the activity when one controller lists the spawner. The door phase blocks are
placed as usual.

**The Dungeon Tool's "Dungeon file" mode** (operators):

1. Pick the mode (right-click the air → **Dungeon file**) and click the boss spawner. The tool draws the file in the
   world: room boxes (lime, the start room azure, the final room rose), doorways (violet), respawn points (cyan), spawn
   blocks (green), where mobs stand (yellow; bosses red). The picked room is bright, the others dimmed.
2. Right-click the air again: pick what clicks do (**Box A**, **Box B**, **Door**, **Respawn**, **Spawn**) and the
   room, or **+ New room**.
3. Click blocks:
   - **Box A / Box B**: that block is a corner of the room's box (and the box is no longer a guess).
   - **Door**: any phase block of a doorway adds it (saved as its lowest block); clicking it again removes it.
   - **Respawn**: players stand on top of the clicked block; again removes it.
   - **Spawn**: the clicked block is a spawn (mobs appear on top of it), copying the room's last spawn (mob, count,
     wave), or a zombie; clicking it again removes it. Change it with `/arenasld dungeon edit`.

Every click writes the working copy and loads it at once. Runs already going keep the rooms they started with.

**`/arenasld dungeon edit <id> …`** changes what clicks don't:

| Command | Does |
|---|---|
| `room add <key> [name]`, `room remove <room>`, `room name <room> <name>` | Rooms |
| `start <room>`, `final <room>` | The start and final rooms |
| `autostart <room> true\|false` | Auto start |
| `spawn <room> <n> mob <id>` / `count <n>` / `wave <n>` / `boss true\|false` / `remove` | Spawn number n (as the tool says when it adds one) |

Anything else (objectives, rewards, attributes, equipment, offsets) is edited in the JSON, then `/reload`.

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
- File dungeons use the door graph unless the file says `"progression": "proximity"` (below): the start room's way
  in opens armed, crossing a door locks the party in, a cleared room opens its doors, the final room's clear wins.
  `autoStart` works as on the Room Controller.
- A spawn spawns like a Mob Spawner block standing at `at`. `boss: true` mobs count as bosses (KILL_BOSS, the HUD's
  boss bar, run stats) and ignore `maxAliveMobs`.
- After `/reload`, a changed file is used from the next run; a run in progress keeps the rooms it started with.
  Don't rename rooms or move their respawns or box while a run is in them.
- **START button** (4.59.0): with `"startButton": true` at the top of the file (`/arenasld dungeon edit <id>
  startbutton true`), the start room's way in stays closed when the run starts and every party member sees a START
  button (Eden_LD's click layer; otherwise a clickable [START] chat line, `/arenasld start`). Any member presses it:
  3 s "Get ready" with the spawn markers, then the way in opens fully and the first wave comes. No teleport inside the
  dungeon, no lock-in. Later rooms keep their door or `autoStart`.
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

## Proximity progression (4.63.0)

For a building without doorways (an open map, a ruin, caves): no doors, no lock-in, no room-entry teleport. The
rooms the party fights in are **encounters**, fought in the file's order; the next one spawns when a party member
walks into one of its **trigger** boxes. Every other room is a transit area: it never spawns, clears or pays.

```json
{
  "activity": "falleneden:old_fort",
  "progression": "proximity",
  "startRoom": "entrance",
  "finalRoom": "boss",
  "encounters": ["yard", "hall", "boss"],
  "proximity": { "warningTicks": 60, "checkInterval": 5, "minPlayers": 1 },
  "rooms": {
    "entrance": { "name": "Entrance", "respawns": [[0, 1, -40]] },
    "yard": {
      "name": "Yard",
      "box": [[-20, 0, -30], [0, 10, -10]],
      "triggers": [ [[-18, 1, -28], [-2, 4, -12]], [[-25, 1, -20], [-21, 3, -18]] ],
      "respawns": [[-10, 1, -12]],
      "spawns": [
        { "at": [-12, 0, -20], "mobId": "minecraft:zombie", "spawnCount": 2,
          "spawnOffsets": [[0, 1, 0], [2, 1, 0]], "alternatives": [[0, 1, 4], [3, 1, 4]] }
      ]
    },
    "hall": { "name": "Hall", "triggers": [ [[5, 1, -8], [15, 4, 2]] ], "respawns": [[6, 1, -6]],
              "spawns": [{ "at": [10, 0, -2], "mobId": "minecraft:skeleton", "spawnCount": 3 }] },
    "boss": {
      "name": "Boss",
      "triggers": [ [[20, 1, -5], [34, 8, 9]] ],
      "respawns": [[21, 1, 2]],
      "objective": { "type": "kill_boss" },
      "spawns": [{ "at": [28, 0, 2], "mobId": "minecraft:ravager", "boss": true }]
    }
  }
}
```

| Field | Where | What |
|---|---|---|
| `progression` | top | `"doors"` (the default, left out of the file) or `"proximity"`. |
| `encounters` | top | The encounter rooms in the order they are fought; the last is `finalRoom`. The start room is the entrance, not an encounter, and needs no spawns. Required for proximity. |
| `proximity` | top | The activation policy, every field optional: `warningTicks` (60: the warning before the spawn), `checkInterval` (5: ticks between presence checks), `minPlayers` (1: eligible players inside needed; 4.63.8: never more than the players still standing), `retryTicks` (40: the wait after a blocked spawn), `maxRetries` (5: blocked spawns in a row before the run ends). |
| `triggers` | room | Boxes, two corner blocks each (inclusive, either order, relative to the anchor), tested against a player's **feet** block. Required for every encounter, at most 128 blocks a side, and two encounters' triggers may not overlap. |
| `alternatives` | spawn | Backup mob spots, relative to `at`: used when a mob's own spot is blocked. Each alternative takes one mob. |
| `testNoPayout` | top | `true`: a test run that pays nothing (see below). Works for doors files too. |

How a run plays:

- **Start**: the party arrives at the instance entrance as usual (`startButton` works: the press only lets the
  encounters start). Nothing spawns at the start or when chunks load.
- **Presence**: every `checkInterval` ticks the current encounter's triggers are tested against the run's eligible
  players (active participants: online, alive, not spectators, not downed or gone, in the dungeon's world). Only the
  current encounter is tested: a scout standing in a later encounter's trigger starts nothing.
- **Warning**: `minPlayers` inside start the warning: the spawn markers for `warningTicks`, "Get ready" for the players
  inside, and the HUD line. Nobody eligible left inside cancels it (a later entry gets a fresh warning). Presence is
  checked again on the spawn tick.
- **Spawn**: the whole pack at once. Each mob needs a free spot first: its own spot (as a Mob Spawner places it) or an
  alternative, with its chunk and entities loaded, a floor under it (unless it flies or has no gravity), room for its
  body and no player in it. If any mob has no free spot, nothing spawns, the party is told which spot is blocked, and
  a fresh warning may start after `retryTicks`; after `maxRetries` blocked spawns in a row the run ends without a win.
  The mobs are the run's like any room's (persistent, scaled, the boss's summons adopted). One encounter is active at
  a time.
- **Retreat**: the pack stays and is never refilled, healed or moved; nothing more is paid for it.
- **Clear**: the encounter's room reward is paid, and the next encounter is current. Downed players come back at the
  last cleared encounter's respawn point, else at the start room's.
- **Win**: only the recorded death of the final encounter's boss (the one `"boss": true` spawn there). A boss that
  disappears without dying (discarded, unloaded, moved away) ends the run without a win; a cleared encounter is never
  played again and no second boss spawns.
- **Restart**: the run saves its encounter by room key, its state and the pack's UUIDs. A warning becomes dormant
  again (a fresh warning is needed); an active pack is matched with its saved mobs once their entities load.
- **HUD**: every participant sees "Find: …", "Warning: … in N s", "Blocked: …" or "Fight: … • Enemies left: N" (and the
  boss bar in the final encounter) without being pulled anywhere.
- **Log**: one `[proximity]` line per change (run id, anchor, tick, encounter, transition, reason, eligible players
  inside, spawn outcome, live mobs, summons).

The file check (and the run start, which refuses a file with errors) adds these codes: errors
`proximity_no_encounters`, `encounter_unknown_room`, `encounter_duplicate`, `encounter_is_start`, `final_not_last`,
`encounter_no_triggers`, `encounter_no_spawns`, `trigger_too_big`, `triggers_overlap`, `final_boss_count`,
`boss_outside_final`, `doors_in_proximity`, `proximity_waves` (an encounter is one wave), `proximity_objective`
(`kill_all` or `kill_boss` only); warnings `transit_spawns`, `transit_reward`, `triggers_unused`, `autostart_ignored`,
`alternative_in_block` (world check), and for doors files `encounters_ignored`, `triggers_ignored`,
`alternatives_ignored`. A proximity file skips the door checks (`no_doors`, `start_no_entrance`, `not_connected`,
`door_not_phase_block`, `unreachable`).

Commands:

| Command | What it does |
|---|---|
| `/arenasld dungeon edit <id> progression doors\|proximity` | Switches the mode (proximity is refused while a room lists doors). |
| `/arenasld dungeon edit <id> encounters <room> <room> …` | Sets the encounter order. |
| `/arenasld dungeon edit <id> testnopayout true\|false` | Test runs pay nothing, or pay again. |
| `/arenasld dungeon proximity <x y z>` | Staff: the proximity run at that boss spawner: its encounter and state, who stands in its triggers, its live mobs with positions, HP and summons; then one JSON line. |

Triggers and alternatives are edited in the JSON (then `/reload`); the Dungeon Tool's box, respawn and spawn actions
work as for any file, and its door action is refused for a proximity file.

**`testNoPayout`**: the run pays nothing: no completion payout (currency, XP, loot, commands), no room rewards, no
leaderboard entry, no run hooks (`ArenasApi` run listeners), no run record or player run stats; the encounters' mobs
drop no loot or experience. The instance cooldown still applies. The win logs one line,
`[proximity] WIN (testNoPayout, nothing paid) …`, and tells the party.

## Raid files

A raid's boss and positions in one small file (docs/PLAN-raid-files.md). Raids keep their own run code (boss
tracking, split bosses, per-player regen and HP scale, the respawn clock); only the setup moves into the file.
Tiers and the other controller settings stay on the Raid Controller (presets and snapshots already move them as JSON).

| Place | Id |
|---|---|
| `data/<namespace>/arenas_ld/raids/<name>.json` in a datapack | `<namespace>:<name>` |
| `config/arenas_ld/raids/<namespace>/<name>.json` on the server (working copy, wins) | `<namespace>:<name>` |

The schema is [`raid-file.schema.json`](raid-file.schema.json). Every position is relative to the instance's
**Raid Boss Spawner**.

```json
{
  "activity": "falleneden:raid_dragon",
  "box": [[-40, -4, -40], [40, 30, 40]],
  "entrance": [0, 1, -30],
  "respawns": [[-10, 1, -25], [10, 1, -25]],
  "boss": {
    "at": [0, 0, 0],
    "spawnOffsets": [[0, 1, 12]],
    "mobId": "mobs_ld:ember_dragon",
    "attributes": [{ "id": "minecraft:generic.max_health", "value": 1200 }],
    "nbt": "",
    "splitStrength": 100,
    "scaleMinions": true
  }
}
```

| Field | Required | Meaning |
|---|---|---|
| `activity` | no | The Raid Controller's activity id; `link` and `check` use it. |
| `entrance` | yes | Where the party lands, always in the spawner's dimension. It may be inside the arena: a raid needs no doors. |
| `respawns` | no | Respawn points; the nearest is used, else the entrance. |
| `box` | no | The arena. When set, the stray-boss sweep searches it (plus 8 blocks) instead of 96 × 64 blocks around the spawner, and the start preload loads its chunks (at most 16 chunks each way from its middle) instead of a square around the spawner. |
| `team` | no | 4.60.1: the scoreboard team the boss (and its minions) joins; blank = the default team. Export copies the spawner's. |
| `startButton` | no | 4.60.0: the party arrives without the boss; any member presses START (Eden's button, or the [START] chat line / `/arenasld start`), 3 s later the boss spawns and the raid timer starts. |
| `boss` | yes | A dungeon file spawn: it appears at `at` + 1 up, or at `at` + `spawnOffsets[0]`. `spawnCount`, `wave`, `name` and `boss` are not used. The boss's team is `team`. |

### Commands

| Command | What it does |
|---|---|
| `/arenasld raid list` | The loaded raid files. |
| `/arenasld raid check <id>` | The file, then every loaded instance of its `activity`; same output as the dungeon check (last line JSON). |
| `/arenasld raid export <activity> [instance [id [replace]]]` | Writes instance 1 (or the given one) as a working copy. No box is written. |
| `/arenasld raid new <id> [x y z]` | A new working copy; with a raid spawner's position, a copy of its setup, linked to it. |
| `/arenasld raid link <id> [x y z] [force]` | Links every instance of `activity` (or one spawner). |
| `/arenasld raid unlink <x y z>` / `unlink all <activity>` | Back to the spawner's own setup. |
| `/arenasld raid edit <id> mob <mob>` / `scaleminions <true\|false>` / `startbutton <true\|false>` / `team <name>\|clear` / `activity <id>` / `box clear` | One change to the working copy. Positions: the Dungeon Tool (below) or the JSON. |
| `/arenasld raid doors [activity] [radius]` | Lists legacy raid doors (old Linker phase blocks that watch a raid spawner): raid, instance, main block, block count, then a JSON line. Searches 6 chunks each way (at most 16), loading 2 chunks a tick (4.56.1), so the result comes after a while (28 instances at radius 6: about 2 minutes). |

**`link` refuses** while an instance's own setup differs from the file (mob, attributes, equipment, summon data,
minion scaling, team, boss spot, entrance, respawns), because linking would change that copy. `raid check` lists the
differences per instance (`instance_differs`); add `force` to link anyway. Linking is also refused while a raid runs
in the instance.

### The Dungeon Tool on a raid (4.57.0)

Take the Dungeon Tool, pick **Dungeon file** mode and click a Raid Boss Spawner that runs a raid file (one without a
file says how to make one: `/arenasld raid new <id> <x y z>` copies its own setup). The arena box (lime), entrance,
respawn points and boss spot (red) are drawn. Right-click the air and pick what clicks do:

| Action | A click on a block |
|---|---|
| Box A / Box B | Sets that corner of the arena box (the block itself). |
| Entrance | The party lands on top of the block. |
| Respawn | Adds a respawn point on top of the block, or removes it. |
| Boss | The boss appears on top of the block. |

Every click writes the working copy and loads it. The boss's mob and stats: `/arenasld raid edit` or the JSON.

### In a linked instance

- The run takes the boss, entrance and respawns from the file; the spawner's own setup is kept for unlinking. The
  spawner screen says it isn't used, and the Dungeon Tool's entrance, mob-spawn and respawn modes refuse.
- After `/reload`, a changed file is used from the next run; a run in progress keeps the file it started with (until
  a restart).
- If the linked file isn't loaded, no raid starts there (the party and `/arenasld status` see why). A raid already
  running after a restart keeps respawning players with the spawner's own positions.
- Legacy raid doors keep working.

New check codes: `boss_unknown_mob`, `boss_extra_spawns`, `entrance_outside_box`, `boss_outside_box`,
`respawn_outside_arena`, `box_too_big`, `no_arena_box`, `no_respawns_raid`, `anchor_not_raid_spawner`,
`entrance_in_block`, `boss_in_block`, `respawn_in_block_raid`, `not_a_raid`, `raid_instance_not_linked`,
`instance_differs` (`RaidFileCheck.java`, `RaidFileCommands.java`).
