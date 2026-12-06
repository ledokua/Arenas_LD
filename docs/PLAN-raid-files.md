# Plan: raids defined by files

Status: approved by LeDok 2026-12-05 (answers in [Decisions](#decisions-ledok-2026-12-05)). Phase 6 of
[PLAN-dungeon-files.md](PLAN-dungeon-files.md). Phases 1–4 built as 4.56.0 (4.56.1: `raid doors` spread over
ticks), phase 5 as 4.57.0 (Dungeon Tool).

## Goal

A raid's boss and arena layout is one small JSON file in a datapack, like a dungeon file. Builders and agents edit,
diff and check it as text, and one file serves every instance (copy) of the arena.

Code paths below are relative to `common/src/main/java/net/ledok/arenas_ld/`.

## How raids work today

### Blocks

| Block | Role | Where |
|---|---|---|
| Raid Controller | Per activity: lobbies, queue, instance pool, tiers, leaderboards, live runs | `raid/blockentity/RaidControllerBlockEntity.java` |
| Raid Boss Spawner | Per instance: the boss, its spawn spot, the entrance, respawn points | `raid/blockentity/RaidBossSpawnerBlockEntity.java` |
| Phase Block (legacy only) | Old raid doors that close while a raid runs | `block/entity/PhaseBlockEntity.java` |

A raid has no room or mob spawner blocks. The run spawns exactly one entity, the boss, and nothing else
(README.md:944). There are no waves, adds, doors or boss phases in the raid code. The run phases are
STARTING → RUNNING → CLOSING → DONE only (`raid/run/RaidPhase.java`).

### What the Raid Boss Spawner stores (per instance)

All of it is in one `State` codec (`RaidBossSpawnerBlockEntity.java:215-229`) plus one flag.

| Field | Meaning | Ref |
|---|---|---|
| `entity` (`EntityDefinition`) | mob id, attributes, equipment, `spawnOffsets`, `nbt` (extra SNBT), `splitStrength` | `:72-79`, `:223` |
| `spawnOffsets[0]` | the boss spawn spot, relative to the spawner (empty = 1 block above it) | `util/EntityEquipmentHelper.java:155-165` |
| `entranceOffset` + `entranceDim` | where the party lands, relative to the spawner | `:68-69`, `:107-113` |
| `respawnPointOffsets` | downed players return to the nearest one, else the entrance | `:70`, `raid/run/RaidRunLifecycle.java:1049-1066` |
| `groupId` | only the scoreboard team name the boss joins (default `arenas_ld`) | `:67`, `RaidRunLifecycle.java:278-285` |
| `scaleMinions` | whether the boss passes its scaling to its minions; saved outside `State` | `:50`, `:239` |

Every position is already relative to the spawner. In effect the spawner's NBT is a small per-instance raid file.
`setGroupId` (`:119`) has no caller anywhere, so `groupId` can only come from old saves.

The spawner is passive: it holds no run state (`:205-213`, `:269`).

### What the Raid Controller stores (per activity)

One `State` codec (`RaidControllerBlockEntity.java:225-263`) plus `RaidName`, `ActivityId`, breakable blocks and
run settings outside it (`:2150-2192`).

| Kind | Fields | Ref |
|---|---|---|
| Timings | respawn interval (`respawnWaveTicks`, default 1200), death penalty, disconnect grace, lobby offline timeout | `:183-202`, `:91` |
| General | max party size, invite expiry, cooldown, close timer | `:138-145` |
| Tiers | `RaidTierConfig` per tier: HP and damage multipliers, time limit, loot table, currency, skill XP, regen per player, HP scale per player, reward commands, block breaking, run level | `raid/run/RaidTierConfig.java:21-34` |
| Instances | spawner pos + dimension + status + cooldown | `:72-84`, `:204-216` |
| Live data | lobbies, queue, invites, join requests, leaderboards, pending removals, `activeRuns` | `:115-136`, `:2138-2139` |

The controller's settings are already JSON-able: `activity preset export|import` and the automatic settings
snapshots (README.md:1923-1968). Snapshots do not cover the spawner's boss setup (README.md:1966-1967).

### How a run uses the spawner

`RaidRunLifecycle.spawnerFor` (`:209-212`) is the only lookup. It is called from four places:

| Call | When | Reads |
|---|---|---|
| `startBattle` (`:219-357`) | once, at run start | entity definition, `scaleMinions` (via `RunMinions.recordScale`, `:283-284`), `groupId`, entrance |
| `respawnAtEntrance` (`:1049-1087`) | every respawn | entrance, respawn offsets |
| `holdChunks` (`:1198-1212`) | start, after a restart, when the boss changes chunk | entrance |
| `preloadChunks` (`:1217-1226`) | while the party waits to start | entrance |

Plus `launchRaidOnInstance` refuses when the spawner block is missing (`RaidControllerBlockEntity.java:1912-1918`).

### How run state is saved

`RaidRun` is saved inside the controller's `State.activeRuns` (`RaidControllerBlockEntity.java:218-223`, `:2158-2162`).
It holds phase, outcome, tier config snapshot, timers, boss UUID + dimension, boss last position, split parts and
run stats (`raid/run/RaidRun.java:287-322`). It reads the boss definition once at start and never again. So unlike
dungeons, there is no per-room state on the instance side to move out of a block.

### Phase blocks and raids

`PhaseBlockEntity` keeps `watchedSpawnerOffsets` and, on "main" blocks made by the old Linker (before May 2026),
closes the door while any watched raid spawner has a run (`block/entity/PhaseBlockEntity.java:26-30`, `:99-129`).
Nothing in the code adds new watched offsets: `addWatchedSpawnerOffset` (`:219`) has no caller. Only
`api/DungeonBlueprintPlan.java:292-293` reads them. So raid doors exist only as legacy blocks.

### Dungeon Tool and checks

`item/DungeonToolItem.java` is referenced by mode and method, not line (it changed for dungeon phase 5).

| Tool mode / check | Raid part | Ref |
|---|---|---|
| Link | controller → spawner adds an instance | `DungeonToolItem.tryLink` |
| Mob spawn position | sets or clears the single boss spot | `DungeonToolItem`, `MOB_SPAWN_POSITION` case |
| Entrance position | sets entrance + dimension | `DungeonToolItem`, `ENTRANCE_POSITION` case |
| Respawn position | toggles a respawn point | `DungeonToolItem`, `RESPAWN_POSITION` case |
| Copy settings | copies mob setup + `scaleMinions` only, not positions | `RaidBossSpawnerBlockEntity.java:163-172` |
| `instance check` | entrance set, same dimension (an error for raids), respawns not in blocks | `activity/InstanceCheck.java:77-79`, `:88-97`, README.md:270-272 |
| `activity check` | tier loot tables; boss entity definition | `activity/ActivityCheck.java:125-133`, `:443-447` |
| `instance sync` | copies the boss setup between instances | `activity/InstanceSync.java:330`, `:495` |
| Client overlay | draws the spawner's entrance and respawns from block data | `client/SelectionOverlayRenderer.java:1129` |

### Stale README lines found on the way

- README.md:1069 says the raid respawn time defaults to 6000 ticks. The code default is 1200 (60 s) under the
  key `respawnWaveTicks` (`RaidControllerBlockEntity.java:91`, `:194`).
- README.md:1072-1075 says the post-run cooldown uses the respawn time. The code uses `cooldownTicks`
  (`RaidControllerBlockEntity.java:931`).

## What a raid file changes

Less than for dungeons. A dungeon file removed dozens of room and spawner blocks. A raid has one config block
per instance, and its positions are already relative. What a file adds:

- **One source for every instance.** Today each copy has its own boss setup and positions; `instance sync` copies
  only the mob, not the entrance or respawns, so copies can drift.
- **Text.** Diffs in git, agent edits, a backup of the boss setup (snapshots skip it today).
- **A place for raid-only data** that has no block home now: an arena box (for the stray-boss sweep, chunk preload
  and the checks), and later, if wanted, doors or adds.

## Proposal

### The file

`data/<namespace>/arenas_ld/raids/<name>.json`, with a config copy in `config/arenas_ld/raids/<namespace>/<name>.json`
that wins, as for dungeons. Every position is relative to the Raid Boss Spawner (the anchor).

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
    "attributes": [
      { "id": "minecraft:generic.max_health", "value": 1200 },
      { "id": "minecraft:generic.attack_damage", "value": 25 }
    ],
    "equipment": {},
    "nbt": "",
    "splitStrength": 100,
    "scaleMinions": true
  }
}
```

| Field | Required | Meaning |
|---|---|---|
| `activity` | no | The Raid Controller's activity id; `link` and `check` use it |
| `entrance` | yes | Where the party lands (same dimension as the spawner, which `instance check` already requires) |
| `respawns` | no | Respawn points; the nearest is used, else the entrance |
| `box` | no | The arena. When set: the stray-boss sweep and chunk preload use it instead of 96/64 blocks and the preload radius; the checks warn on a boss spot, entrance or respawn outside it |
| `boss` | yes | `DungeonFile.Spawn` as is (same codec, same field names). `at` is the spawner, mobs appear at `at` + 1 up or at `spawnOffsets[0]`, which matches `resolveBossSpawnPos` today. `spawnCount`, `wave`, `name` and `boss` are ignored; the check warns if `spawnCount` > 1 or more than one offset is set |

Left out on purpose:

- **Tiers and controller settings.** They stay on the controller, as for dungeons. Presets and snapshots already
  move them as JSON.
- ~~**`groupId`.**~~ Nothing in the mod sets it, but build datapacks do (the Nameless King raid's spawner has
  `groupId:"nameless_king"`), so 4.60.1 carries it as the file's `team` and export copies it.
- **Entrance dimension.** Always the spawner's.

Unknown keys are ignored by the codec, so `doors` or `adds` can be added later without breaking old files.

### What stays a block

| Block | Why |
|---|---|
| Raid Controller | Lobbies, queue, tiers, live runs, leaderboards (unchanged) |
| Raid Boss Spawner | The anchor, the instance key, and the link to the file |
| Legacy phase-block doors | Untouched; they still watch the spawner position |

### Loader, check, export, link: reuse

| Piece | Dungeon code | Raid plan |
|---|---|---|
| Loader | `dungeon/file/DungeonFiles.java` | Pull the generic part (datapack listener, config copies, `Entry`, `writeConfigCopy`) into a small `ActivityFiles<T>` with a directory and codec; `DungeonFiles` and `RaidFiles` become two instances. No behavior change for dungeons |
| Codec | `DungeonFile` | `RaidFile` record reusing `DungeonFile.Box` and `DungeonFile.Spawn` |
| Check | `DungeonFileCheck` | `RaidFileCheck` with the same report shape (text lines + one JSON line) and shared codes where they mean the same thing: `unknown_mob`, `spawn_in_block`, `respawn_in_block`, `respawn_outside_box`, `instance_not_linked`, `instance_unloaded`, `no_activity`. New: `anchor_not_raid_spawner`, `no_entrance`, `entrance_in_block`, `entrance_outside_box`, `boss_outside_box`, `boss_extra_spawns`, `instance_differs` (a block instance whose own setup differs from the file, listed field by field, so `link` never silently changes a copy) |
| Export | `DungeonFileExport` | `RaidFileExport`: read one spawner, write the file. No guessing needed except the box, which is left out (the check notes it) |
| Commands | `/arenasld dungeon list\|check\|link\|unlink\|export` | `/arenasld raid list\|check\|link\|unlink\|export` with the same arguments; shared helpers for link-all-instances and the "run in the instance" refusal |
| Schema + docs | `docs/dungeon-file.schema.json`, `docs/DUNGEON-FILES.md` | `docs/raid-file.schema.json` (`$ref`s the dungeon `spawn` and `attribute` defs, or copies them) and a raid section in `DUNGEON-FILES.md` |

### Run side

1. **`RaidSource`** (in `raid/run/`), like `RoomSource`: `entity()`, `scaleMinions()`, `bossSpawnPos()`,
   `entrance()`, `respawns()`, `sweepBox()`, `preloadChunks(radius)`, `unavailable()`. Three cases: `Block`
   (today's spawner fields), `File` (the linked file at the anchor) and `MissingFile` (no run starts, with a
   reason). `spawnerFor` and its four callers go through it; `RunMinions.recordScale` gets the flag instead of
   the block.
2. **The link.** `RaidBossSpawnerBlockEntity` gets `raidFileId`, saved as a top-level `RaidFile` tag beside
   `State` (so `BrokenSave` handling is untouched). Set → file raid; empty → block raid.
3. **Mid-run edits.** The spawner keeps the `FileRaid` it built while a run is in its instance, as
   `DungeonBossSpawnerBlockEntity.fileDungeon()` does, so a `/reload` mid-run does not move respawns under the
   party. After a server restart the run uses the file as loaded then (the boss is already spawned; only
   entrance, respawns and box are read again). No new run state is saved: `RaidRun` already saves all it needs.
4. **Refusals.** `launchRaidOnInstance` refuses a `MissingFile` like a missing spawner, with the reason in
   `StartDiagnostics`. The spawner screen, Dungeon Tool modes, Copy settings and `instance sync` refuse to edit a
   linked spawner and say "this instance runs file X".
5. **Checks.** `InstanceCheck` and `ActivityCheck` read a linked spawner's file, like `checkFileDungeon`.

### Dungeon Tool

Dungeon phase 5 is built (4.55.0: `DUNGEON_FILE` tool mode, `dungeon/file/DungeonFileTool.java`,
`DungeonFileEdit.java`, `packet/DungeonFileViewPayload.java`). Its pattern fits raids: select the anchor, pick an
action in the tool screen, click blocks, write the working copy, reload that file, and send a view payload because
the client can't read a server datapack. The raid part is small: a `RAID_FILE` mode (appended last, so saved mode
indexes stay the same) or the same mode accepting a Raid Boss Spawner; actions = box corners, boss spot, entrance,
toggle respawn; a `RaidFileEdit` with the same stable error codes; a small `RaidFileViewPayload` (box, boss spot,
entrance, respawns), sharing the tool screen's file section.

### Phases

| # | What | Size | Ships as |
|---|---|---|---|
| 1 ✅ | `RaidSource` seam; block raids unchanged; all raid game tests pass | S | 4.56.0 |
| 2 ✅ | `ActivityFiles<T>` split out of `DungeonFiles`; `RaidFile` codec, loader, schema, `raid list\|check` | M | 4.56.0 |
| 3 ✅ | Link + run: `raidFileId`, `FileRaid`, refusals, `instance check` / `activity check` on file raids | M | 4.56.0 |
| 4 ✅ | `raid export`, `instance_differs` check, docs, `raid doors` (legacy door list) | S | 4.56.0 |
| 5 ✅ | Dungeon Tool raid file mode (reuses the dungeon file mode) | S | 4.57.0 |

Each phase goes to TEST on its own. Convert one live raid after phase 4 and compare runs (boss HP at each tier, respawn
spots, chunk holding while the party is downed).

Overall this is roughly a third of the dungeon-files work: there is no state to extract and only one call site
cluster to change.

## Open questions for LeDok (answered below)

1. **Scope: parity or new raid content?** Raids have no adds, phases or doors today. Should this plan only move
   today's setup into files, or also add raid content (adds at HP thresholds, doors)?
   *Recommended:* parity only. The format ignores unknown keys, so content can be its own plan later.
2. **Raid engine or dungeon engine?** A raid could be a one-room dungeon file (`kill_boss`) run by the dungeon
   code, which has waves and doors already. But raid runs have their own boss tracking, missing-boss wait, split
   boss handling, per-player regen and HP scale, a respawn clock and their own leaderboards.
   *Recommended:* keep the raid engine; reuse only the file plumbing and the `Spawn` codec.
3. **Own folder and command, or shared?** `arenas_ld/raids/` + `/arenasld raid ...`, or one `arenas_ld/dungeons/`
   folder with a `type` field.
   *Recommended:* own folder and command; shared loader code.
4. **Entrance in the file?** Dungeon files leave the entrance on the boss spawner. For raids the entrance must be
   in the spawner's dimension anyway, so it fits the file.
   *Recommended:* in the file (required); the block's entrance is ignored while linked.
5. **Arena box drives the sweep and preload?** Today the stray-boss sweep is a fixed 96 × 64 block box
   (`RaidRunLifecycle.java:1184-1185`) and preload is a chunk radius.
   *Recommended:* yes when `box` is set; without it, today's numbers.
6. **Legacy raid doors.** Old Linker phase blocks still close while a raid runs, and nothing can make new ones.
   Keep them as they are, or add `doors` to the file and retire them?
   *Recommended:* keep them; first have `instance check` count legacy door blocks per raid instance so we know
   if any live raid uses them.
7. **Linking instances that differ.** If instance 2 has other respawns than instance 1, linking the file changes
   instance 2.
   *Recommended:* `raid link` refuses while `raid check` reports `instance_differs`, unless the command ends with
   `force`.

## Decisions (LeDok, 2026-12-05)

1. **Files only**, no new raid features. Keep the design open for a clickable START button (Eden_LD's click-prompt
   API) that could also start a raid, meaning spawn the boss. Not built.
2. **Raid engine kept** (LeDok left it to me: whatever is better for performance and the mod). Why:
   - *Performance:* a raid run ticks one boss, its chunk ticket and the downed clock. The dungeon engine ticks rooms,
     doors, spawner waves, objectives and room entry for every run; a raid as a one-room dungeon would pay for all of
     that and gain nothing.
   - *Risk:* raids own boss tracking across chunk unloads, the missing-boss wait, split bosses, per-player regen and HP
     scale, the shared respawn clock, raid leaderboards and the `RaidRun` save. Moving live raids onto the dungeon
     engine would change all of it at once.
   - *Cost:* the file plumbing (loader, config copies, check report, JSON writer, spawn codec) is shared anyway
     (`ActivityFiles<T>`), so the file side is small. The only raid-specific code is `RaidSource` and its four call
     sites.
   - If raids later need adds or doors, the file format ignores unknown keys, so they can be added in the raid engine
     or reconsidered then.
3. Own `raids/` folder and `/arenasld raid` command.
4. Entrance in the file and required; it may be inside the arena (no doors needed).
5. The arena box drives the stray-boss sweep (box + 8 blocks) and the chunk preload (box chunks, at most 16 chunks
   each way from its middle). Without a box, the old fixed sizes.
6. Legacy doors stay working. `/arenasld raid doors [activity] [radius]` lists them (raid, instance, main block, block
   count, JSON line) so LeDok can rebuild those raids without doors.
7. `raid link` refuses while `instance_differs` (the safer option), unless it ends with `force`.

## What 4.56.0 does

- `dungeon/file/ActivityFiles.java`: the generic loader (datapack + config copies, entries with errors,
  `writeConfigCopy`). `DungeonFiles` keeps its static API on top of it; no change for dungeons.
- `raid/file/`: `RaidFile` (codec), `RaidFiles` (loader), `RaidFileCheck` (file, instance and `differences`),
  `RaidFileExport`, `RaidLegacyDoors`, `RaidFileCommands`.
- `raid/run/RaidSource.java`: `Block`, `File`, `MissingFile`. `RaidRunLifecycle` reads the spawner only through it
  (start, respawn, chunk holding, preload, stray sweep).
- `RaidBossSpawnerBlockEntity`: `RaidFile` NBT tag (the link) and the file a run started with (not saved).
- Refusals: `launchRaidOnInstance` on a missing file; Dungeon Tool entrance / mob-spawn / respawn modes on a linked
  spawner; the spawner screen says its setup is unused. Copy settings and `instance sync` still change the spawner's
  own setup (kept for unlinking).
- `instance check` and `activity check` read the linked file.
- Tests: unit `RaidFileTest`; game test `fileRaid`.

## Future (not planned yet)

- **START button** for raids through Eden_LD's click-prompt API (LeDok): the party clicks it to spawn the boss.
- **Flood-fill room marking** (LeDok): click a block inside a room and the Dungeon Tool marks the room's box by
  flood fill. The fill stops at any block that isn't air, and at blocks that aren't full blocks (fences, snow layers,
  ...). Useful for dungeon rooms and raid arenas alike.
- Raid content (adds at HP thresholds, doors in the file) if ever wanted.
