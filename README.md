# Arenas_LD

Instanced PvE content built out of your own builds, for Minecraft **1.21.1** (Fabric and NeoForge).
Place a handful of blocks in a structure you already made, wire them together with one item, and it
becomes a dungeon, an endless arena or a raid boss that parties queue for, run, and get returned
from. Built on VectorLib for the UI.

> Status: in development. Every building block and every admin screen is gated behind creative mode
> or operator level 2 — see [Blocks and the Dungeon Tool](#blocks-and-the-dungeon-tool) for what
> each gate actually accepts.

## Contents

[Getting started](#getting-started) · [If the run won't start](#if-the-run-wont-start) ·
[Blocks and the Dungeon Tool](#blocks-and-the-dungeon-tool) ·
[Setting up rooms quickly](#setting-up-rooms-quickly-480) ·
[Dungeons](#dungeons) · [Doors are direction-free](#doors-are-direction-free) ·
[Room objectives](#room-objectives) · [Difficulty tiers](#difficulty-tiers) ·
[Arenas](#arenas) · [The wave loop](#the-wave-loop) · [Scaling](#scaling) ·
[Raids](#raids) · [Tier scaling](#tier-scaling) ·
[Lobbies, parties and instances](#lobbies-parties-and-instances) ·
[Activity ids and the entry gate](#activity-ids-and-the-entry-gate) · [Rewards and loot](#rewards-and-loot) ·
[LuckPerms reward perks](#luckperms-reward-perks) · [Run details](#run-details-run-stats) ·
[Breakable blocks in runs](#breakable-blocks-in-runs) ·
[Commands](#commands) · [Config](#config) · [File locations](#file-locations) ·
[Addon API](#addon-api) · [Compatibility](#compatibility) · [Game tests](#game-tests) · [License](#license)

## Getting started

The shortest real path to a dungeon a party can play. Everything below is in the **Arenas LD**
creative tab; nothing has a recipe.

1. **Install** Arenas_LD for your loader on the server and on clients — every editor and lobby screen
   is client-rendered — plus **BusyLib**. See [Compatibility](#compatibility).
2. **Build two rooms** with a doorway between them, and one more doorway as the way in. Fill each
   doorway with **Phase Blocks** — they start as solid red barriers.
3. **Place the blocks**: one **Room Controller** in each room, a **Mob Spawner** or two per room, one
   **Dungeon Boss Spawner** for the whole dungeon, and a **Dungeon Controller** wherever players
   should queue (spawn is fine — it may be in a different dimension).
4. **Link it.** Hold the **Dungeon Tool**, right-click in air, pick *Link structures*. Then click a
   source block and a target block:
   - Dungeon Boss Spawner → each Room Controller (adds the rooms)
   - each Room Controller → its Mob Spawners (adds the room's enemies)
   - Dungeon Controller → Dungeon Boss Spawner (registers that dungeon as an **instance** — one
     playable copy; without at least one the controller has nothing to start, and linking several
     copies of the build lets parties run in parallel)
5. **Doors** (*Door* mode). Click room A, then any Phase Block of the doorway between A and B; then
   click room B and the **same** doorway. Two rooms linked to one door is what connects them. The way
   in is linked from room A **only** — a door no second room shares is a boundary door, and the Start
   room needs one.
6. **Positions.**
   - *Entrance position* (**required**): select the Dungeon Boss Spawner, click the block the party
     should land on. Put it **outside** the Start room, in front of its boundary door, facing in — a
     room only activates when someone stands in a Phase Block of one of its doors, and at run start
     the Start room's boundary door is the only one that is open. Nothing validates the entrance: if
     you never set one the party is teleported to the Dungeon Boss Spawner's own coordinates **in the
     Overworld**, whatever dimension you built in. Raid Boss Spawners default the same way.
   - *Respawn position* (**at least one per room**): select each Room Controller, click one or more
     floor blocks. These are where the party arrives when the room activates and where downed players
     revive. A room with none leaves the player who opened it standing in the doorway at the moment
     the doors re-solidify — Phase Blocks still collide with players, so they end up inside a block.
   - *Mob spawn position*: select a Mob Spawner, click the floor blocks its mobs should stand on.
7. **Configure.** Put the tool away — holding it makes every mod block pass the click through instead
   of opening its screen. Right-click each Mob Spawner (mob id, count, wave, attributes, equipment),
   each Room Controller (name, objective, rewards), and the Dungeon Boss Spawner: press **S** on room
   A and **F** on room B to mark Start and Final. Shortcut (4.48.0): the boss spawner's room list has a
   **⚙** on each room that opens its Room Controller screen, and with the tool in hand, right-click in
   air with a room selected for **⚙** buttons on the room and each of its spawners — no walking back.
8. **Tune the controller.** Look at the Dungeon Controller and run `/arenasld admin` for the dungeon
   name, party size, timers and the four difficulty tiers.
9. **Play it.** Right-click the Dungeon Controller as a normal player: Create Lobby, Ready, Start Run.
10. **Test it solo.** There is no minimum party size — Create Lobby, Ready and Start Run on your own.
    Put the Dungeon Tool away first: while you hold it, right-clicking the controller performs the
    tool action instead of opening the lobby. The run switches you to Adventure and restores your
    game mode and position when it ends; `/exit` leaves early at any time.

Arenas and raids are shorter — one spawner block, an entrance, respawn points, and a controller. An
Arena Spawner ships with an **empty mob list**. Add at least one valid mob row on its screen.
A wave that cannot spawn enemies ends the run and awards no progress for that wave. A fresh Mob Spawner (a husk) and a fresh Raid
Boss Spawner (a 300 HP zombie) already work untouched. See [Arenas](#arenas) and [Raids](#raids).

### If the run won't start

- **Told you're queued when nothing is running?** The controller has no usable instance. Check the
  Dungeon Controller → Dungeon Boss Spawner link from step 4 — a controller with zero instances parks
  the lobby in the queue with "All instances are busy" and never says anything again. Raid and Arena
  Controllers do the same.
- **A red "Cannot start" line?** The Start/Final markers or the Start room's boundary door are wrong.
  See [Start, Final, and the two progression styles](#start-final-and-the-two-progression-styles) —
  and note that either error costs you the lobby, so you have to Create Lobby and Ready again for
  each attempt.
- **Party lands somewhere odd, or the HUD sits on "Explore"?** Check the entrance. Nothing validates
  it, and a room activates only when someone stands in the Start room's boundary doorway. See step 6.

## Blocks and the Dungeon Tool

Nine blocks, all with hardness -1 and blast resistance 3600000 — unbreakable and blast-proof, so only
a creative player can remove one.

| Block | Id | What it is |
|---|---|---|
| **Dungeon Controller** | `arenas_ld:dungeon_controller` | The block players click. Owns lobbies, the queue, instances, difficulty tiers, leaderboards and every timing setting, and ticks every run it started. |
| **Dungeon Boss Spawner** | `arenas_ld:dungeon_boss_spawner` | One per dungeon *instance*: holds that copy's room list, the party's entrance and the Start/Final markers. It also carries a mob definition, but that is used only when the same block is *additionally* linked into a room as that room's boss (Room Controller → Dungeon Boss Spawner) — there is no dungeon-level boss that appears on its own. |
| **Room Controller** | `arenas_ld:room_controller` | One per room: its spawners, its doors, its respawn points, its objective, its name and its clear reward. |
| **Mob Spawner** | `arenas_ld:mob_spawner` | A room's wave enemies — name (its label in the Dungeon Tool's spawner list), mob id, count, wave number, spawn positions, attributes, equipment. |
| **Phase Block** | `arenas_ld:phase_block` | Doorways. A connected clump of them is one door. |
| **Raid Controller** | `arenas_ld:raid_controller` | The raid equivalent of the Dungeon Controller. |
| **Raid Boss Spawner** | `arenas_ld:raid_boss_spawner` | One raid instance: the boss, its entrance and its respawn points. |
| **Arena Controller** | `arenas_ld:arena_controller` | The arena equivalent of the Dungeon Controller. |
| **Arena Spawner** | `arenas_ld:arena_spawner` | One arena room: geometry, wave timing, cadence, the mob list and the per-wave loot. |

The three **Controllers** open their lobby screen for anyone, with no permission check. The Room
Controller, Mob Spawner, Dungeon Boss Spawner, Raid Boss Spawner and Arena Spawner open their editor only
at permission level 2, and every edit packet is re-checked server-side. Admin settings are not on any
block: they open only with `/arenasld admin` while looking at a controller.

**Editors are operator-only (4.48.0).** Before 4.48.0 the Room Controller, Mob Spawner, Dungeon Boss
Spawner and Raid Boss Spawner screens also opened in creative without op, and then Save silently did
nothing. Now those blocks say "You don't have permission" to a creative non-op, the same gate as every
save (attributes, equipment and summon data included). The Dungeon Tool uses the same gate: its block
actions and its mode screen (with the room and spawner ⚙ buttons) work only at permission level 2.

**Editing from anywhere (4.48.0).** Room, spawner and boss spawner edits have no distance limit, in your
own dimension: the room screen no longer closes when you walk more than 8 blocks away, and the Dungeon
Tool and the Dungeon Boss Spawner's room list open it remotely (see below). Edits never load chunks: a
block whose chunk is not loaded is refused with "The block at … is not loaded" on the action bar, and an
open editor closes when its block's chunk unloads. Edits are allowed while an instance has a run or a
countdown (they take effect from the next wave), and every edit goes to the admin change log. After an
edit, the new data goes only to operators who have that block's screen open.

The **Mob Spawner screen's Apply** sends the spawn position list only when you added or removed a
position on the screen itself, so positions placed with the Dungeon Tool while the screen was open (by
you or another op) are no longer overwritten. A spawner or room screen that is open updates when the
tool changes that block's positions. The server clamps what a screen sends: mob id up to 256 characters,
count 0–64, wave 1–100, and the room objective and reward bounds the screens already use.

### The Dungeon Tool

One item, `arenas_ld:dungeon_tool`, does all linking, door wiring and position setting. Its block
actions and its mode screen work only at permission level 2 (4.48.0; before, creative alone was enough) —
and **Door mode also needs creative**: Phase Blocks have no interaction shape for non-creative players, so an
op in survival raycasts straight through the doorway and gets the mode picker instead of a link. Shift +
scroll and the shift-right-click selection clear are ungated, so anyone holding the item can change its
mode. The tool never loads the chunk of its selected source: when the source is far away (or in an
unloaded dimension), a click says "The tool's source at … is not loaded" on the action bar and keeps the
selection.

- **Right-click in air** (with nothing in reach) opens **Dungeon Tool — Mode**, grouped into
  *Linking*, *Doors*, *Positions* and *Copying*. **Shift + scroll** cycles modes with the tool in the main hand.
  **Shift + right-click in air** clears the selected source.
- **With a Room Controller selected, the mode picker also lists the room's linked spawners** (by the
  name given on the spawner's screen, or coordinates). Picking one makes it the room's *acting
  spawner*: the tool switches to *Mob spawn position* and world clicks edit that spawner's spawn
  positions without walking over to it — reopen the picker to switch spawners. The **⚙** button on a
  row opens that spawner's settings screen, as if the block were right-clicked.
- **Above that list, the room's own row** ("Room: *name*") has a **⚙** button that opens the Room
  Controller screen (name, objective, spawners, rewards) from wherever you stand (4.48.0). The
  **Dungeon Boss Spawner**'s room list has the same **⚙** on every room, so a whole dungeon's rooms
  can be named and configured from its boss spawner's screen: closing a room screen opened there brings the
  boss spawner screen back, so the next room is one click away. A room whose chunk is not loaded is refused
  on the action bar and the boss spawner screen stays open.
- **Feedback goes to the action bar** (4.48.0), not chat: "Respawn point added · Ambush hall". When the
  click worked on a room, the line ends with the room's name (or its coordinates when it has none), so
  a click on the wrong room shows at once. The Copy settings paste result stays in chat, because it
  lists every part it changed.
- Every mode is two clicks: **select a source block, then apply at a target**. Clicking a block that
  is a valid source for the current mode always re-selects it instead of applying, so you can chain
  selections without clearing. The one exception: in *Mob spawn position* mode, clicking a spawner
  that is linked to the selected room picks it as the room's acting spawner and keeps the room
  selected.
- The mode and the selection live on the item stack, so two tools can hold two different selections.
- **Holding it suppresses block screens.** Right-clicking any mod block with the tool in either hand
  performs the tool action. Put it away to configure a block. The one exception is the **Raid
  Controller**, which opens its lobby screen anyway and swallows the click — sneak-right-click it to
  select it as a link source.
- **The overlay shows the whole selection, not just the current mode.** While the tool is held, a
  through-wall outline marks everything the selected block owns, whatever mode you are in — select a
  Room Controller and you see its doors, respawn points, protect position, linked spawners and those
  spawners' own spawn positions at once. The kinds the active mode acts on are drawn at full
  strength; the rest stay visible but dimmer.

  | Color | What it marks |
  |---|---|
  | Gold, doubled outline | the selected block itself (the outer line widens with distance so it stays readable); a room's acting spawner is marked the same way, on top of the room's overlay |
  | Green | a linked block: an instance, a room, a room's spawner |
  | Azure / rose | the Start room / the Final room of a Dungeon Boss Spawner |
  | Violet | a door, boxed as its whole connected Phase Block group rather than the block you clicked (a second, inset box means the stored anchor is no longer a Phase Block — a broken link) |
  | Yellow | a mob or boss spawn position; with an acting spawner picked, only that spawner's positions are yellow |
| Red | a spawn position of one of the room's *other* spawners while an acting spawner is picked, dimmed |
  | Cyan | a respawn point |
  | Orange | the entrance |
  | Magenta | a PROTECT objective's target position |
  | Lime | a REACH_ZONE objective's goal zone (one outline around the whole box; a lone first corner as a block) |

  Every box is also tinted: its block's sides are washed in its own color under the outline, so a
  marker reads as a volume rather than a wire frame, and a door is skinned over its real shape
  instead of being squared off into a box. A block is tinted once no matter how many markers land on
  it — the outermost, or the one the active mode is placing — so nothing stacks into an opaque blob.
  Outlines still nest inside the block's bounds — spawn, entrance, respawn, protect, in that order —
  so two markers on the same floor block stay distinguishable. Links that cross dimensions are only
  drawn while you are in the same dimension as the target, and an entrance that was never set is not
  drawn at all.

  Walking out of view distance doesn't lose the overlay (4.44.0): the client keeps what it last saw of the
  selected block and its spawners and doors, and a tool click on a block out of your client's range sends
  you that block's new data, so its outlines update even from across the dungeon.

| Mode | Valid sources | What a target click does |
|---|---|---|
| **Link structures** | Dungeon / Raid / Arena Controller, Dungeon Boss Spawner, Room Controller | The (source, target) pair decides the relationship — nothing to pick. |
| **Door** | Room Controller | Links the clicked Phase Block's whole connected group to that room; clicking an already-linked door unlinks it. |
| **Mob spawn position** | Mob Spawner, Dungeon Boss Spawner, Raid Boss Spawner, Room Controller (through its acting spawner) | **Mob Spawner**: toggles one of a list of positions on top of the clicked block (and bumps *Count* by ±1). **Dungeon / Raid Boss Spawner**: a single position — a new click replaces it, clicking the same block clears it. **Room Controller**: applies to the acting spawner picked in the tool screen's list. |
| **Entrance position** | Dungeon Boss Spawner, Raid Boss Spawner, Arena Spawner | Sets where the party lands. Always replaces, never toggles. |
| **Respawn position** | Room Controller, Raid Boss Spawner, Arena Spawner | Toggles one respawn point on top of the clicked block. |
| **Protect target position** | Room Controller | Sets (or clears) where a PROTECT objective's target spawns. |
| **Goal zone** | Room Controller | A REACH_ZONE objective's zone: the first click sets one corner, the next the opposite corner (the box of blocks between them, inclusive). A click with both set starts a new zone. Cleared from the Room Controller screen. |
| **Copy settings** (4.47.0) | Mob Spawner, Room Controller, Dungeon Boss Spawner, Raid Boss Spawner, Arena Spawner | Pastes the source's setup onto the clicked block of the **same type** (a click on another type selects it as the new source). Sneak-click also copies the name (Mob Spawner, Room Controller). See below for what is copied. |

**Copy settings** copies a fixed list of setup fields, never positions, links or run state. The
paste has no undo, so the chat line names every part that changed, and the old values go to the admin
change log (`/arenasld activity log`). Blocks of an instance with a run on it (or being prepared) are
pasted too, like every other edit (4.48.0; 4.47.0 refused them): the action bar notes that the paste
applies from the next wave. For a paste with a preview, positions on a same-layout copy and undo, use the
**Copy** / **Paste…** buttons instead (see "Copy, paste and undo" below).

| Block | Copied | Kept as the target's own |
|---|---|---|
| Mob Spawner | mob id, attributes, equipment, summon data (SNBT, split strength), count, wave, minion scaling; name on sneak-click | spawn positions |
| Room Controller | objective (type, timings, protect mob and attributes, mob cap), door lock-in share, room reward; name on sneak-click | linked spawners, doors, respawn points, protect position, goal zone |
| Dungeon / Raid Boss Spawner | boss mob id, attributes, equipment, summon data, minion scaling | boss spawn position, entrance, rooms and Start/Final markers (dungeon), respawn points and group id (raid) |
| Arena Spawner | battle radius and spawn distance, attribute scale, highlight time, wave timing, cadence and objectives, mob list, reward list, player rules, minion scaling | entrance, respawn points, group id |

The six link pairs, and nothing else:

| Click first | Then click | Result |
|---|---|---|
| Dungeon Controller | Dungeon Boss Spawner | registers a dungeon instance |
| Raid Controller | Raid Boss Spawner | registers a raid instance |
| Arena Controller | Arena Spawner | registers an arena instance |
| Dungeon Boss Spawner | Room Controller | adds a room to the dungeon |
| Room Controller | Mob Spawner | adds wave enemies to the room; clicking a linked one unlinks it |
| Room Controller | Dungeon Boss Spawner | adds a boss to that room; clicking a linked one unlinks it |

**Click order is the whole disambiguation** for the last two rows against the fourth: the same two
blocks mean two different things depending on which you select first.

**Link mode unlinks a room's spawners on a second click**, like doors: with the room selected,
clicking an already-linked Mob Spawner or Dungeon Boss Spawner removes it from the room. Instances
and a boss spawner's rooms still only come off from the owning block's screen (*Remove* / *×* /
*Clear All*). Door, Mob spawn position, Respawn position and Protect position also toggle on a
second click.

**Dimensions.** A controller may link an instance in another dimension, and an entrance may be in
another dimension — the dimension is stored with the position. Everything else is stored as an offset
from its owner, so a dungeon's boss spawner, its rooms and their spawners must all live in one
dimension; a cross-dimension click there is refused.

**Copying an instance.** Build one instance, then paste copies with WorldEdit or Axiom. Every link
inside an instance (rooms, spawners, doors, respawn points, the entrance and the Start/Final markers)
is an offset from its own block, so a paste that keeps block data comes out wired up. Only the
controller doesn't know about the copy yet. Link it with the Dungeon Tool, or from anywhere with
`/arenasld instance add <activity> <x y z> [dimension]`. That also checks the copy.
`/arenasld instance check <activity>` checks every instance of an activity, and
`/arenasld instance check at <x y z> [dimension]` checks one spawner block, linked or not. The check
reports:
- links that don't point at the right block;
- a Start/Final marker that isn't one of the rooms;
- a Start room with no way in;
- an entrance that was never set;
- an entrance or respawn point inside a block;
- an entrance in another dimension, since a copy keeps the same offset there. For a dungeon this is
  a warning, since its entrance may be elsewhere. For a raid or arena it is an error, because the
  fight happens at the spawner;
- missing room respawn points or goal-zone corners, and an unreachable Final room;
- arena waves without a valid enemy;
- which activities list the instance and whether it has duplicate links.

**Syncing copies** (4.47.0). After retuning one instance, write its setup into the other copies instead
of re-pasting them. Instances are numbered as in `/arenasld instance list <activity>`.
- `/arenasld instance diff <activity> [from]` lists, per copy, which blocks differ from instance `from`
  (default 1) and in which parts. It changes nothing.
- `/arenasld instance sync <activity> <from>` shows the same preview, then `[Confirm sync]` (or
  `... <from> confirm` within 120 s) writes it. If anything changed since the preview, nothing is written and
  the new preview is shown.
- `/arenasld instance sync undo` puts back what your last sync replaced, unless a run has started on one
  of those copies. The undo and the preview are kept in memory only: a restart drops them.

What is copied per block is the **Copy settings** list above, names included (boss spawner, rooms, room
spawners), so positions, links and run state stay each copy's own. The match is strict: a copy whose room
list, Start/Final markers, room spawner or door offsets, or spawner types differ in any way is skipped as a
whole and the first difference is named. Copies with a run on them (or being prepared), copies marked for
removal and blocks whose save failed to load are skipped too. Old values go to the admin change log, and
each synced copy is checked again afterwards (only copies with errors are shown). Like the check, diff and
sync load the chunks of every instance.

**A save that fails to load.** Controllers, rooms and spawners save their settings in one block. If it
fails to load (an id from a removed mod, a broken entry), the block keeps defaults or only the part that
loaded, logs an ERROR, and writes its original save back unchanged on every save, so nothing is lost and
the next restart after the cause is fixed loads everything again. Changes to settings made in the meantime
are not saved. Live data is: a controller's runs, lobbies, invites, cooldowns and leaderboards (and a raid or
arena instance's status), and a room's progress, are still saved from memory, so a run that ended isn't
brought back at the next restart and one started since isn't lost. `instance check` and `activity check` report such blocks. To keep what the block holds now and
drop the original save, use `/arenasld instance accept_loaded <x y z> [dimension]`; for a controller,
`/arenasld activity restore <id>` does the same with its last good snapshot.

**Content check.** `/arenasld activity check <id> [full]` checks what an activity hands out and
spawns, which the instance check doesn't look at. Nothing is run or rolled. It reports:
- a tier loot table, room reward, arena reward, or `loot ... loot <table>` command that names a table
  that doesn't exist (an error: winners silently get nothing from it);
- an enabled tier without a loot table, or with one that doesn't end in `level_N` and has no explicit run level
  (a warning: the run level is -1, so there is no rental level cap and no loot level), and a tier that pays nothing;
- reward commands that don't parse. They are parsed as the server runs them, at permission level 2.
  A command with `@dungeonplayer` or `@s` is parsed with a stand-in player name and only warns;
- unknown mob ids (and ids that aren't living mobs), unknown attribute and effect ids, and invalid summon
  data (SNBT);
- spawners, bosses and arena mobs that still have a newly placed block's setup (warnings), and kill
  rooms with no spawners.

Instances are copies, so a problem found in several of them is listed once, with how many have it and
where the first one is. Wiring errors are only counted there; `instance check` has the details. `full`
also prints an outline of the tiers and the first instance: rooms, spawners with their mobs and
attributes, and rewards. Use it to review a dungeon from the console. In chat the list stops at 25
problems; the console gets all of them. Like the instance check, it loads the chunks it looks at.

For a linked arena or dungeon, operators can choose **Test Run** in the report and enter a wave
or room number. The test plays one wave or room solo, then returns the operator home. It skips
Arenas_LD rewards, lifetime stats and leaderboard records.

It loads the chunks it looks at, so run it as an admin action, not on a timer. Don't paste a
controller along with an instance: a copied controller gets a fresh id and none of the original's
instances, lobbies or runs.

### Setting up rooms quickly (4.48.0)

A short walkthrough of the tools that save the trips back to each room controller. You need to be an operator
(permission level 2); in creative without op, the room and spawner blocks say "You don't have permission".

1. **Open the Instance Overview** of the dungeon instance: **Rooms** in the Dungeon Boss Spawner screen's header,
   **Rooms** on a row of the controller admin's Instances tab, `/arenasld instance rooms <activity> [n]`, or stand
   in a room and type `/arenasld room here`. It shows "Loading…" while the server loads the instance's chunks
   without ticking them (no mobs wake up), then lists every room with its problems.
2. **Set up one room as the template:** pick it, give it a name, set the objective and press **Apply**, then set up
   its spawners on their rows (mob id, count, wave, **Attributes**, **Equipment**, **Extra data**). Use the tool
   buttons (**Link**, **Doors**, **Respawn points**, **Goal zone**, **Protect position**, or **Place** on a spawner)
   to put the Dungeon Tool in the right mode for that room, and **Go** to get there (**Back** returns you).
   In the world, **Alt+scroll** with the tool cycles the room's acting spawner.
3. **Copy it to the other rooms:** press **Copy** on the template room, pick another room and press **Paste…**. The
   preview lists what would change, with a switch per part; **Paste** writes exactly that. **Copy** / **Paste…** on
   a spawner row does the same for one mob set.
4. **Balance many rooms at once:** **Bulk edit** in the header. Tick rooms, pick an operation (objective values,
   replace mob, scale counts, shift waves, paste copied mob, copied room's reward), **Preview…**, then **Apply**.
5. **Made a mistake?** **Undo** (in the overview, room or spawner screen header, the chat line's **[Undo]**, or
   `/arenasld room undo`) puts back your last paste or bulk edit; the last 10 are kept until you log out.
6. **Check and test:** fix what the problem list shows (**Fix** picks the tool mode or unlinks what is gone), press
   **Check** for the whole instance, and **Test** for a solo run of one room.
7. **A fresh copy of the instance:** re-paste the template with WorldEdit or Axiom, link it with
   `/arenasld instance add`, open its overview, and copy from the template where needed (positions paste too,
   because a copy has the same layout).

The room screen also stays open when you walk away, opens from anywhere through the ⚙ next to "Room: <name>" in the
Dungeon Tool screen and next to each room in the boss spawner screen, and Dungeon Tool clicks report on the action
bar with the room's name. Edits are allowed while a run is going on (from the next wave), and every edit is in the
admin change log (`/arenasld activity log near`).

### The Instance Overview (4.48.0)

One screen with every room of a dungeon instance, so rooms are set up without walking back and forth to
their controllers. Operators only (permission level 2). Open it with:

- **Rooms** in the Dungeon Boss Spawner screen's header;
- **Rooms** on each row of the controller admin's **Instances** tab (works from any dimension);
- `/arenasld instance rooms <activity> [number]` (instance 1 by default) or `/arenasld instance rooms at <pos> [dim]`;
- `/arenasld room here`: the instance around you, with the room you stand in (or the nearest controller within
  16 blocks) already picked, and selected on a Dungeon Tool you hold.

**Left:** the rooms in the boss spawner's order. Each row shows the number, name, **S**/**F** for the Start and
Final rooms, the problem count (✖ errors, ! warnings, ✔ none), the objective, and spawners · mobs · waves.
**Header:** the activity and instance number, *Free* or *Run in progress*, ◀ ▶ for the controller's other
instances, **Check** (the full instance check: markers, the path from Start to Final, the entrance, like
`/arenasld instance check`), and **Back** after a Go. Instance-wide problems are listed under the header.

**Right, the picked room:**
- ▲ ▼ move it in the room order; **Start** / **Final** toggle the markers.
- **Select with tool**: the Dungeon Tool you hold gets this room as its source. The screen closes and the
  selection overlay draws the room from any distance, linked spawners included. A tool in *Copy settings* mode
  switches to *Link* mode first (Select, Go and `/arenasld room here` too), so the room never becomes a copy
  source by accident.
- **Go**: teleports you to the room's respawn point (else onto its controller) and selects it on your tool.
  **Back** (in the header, or `/arenasld room back`) returns you to where your first Go started. Refused
  while you are in a run or busy, and while the instance has a run or countdown, so a teleport never counts
  as entering a run. The return spot is kept in memory until you use it or log out.
- **Test**: a solo test run of this room, the same as `/arenasld instance test room` (no rewards or rankings).
- **Full editor**: the room's own screen (rewards, protect mob attributes). Closing it brings the overview back.
- **Copy** / **Paste…**: copy this room, or paste your clipboard onto it with a preview (see "Copy, paste and
  undo" below). Each spawner row has the same two buttons, and the header has **Undo**.
- **Name** with **Set**; **Objective**: type, entry %, mob cap, survive seconds, wave interval and protect mob,
  saved with **Apply**. The protect position and goal zone stay where the tool placed them.
- Doors, respawn points, reward, zone and protect status, with tool buttons (**Link**, **Doors**, **Respawn
  points**, **Goal zone**, **Protect position**) that select the room on your tool in that mode.
- **Spawners**: name, mob id (with suggestions), count and wave with **Apply** (the spawn positions are kept,
  as on the spawner screen); **Attributes**, **Equipment**, **Extra data**, **⚙** (the spawner's own screen;
  closing it or the equipment editor comes back here), **Place** (selects the room with this spawner as the
  tool's acting spawner in *Mob spawn position* mode) and **✕** (unlink). A boss spawner linked as a room
  spawner edits its mob and wave. Extra data longer than 2048 characters (and, on very large instances, any
  details past the overview's size budget) is not sent with the overview: **Extra data** / **Attributes** then
  open the spawner's own screen. A linked spawner whose chunk is loaded but whose block is gone says
  *missing* (unlink it), not "not loaded".
- **Problems** of the room, each with **Go** (to the block it names) and, where one exists, **Fix**: the tool
  mode that places what is missing (respawn point, goal zone, door), or an unlink of a spawner or room that is gone.

Every change goes through the same packets as the block screens, so it is checked on the server, logged in
the admin change log and allowed while a run is going on (from the next wave). Changes by anyone (other
screens, the Dungeon Tool, another op with the overview open) show up within a quarter second. While you
type in the right pane, only the room list refreshes, so nothing you typed is replaced; **Apply** or picking
another room shows the latest data. Editing works in the instance's own dimension; from elsewhere the screen
is read-only and says so (Go takes you there).

**Chunks.** The server never loads a chunk synchronously for the overview. It takes *edit tickets* on the
instance: the boss spawner's chunk, then its rooms', then the rooms' spawners, doors, respawn points,
protect position, goal zone and entrance, at most 256 chunks. These keep the chunks loaded **without
ticking**: mobs, Protect targets and redstone there stay asleep. The overview is sent when they are loaded
(at most 5 seconds; a room that didn't load says "not loaded"). The cap keeps the boss spawner, the entrance
and the room controllers first; an instance that needs more than 256 chunks says so, and its full check needs
a visit. While the screen is open the tickets are renewed every minute, however long you read. After you close
it they stay 2 minutes, renewed by each Dungeon Tool click in that instance, so far tool edits keep working.
An editor opened from the overview (full room editor, ⚙, Equipment, Attributes) keeps them as long as it is
open, and each edit renews them. At the latest they go 5 minutes after the last refresh, at once when you log
out, and on server stop. A client-sent
position is used only when a controller lists it as an instance or it is already loaded.

**Alt + scroll** with the Dungeon Tool in the main hand picks the selected room's next (or previous) linked
spawner as the acting spawner, without opening a screen; the action bar names it ("Acting spawner: Archers
(2/4) · Ambush hall"). The tool switches to *Mob spawn position* mode, so the next click places a spawn spot
for that spawner. In *Copy settings* mode nothing is cycled.

### Copy, paste and undo (4.48.0)

Set up one room or spawner, then copy it onto the others instead of typing the same mob, attributes, equipment and
objective again. Operators only (permission level 2). The buttons are in three places:

- the **Instance Overview**: **Copy** and **Paste…** on the picked room (next to Go and Test) and on every spawner
  row, and **Undo** in the header;
- the **Room Controller** screen's header: **Copy**, **Paste…**, **Undo**;
- the **Mob Spawner** screen's header: **Copy mob**, **Paste mob…**, **Undo**.

**Copy** puts the block's saved setup on your clipboard (unsaved edits on the screen are not included). The
clipboard holds one room or one spawner, is kept on the server (reward commands never go through the client), and
works across dungeons and dimensions. The buttons' tooltips say what it holds. Each result (copied, pasted,
undone, or why it was refused) shows as a toast on the open screen, and on the action bar or in chat when no screen
is open. **Paste…** onto a block that doesn't take what the clipboard holds (a room onto a spawner, or the other
way round) only explains why.

**Paste…** never writes at once: it opens a preview that names the target, lists every block that would change and
which parts, and has a switch per part. Switching a part shows a new preview; **Paste** writes exactly what the
preview showed. If the target changed in the meantime (another op, a tool click), nothing is written and a new
preview opens. A preview can be applied for 60 seconds.

| Part | Room paste | Spawner paste | On by default |
|---|---|---|---|
| Objective (type, timings, protect mob and attributes, entry share, mob cap, auto start) | yes | — | yes |
| Room reward | yes | — | yes |
| Name | room name | spawner name | no |
| Mob setups (mob id, attributes, equipment, extra data, split strength, minion scaling) | each matched spawner | yes | yes |
| Waves | each matched spawner | yes | yes |
| Mob counts | each matched spawner | mob spawners | room: with Positions; spawner: only when the target has no spawn positions |
| Spawner names | each matched spawner | — | no |
| Positions (respawn points, protect position, goal zone, spawn positions) | same layout only | never | when offered |

- **Spawners are matched** by the same place relative to the room controller (a pasted copy), then by the same
  name, then in link order; boss spawners only with boss spawners. The preview says how each pair was found.
  Spawners of the copied room without a match are skipped and counted; extra spawners in the target are left alone.
- **Positions** are offered only when the target room has the copied room's **layout**: the same spawners at the
  same offsets. Otherwise they would land in walls, so they stay the target's own.
- **Counts follow positions**: a count of 0 means "unconfigured" and each placed spawn position adds 1, so by
  default a count is pasted only with its positions (or onto a spawner that has none yet).
- **Never pasted**: links (rooms, spawners, doors), the boss spawner's room list, Start/Final markers, and run
  state. A room with a run on it is pasted too and takes the new setup from its next wave.
- Only loaded blocks are read or written (the overview keeps its instance loaded); the rest is skipped and counted.
- A value is cleaned up (wave 1–100, count 0–64, reward effect limits) only when it comes from the clipboard; the
  target's own values stay exactly as they are.
- In the Instance Overview, values typed but not yet applied are dropped when you paste or undo there, so the pane
  shows what was written.

**Undo** (the button, the chat line's **[Undo]** or `/arenasld room undo`) puts back what your last paste replaced;
the last 10 pastes are kept. Undo reverts only what the paste changed: parts the paste didn't take are never touched,
and a pasted part that you or another op changed since keeps its new value (the undo message names those parts).
Undo writes the old setup through the same paths, so run state is never rolled back.
The clipboard, previews and undo are kept in memory: logging out or a server restart clears them. Every paste and
undo is in the admin change log (`/arenasld activity log`) with its old values.

**A fresh copy of an instance** (re-pasted with WorldEdit/Axiom) is quick to finish: link it with
`/arenasld instance add`, open its overview, then copy rooms or spawners from the template and paste them where
the copy differs.

### Bulk edits across rooms (4.48.0)

One balance change over many rooms at once ("mob cap 40 on every Survive room", "husk to stray in the ice wing",
"+50% mobs") instead of a visit per room or spawner. Operators only (permission level 2). In the Instance Overview,
press **Bulk edit** in the header (**Done** leaves it):

1. **Tick rooms** in the left list: a click ticks or unticks a room, **shift-click** ticks (or unticks) the whole
   range from the last plain click. The right pane has **All**, **None**, **Invert**, **Tick with objective**
   (every room of the picked objective type) and **Tick with mob** (every room with a spawner of that mob id).
   The last two add to what is ticked.
2. **Pick an operation** and its values:

| Operation | What it changes |
|---|---|
| Set objective values | Only the ticked values: type, survive seconds, wave interval, protect mob, entry %, mob cap. The rest stays each room's own. |
| Replace mob | Spawners of mob *From* (optionally only in one wave) get mob *To*; attributes, equipment, extra data, counts and waves stay. *To* must be a known entity id. |
| Scale mob counts | Each count × percent (10–1000 %), rounded, 1–64. A count of 0 ("unset": the spawner spawns one) and boss spawners stay. **Not more than the spawn positions** (off by default) caps a count at the spawner's number of spawn positions, or its current count if that is already higher. |
| Shift or set waves | *Shift by* moves the matching spawners' waves by a number; *Set to* puts them all in one wave (clamped 1–100). |
| Paste copied mob | The spawner on your clipboard (see "Copy, paste and undo"): mob id, attributes, equipment, extra data, split strength and minion scaling onto the matching spawners. Their counts, waves, names and spawn positions stay. |
| Set copied room's reward | The reward of the room on your clipboard onto every ticked room. |

   The spawner operations have an *Only mob* / *Wave* filter (blank / 0 = any spawner). Boss spawners linked as
   room spawners are skipped by **Paste copied mob** and **Shift or set waves** unless *Only mob* names their mob,
   so "any mob" never turns a mini-boss into the pasted mob; boss rows in the preview are marked "· boss".
   **Set objective values** with *Protect mob* ticked needs a known entity id.
3. **Preview…** shows a table of every value that would change, with absolute **Before** and **After** values per
   room and block, the number of rooms, spawners and values, and notes: rooms or spawners that are not loaded
   (skipped), rooms in a run (they take the change from their next wave), rooms no longer in the instance, and
   rooms whose new objective type needs a position they lack (a goal zone for Reach zone, a protect position for
   Protect: place it per room with the Dungeon Tool). Nothing
   is written yet. **Apply** writes exactly what the preview showed; if a ticked room changed in the meantime,
   nothing is written and a new preview opens. A preview can be applied for 60 seconds.

Because values are absolute, applying a scale twice compounds (×1.5 twice = ×2.25): check the After column. A bulk
edit is one entry on the same undo stack as pastes: **Undo** in the header, the chat line's **[Undo]** or
`/arenasld room undo` puts back what it replaced (parts changed since are kept and named). Undo keeps up to 512
room and spawner snapshots per builder: a very large edit pushes older steps out, and the applied message says how
many. It works only in the
instance's own dimension, reads and writes only loaded blocks (the open overview keeps the instance loaded), never
changes positions, links or run state, and is logged in the admin change log with `via` `setup_bulk` (undo:
`setup_bulk_undo`). It acts on one instance: copies of a dungeon are re-pasted from the template and linked again
(see "A fresh copy of an instance" above).

**Stale labels.** Several admin screens and chat messages still say "Linker" or "Spawner
Configurator" in their hint text. Both items were merged into the Dungeon Tool; those labels are
stale, not a second item.

## Dungeons

A hand-built structure becomes a replayable, instanced crawl. A run: the party is teleported to the
entrance in Adventure mode, walks through an open doorway, is locked into that room for a 3-second
countdown, fights its waves until the objective is met, takes the room reward, and the doors open
again. Clearing the room marked **Final** wins.

### Doors are direction-free

A door is not an entrance or an exit: it belongs to the rooms on either side of it, and which way it
opens is decided at clear time.

- A **door** is a connected group of Phase Blocks found by a 6-neighbor flood fill (capped at 1024
  blocks). The group's lowest `(x, y, z)` block is its identity, so clicking any block of a wide
  doorway, from either room, resolves to the same door.
- A door linked by **two** rooms connects them. A door linked by **one** room is a **boundary door** —
  the Start room's way in, or a dead end.
- **Whichever side clears first opens the door toward the other.** When a room clears, each of its
  doors is set individually: fully invisible if the room beyond is already cleared or there is none,
  **armed** (orange, passable) if the room beyond is still pending. Clearing a room also retints a
  cleared neighbor's shared door from armed to fully open.
- **Standing in a door is what activates the room beyond**, and a door only counts while exactly one
  of its two rooms is still uncleared and unactivated — the door between two pending rooms is
  ambiguous and matches nothing. At run start that leaves exactly one live door in the whole dungeon:
  the Start room's boundary door, which is opened armed. That is why the party's entrance belongs
  outside it, facing in.
- Entering closes **all** of that room's doors, including one shared with an already-cleared
  neighbor — there is no backing out.
- **Auto start** (4.50.0, a room objective option for linear dungeons): when a room clears and its one
  uncleared neighbor has auto start, the door between opens fully and that room starts at once — no
  door to cross, no lock-in, no teleport; the 3 s "Get ready" countdown, then its first wave. Cleared
  rooms stay open behind the party. At a branch (two or more uncleared neighbors) the doors open armed
  as above.

Phase Block has two blockstate properties, `solid` and `armed`: solid renders a red barrier and blocks
movement, `armed` renders orange and is passable, neither renders nothing at all. For survival and
adventure players the outline shape is empty, so attacks and block-selection raycasts pass straight
through an armed door to the mobs behind it and no selection box is drawn — only creative players can
select or break one. That empty shape is also why the Dungeon Tool's Door mode needs creative and not
just operator level 2.

### Start, Final, and the two progression styles

Each room row on the Dungeon Boss Spawner screen carries an **S** button ("Mark as Start room") and an
**F** button ("Mark as Final room"). Marking toggles: clicking the marked room clears it, clicking
another moves it. Marked rooms show green **START** / red **FINAL** badges.

- **Branching (door graph)** — active as soon as **either** marker is set. The party explores; the
  door graph decides everything; clearing the Final room wins. Room list order is cosmetic.
  A room doesn't lock in on the first touch: touching an entrance door registers you on that room
  (touching another room's door re-registers you) and gives you a glowing outline so the party can
  see who waits where; the room starts once its **Required players %** share of the online party is
  registered on it (set per room in the Room Controller's Objective section, default 25% — 2 players
  in a 5-8 player party; parties of 4 or fewer enter on the first touch). While short of the quota
  the HUD shows *Waiting players 1/2* next to the rooms-cleared line, and the glow ends when the
  room locks in. Turning back after touching a door does not unregister you.
- **Legacy (linear)** — a dungeon with **no** markers at all walks the room list by index: clear room
  1, open its doors, move to room 2, and so on; the last room in the list wins. This is the only mode
  where room order matters, and it exists for dungeons built before markers.

Setting one marker but not the other makes the dungeon unstartable. A branching dungeon refuses to
start unless both markers are set, the Start room position really holds a Room Controller, **and** the
Start room has at least one boundary door — the run tells the whole party in red:

```
Cannot start: mark a Start and a Final room on the dungeon boss spawner.
Cannot start: the Start room needs a boundary door (a door not shared with another room) as the way in.
```

If you link the entry doorway from both the Start room and its neighbor, it stops being a boundary
door and the run refuses to start.

Both errors cost you the lobby: it is removed the moment an instance is claimed, before the run
validates anything. Fix the markers or the door, then Create Lobby, Ready and Start again.

### Room objectives

Five types, as a segmented row on the Room Controller. An untouched room is **Kill everything**, which
is exactly the pre-objective behavior.

| Objective | How it clears | Options |
|---|---|---|
| **Kill everything** | every wave's mobs die | — |
| **Survive** | the timer expires — mob deaths never clear it | *Survive time (s)* 1–3600, default 60; *Wave every (s)* 5–600, default 15 |
| **Kill the boss** | the wave's boss mobs die; the remaining adds are discarded on the spot and unspawned waves skipped | falls back to Kill everything with no boss spawner linked |
| **Protect the target** | all waves die while the target lives; the target dying **loses the run** | *Target mob* (default `minecraft:villager`), absolute attribute overrides, *Stationary* On/Off, and the protect position |
| **Reach the zone** (4.44.0) | *Required players %* of the active party (online, not downed) stand in the goal zone at once — mob deaths never clear it, and there is no time limit | *Wave every (s)* 5–600, default 15; *Mob cap*; the goal zone (Dungeon Tool, **Goal zone** mode) |

- **Survive** force-spawns the next wave every interval on top of whatever is still alive, looping past
  the last wave back to the first, so a party cannot stall behind one leftover mob. When the timer
  expires every remaining mob is discarded. A long survive time with a short interval piles up a very
  large number of mobs.
- **Reach the zone** spawns waves on the Survive schedule (every interval, looping, on top of what is alive)
  until enough players stand in the zone; then every remaining mob is discarded and the room clears. The
  zone's edges are drawn as a green outline for the party (by the client, from the run HUD), and the HUD reads *Reach the zone: 1/2 · enemies 7*.
  Without a full zone the room logs a warning and plays as Kill everything.
- **Mob cap** (Survive and Reach the zone; 0 = no cap, at most 500): a wave spawns only as many mobs as fit
  under it, so looping waves can't bury a party under hundreds of mobs. Boss spawners always spawn.
- **Protect** costs more than it looks. The target joins the party's no-friendly-fire team (players
  cannot hurt it) but deliberately not the mob team (wave mobs can), and idle mobs with no live target
  are retargeted onto it each tick. While it lives, a downed player's respawn timer is multiplied by
  **1.5** and revived players come back at the **target's current HP percentage** (minimum 1 HP). The
  run HUD shows the target's health in the boss slot. Its attributes are **absolute** — not scaled by
  tier or party size — so a default villager dies to a Nightmare wave in seconds unless you give it
  `max_health` explicitly. *Stationary* (on by default) gives it no AI.
- A missing protect position, an unparseable mob id or a non-living entity type logs a warning and the
  room simply behaves as Kill everything. Nothing bricks a run.

### Waves, respawn points and entry

- **Waves are implicit**: a room's wave list is the sorted distinct *Wave* numbers (1–10) of its linked
  spawners, computed at activation. When every mob of the current wave dies there is a 60-tick (3 s)
  gap, telegraphed to clients, then the next wave. A wave whose spawners all fail to spawn anything is
  skipped; if every remaining wave is empty the room is marked cleared rather than soft-locking.
- A **Mob Spawner** spawns `max(1, Count)` mobs, cycling round-robin through its spawn positions. With
  no positions set, every mob spawns one block above the spawner. Placing a position with the tool
  bumps *Count* by 1 (capped at 64) and removing one drops it by 1.
- A **Dungeon Boss Spawner** linked into a room spawns exactly one mob, flagged as a boss and tagged
  **★ BOSS** in the room's spawner list. When all of a wave's bosses die, the wave's remaining adds are
  discarded instead of having to be hunted down.
- Every spawned mob gets the tier × party health multiplier applied to its max health (the spawner's
  `minecraft:generic.max_health` row, or the mob's own max health without one; nothing else is scaled),
  is healed to full, is marked persistence-required so vanilla never despawns it,
  and joins a shared no-friendly-fire scoreboard team. Vanilla mob conversions (zombie → drowned,
  skeleton → stray, zombie-villager curing…) are blocked for every run-spawned mob: conversion would
  replace the entity, falsely counting a kill and leaving an untracked, unscaled copy behind.
- When 15% or less of the current wave is left alive (10 mobs → the last one), the stragglers start
  glowing so the party can find them. Each wave counts separately — the next wave's spawn resets the
  threshold. SURVIVE rooms never glow (their timer clears the room either way).
- Run mobs never wreck the run: their explosions (creepers, ghast fireballs, wither skulls…) hurt no
  teammate on the shared no-friendly-fire team (mob projectiles like skeleton arrows already respect
  it) and destroy no blocks, and run endermen neither pick up nor place blocks. (A wither boss chewing through walls
  after being hit, zombies breaking doors and similar griefing are vanilla `mobGriefing` behaviors
  this does not touch.)
- **A room holds a list of respawn points, not one.** Both room entry and downed-player revives pick
  the point **closest to the player's own position**, so a party split across two doors enters on both
  sides. With no respawn point set, the player who crossed the door stays put and everyone else is
  teleported onto them — and since entering re-solidifies every one of that room's doors, the one who
  stayed put is left standing inside a solid Phase Block. Give every room at least one respawn point.
- **Entering** closes the room's doors, teleports the party, shows a "Get ready!" title with a bell,
  telegraphs the first wave's spawn positions as red wireframe boxes, and counts down 3 seconds to a
  red **GO!**. The HUD reads "Fight starts in N s".

### Death, disconnects and the run's end

- A lethal hit does not kill: the player drops to spectator at 1 HP with "You're downed. Respawning
  shortly...", the **death time penalty** comes off the shared run timer, and a respawn countdown
  starts. They return in Adventure at full health (or the protect target's HP%) at the active room's
  nearest respawn point. The room is read **at revive time**, so clearing rooms while a teammate is
  down pushes their respawn forward; while exploring it falls back to the most recently cleared room
  with a respawn point, then the dungeon entrance.
- **Hardcore**: the first death puts the player out of the fight for good. They stay in the run as a
  spectator watching the party and never respawn. If the party wins they are revived at the end (prior game
  mode, full health) and get the rewards like everyone; when every player is out the run is lost.
- **A Totem of Undying** in a run (dungeon, raid or arena): on **Fabric** it does nothing and isn't used up, because the run
  takes the deadly hit before Minecraft looks for a totem. On **NeoForge** it saves the player as usual.
- **Logging out** marks a participant disconnected and starts a grace countdown (default 5 minutes);
  the party is told how long they have, and a downed player's respawn timer pauses while offline.
  Reconnecting inside the window puts them back at the active room's respawn point, still downed if
  they were. Past it they are removed and ejected on their next login.
- **Losses**: the timer hitting zero, nobody left in the run or online, the protect target dying, or
  the Dungeon Boss Spawner block being gone. A loss discards the boss room's live mobs, wipes every
  participant's status effects, and plays a red **Defeat** title.
- **A win** pays each loot-eligible player (anyone not removed, online or not) the tier's per-player
  loot table, the tier's currency and the tier's skill XP — in hardcore ×2 loot and currency, +25% XP — and writes online
  winners to that tier's leaderboard with their run time. All status effects are then stripped, and
  then the tier's [reward commands](#rewards-and-loot) run (so a command may hand out an effect).
- Either way a **close timer** runs (default 30 s) with a clickable **[Exit Now]** in chat before
  everyone is teleported back to their captured return point with their original game mode and full
  health. Players who were offline at that moment are sent home on their next login. The way home stays
  loaded during the run (4.63.8: the few chunks around each player's spot), so nobody waits for it at the end.

`/exit` during a run that is still going (dungeon, raid or arena) is a **forfeit**: the leaver goes
home, loses all reward eligibility, the party is told, and the run is lost (as abandoned) if they were
the last one in. A player offline past the disconnect grace is out of the run the same way in all three
modes: the party is told, and they are sent home when they next log in.

**Leftovers and summons** (dungeons, raids and arenas). Arenas_LD follows the players, not an area:
whatever a run player spawns during the run — Spell Engine summons, arrows and other projectiles, a
tamed wolf, a Saint's Dragons dragon, a horse, items they throw — is tagged with that run
(`arenas_ld_run_owned:<run id>:<owner>`; a summon's own arrows count as its player's). Run mobs and
minions, armor stands, item frames, paintings, display entities and NPCs_LD NPCs never are; nothing
needs setting up. When the run is over for a player (it closes, or they leave alone: `/exit`,
hardcore death, disconnect expiry), they are sent home first, then:
- **Spell Engine summons and projectiles are removed**, except a thrown trident (or any other
  one-of-a-kind projectile its owner could pick up), which goes back like an item.
- **Pets are never deleted**: they are teleported to their owner. An offline owner's pet stays where
  it is and comes over when they join again or the next time it loads.
- **Thrown items go back** into the thrower's inventory (or at their feet when it's full); an offline
  thrower's items wait the same way.

Anything whose chunk wasn't loaded at that moment is handled the same way when it loads, unless its
owner is in that very run again. When a run starts, the party's Spell Engine summons left within 48
blocks of where they landed by an earlier run are removed (real pets stay). Each cleanup is logged
with counts by type, e.g. `[Arenas] Run cleanup (<activity id> <instance>, <player>): removed
{minecraft:arrow=3}, returned 1 pet(s), returned 2 item stack(s)`.

### Difficulty tiers

Four tiers per Dungeon Controller — Easy, Normal, Hard, Nightmare — each its own tab on the admin
screen. A tier's settings are **snapshotted onto a run at start**, so editing one mid-run does not
affect runs already going.

| Setting | Easy | Normal | Hard | Nightmare | Admin range |
|---|---|---|---|---|---|
| Health multiplier | 0.75 | 1.0 | 1.5 | 2.5 | step 0.25, 0–100 |
| Damage multiplier | 0.75 | 1.0 | 1.5 | 2.5 | step 0.25, 0–100 |
| Dungeon time | 600 s | 600 s | 600 s | 600 s | step 30, 1–86400 |
| Tier availability | enabled | enabled | enabled | enabled | toggle (hides it from the lobby picker) |
| Currency reward | 0 | 0 | 0 | 0 | free text, ± steps of 10, 0–1000000000 |
| Skill XP per win | 100 | 100 | 100 | 100 | step 10, 0–1000000 |
| Commands on win | none | none | none | none | up to 8, each up to 256 chars |

Every tier's **per-player loot table** starts unset; the admin screen offers a picker of the server's
loot tables. **Commands on win** sit under the reward fields as a list: each row has a ✕ to remove it,
and a text field with **Add** below appends one (a leading `/` is dropped). Like every tier field they
are saved with the tier's Apply button. See [reward commands](#rewards-and-loot) for how they run.

The **health multiplier** scales every mob's max health, boss included: the value of the spawner's
`minecraft:generic.max_health` attribute row or, without one, the mob's own max health (since 4.62.5; before
that a spawner without the row spawned unscaled, the same on Easy and Nightmare).
The **damage multiplier** scales damage players take, filtered by the config option
[`dungeon_damage_source_filter`](#config). On top of it, the General tab's **Mob HP per extra player**
(percent, step 5, 0–1000, default 0 = off) gives `1 + (players - 1) × scale`, frozen at run start, so a
solo party is always 1.0 and people leaving mid-run do not weaken the mobs.

**Leaderboards**: one per tier, fastest run time, each player's best only, top 10. They live in the
controller's block entity, so breaking the block destroys them.

### Dungeon Controller General settings

| Field | Default |
|---|---|
| Dungeon name (shown in invites and hubs, max 48 chars) | — |
| Activity id (unique, see [Activity ids](#activity-ids-and-the-entry-gate)) | generated, e.g. `arenas_ld:dungeon_old_crypt` |
| Cooldown | 300 s |
| Close timer | 30 s |
| Max party size | 4 (the server accepts 1–16; the admin stepper goes to 64 and anything above 16 is silently rejected) |
| Invite expiry | 30 s |
| Respawn time | 40 ticks (step 10, 0–12000) |
| Death time penalty | 10 s (step 1, 0–600) |
| Mob HP per extra player | 0 % |

Disconnect grace and the lobby offline timeout both default to 5 minutes and have no field.

**Several admins at once.** This applies to every controller admin screen (dungeon, raid, arena). A save sends
only the fields you changed. Every open admin screen then takes the new values into the fields nobody there is
editing; unsaved edits stay, in every tab. A tab with unsaved edits shows "•". If someone else saved a field you
are editing, your value stays and the tab shows ⚠. The footer then names who saved and shows their value. Saving
overwrites theirs; **Use theirs** drops yours.

## Arenas

Endless waves. Two blocks: an **Arena Controller** (lobby, queue, instance pool, leaderboard, and the
per-tick driver for every run) and one or more **Arena Spawners**, each one physical arena room holding
its geometry, timing, cadence, mob list and per-wave loot. Arenas have **no difficulty tiers** — the
lobby screen has no tier picker and difficulty comes entirely from per-wave and per-player scaling.

Arena mobs need no spawn positions: regular mobs are placed procedurally on a random ring around the
spawner block between *Spawn distance* and *Battle radius − 2*, at a y from the spawner's up to +5,
requiring solid ground, no collision and no liquid, with up to 10 attempts before falling back to one
block above the spawner. Bosses spawn at the spawner's own x/z.

Entry puts players in **Adventure**. Enable **Survival mode** on the Arena Spawner for an instance built around vanilla placing or breaking. Arenas_LD does no
block protection of its own, so arena players can mine and build inside your arena; only the mod's own
nine blocks are unbreakable. Claim the arena in your protection plugin, or build it out of blocks you
do not mind losing.

### The wave loop

A prepare countdown, then wave 1, 2, 3… Clearing every mob of a wave chats "Wave N cleared!", pays that
wave's loot, heals and repairs the party, revives everyone who went down, and starts a between-wave
pause. Every wave start clears all dropped items within the battle radius.

**Archetype is chosen per wave by cadence, first match wins** — boss, then objective, then elite, then
horde. They do not stack: with the defaults (5 / 7 / 3) wave 15 is a boss wave, not an elite one.

| Archetype | Cadence default | Mobs spawned |
|---|---|---|
| **Boss** | every 5 | exactly one boss, no regular mobs |
| **Objective** | every 7 | `base` |
| **Elite** | every 3 | `max(1, base/3)`, at a hardcoded 1.6× scale |
| **Horde** | the fallback | `round(base × 1.5)` |

where `base = 5 + wave/2 + 2 × (active players − 1)` (integer division). A cadence of 0 means never.
**Boss** is skipped unless at least one mob has the BOSS toggle on *and* is valid for that wave;
**Objective** is skipped if all three objective toggles are off — either falls through to the next
archetype silently.

Each mob row is valid for a wave when `minWave ≤ wave ≤ maxWave`. Regular mobs are picked one at a time
by weight; a boss wave picks one boss uniformly at random.

### Objective waves

One type is drawn uniformly at random from the spawner's enabled list (all three on by default).

- **Hold the zone** — at least one active player must stay within `max(3, spawnDistance / 2)` blocks of
  the spawner for the whole wave; the instant nobody is inside, it fails. The edge is drawn once a
  second as a ring of particles.
- **Nobody goes down** — fails the moment any party member goes down. It does not track ordinary
  damage.
- **Slay the marked target** — the first regular mob of the wave is marked and glowing; killing it
  clears the wave at once and discards the rest. It cannot appear on a boss wave.

Failing one is announced in red and **forfeits that wave's loot and the heal/repair bonus** — downed
players are still revived. A failed objective is a resource loss, not a wipe.

### Scaling

Three multipliers stack on every attribute a mob row configures — not just health, despite the setting
names, so attack damage and movement speed grow with them too. A mob without a `minecraft:generic.max_health`
row gets them on its own max health (since 4.62.5):

- **Per player**: `1 + (party size at run start − 1) × hpScalePerPlayer` — the admin's *Mob HP per extra
  player (%)*, default 10 %. Frozen at run start.
- **Per wave, linear**: `1 + (wave − 1) × hpScalePerWave` — the admin's *Mob HP per wave (%)*, **default
  0 = off**.
- **Per wave, compounding**: `(1 + attributeScale)^(wave − 1)` — the spawner's *Attribute scale per
  wave*, default 0.1 (+10 % per wave).

**Bosses get only the per-player and per-wave-linear part** — not the compounding scale, not the elite
multiplier. With *Mob HP per wave* at its default 0, a wave-50 boss is exactly as strong as a wave-5
boss while the regular mobs around it have grown enormously. Raise that setting, or give bosses high
attribute values, if bosses should keep up.

The party's **mob count** uses the live active-player count each wave, up to 64 wave mobs, while the HP multiplier is frozen
at run start — players dropping out reduce how many mobs spawn, not how tough they are.

### Waves, timing and the wave-clear bonus

Each wave's clock is `waveTimer + (wave − 1) × additionalTime` seconds, plus `bossWaveAdditionalTime`
if a boss spawned. A zero wave clock means no time limit. A zero intermission starts the next wave
without a wait. With a longer intermission, every standing player can click **Ready for next wave**
in chat to continue early.

| Arena Spawner setting | Default |
|---|---|
| Battle radius | 64 |
| Spawn distance | 8 |
| Attribute scale per wave | 0.1 |
| Wave timer | 120 s |
| Added time per wave | 5 s |
| Time between waves | 10 s |
| Arrival grace | 3 s (0–3 s) |
| Boss wave bonus time | 60 s |
| Boss / Elite / Objective wave every N | 5 / 3 / 7 |

On each cleared wave with the objective intact, every standing participant heals `maxHealth × pct` and
has all four armor pieces plus both hands repaired by `maxDamage × pct`, where `pct = min(1.0, wave/100)`
— so the bonus grows 1 % per wave and is a full heal and full repair from wave 100.

**Downed players revive only between waves.** A lethal hit makes them a full-health spectator with
"You're downed. You'll revive next wave.", and the wave clock loses the death penalty; they come back
in the instance’s configured game mode at the closest respawn point (or the entrance) when the wave is cleared. There is no
mid-wave respawn timer — the admin screen's *Respawn time (ticks)* is stored but never counted down in
an arena. If everyone is down at once, the run ends as a wipe first.

**Leaving and coming back** within the disconnect grace (5 minutes) never costs the place in the run, and never heals or
revives (4.63.8):

| You come back | What happens |
|---|---|
| between two waves, or while nobody else stands | in at once, with the health you left with |
| after the whole party was away (the run held still) | the same, for everyone who stood |
| after a server stop or crash | everyone is in at once, with full health, also who was down |
| in the middle of a wave others are fighting | you watch, and stand up when the wave is cleared (hardcore: in at once) |
| and you were down when you left | still down until a wave is cleared |

When the last one standing drops while a friend is down, the run waits for them: the wave goes on with its clock, and the
next wave doesn't start without them.

### How an arena ends

**COMPLETED** when *Max wave* (default −1 = endless) is reached, otherwise **WIPED**, **TIMEOUT**,
**ABANDONED** (nobody online), or **FORCED** (the spawner block was broken mid-run). Every outcome pays
the same end-of-run summary as long as one wave was started. **In hardcore** each player gets it when they fall, once, for
the waves cleared by then, and their wave goes on the leaderboard (4.63.8; before, the dead got nothing). `/exit`, being
away too long and no cleared wave pay nothing.

```
currency = round(currencyBase × Σ w^currencyExp)   for w = 1..waves completed
xp       = round(xpBase      × Σ w^xpExp)
```

Both default to base 1.0 and exponent 1.5, and both double in hardcore (XP gets +25%). The Arena Admin screen edits
them as four free-text fields under *Reward Curve (base x sum of wave^exp)*.

The leaderboard is a single top-10 list keyed by **deepest wave reached**, each player's best only.

### Arena Controller settings

| Setting | Default |
|---|---|
| Name (shown in hubs, max 48 chars) | — |
| Activity id (unique, see [Activity ids](#activity-ids-and-the-entry-gate)) | generated, e.g. `arenas_ld:arena_pit` |
| Max party size | 10 (clamped 1–20) |
| Max wave | −1 (endless) |
| Close timer | 30 s |
| Instance cooldown | 6000 ticks (5 min) |
| Respawn time | 6000 ticks — unused in arenas, see above |
| Invite expiry | 600 ticks (30 s) |
| Death time penalty | 200 ticks (10 s) |
| Mob HP per extra player | 10 % |
| Mob HP per wave | 0 % |

The reward curve is edited on the same screen. Disconnect grace and the lobby offline timeout are
persisted at 5 minutes each but have no field.

**Mind the entrance.** Respawn points are stored as offsets from the **spawner** but resolved into the
**entrance's** dimension, so keep the entrance in the same dimension as the arena; and an arena whose
entrance was never set teleports the party to the spawner's coordinates in the **Overworld**, so
always set one. Separately, the spawner's *Highlight mobs at N seconds left* field is saved and synced
but read by nothing, so it does nothing today.

## Raids

One scripted boss fight for a party. A **Raid Controller** owns the lobbies, queue, instance pool,
tiers and leaderboards; a **Raid Boss Spawner** is a passive block describing one room — which mob the
boss is, its attributes and equipment, where it spawns, where the party enters, and where downed
players come back. Entry puts players in **Adventure** mode and announces the raid to the whole server.

Raids have **no rooms, no doors, no waves and no adds**: the run creates exactly one entity and nothing
in the raid code spawns anything else. There are no boss phases either — the lifecycle is
STARTING → RUNNING → CLOSING → DONE at the run level only.

**The boss's chunk stays loaded.** A running raid holds chunk tickets (owned by its instance, not
saved, taken again on the first tick after a restart) on the spawner's chunk, the entrance chunk and
the chunk the boss was last seen in, in the boss's dimension. The boss's position is noted once a
second (and saved with the run) and the ticket moves with it, so a boss that wanders far from the
spawner or below it is not unloaded when the party is downed (downed players are spectators, which
may not load chunks). If the boss still can't be found, the raid **waits** instead of losing: it
takes a ticket on the boss's last-known chunk and pauses the timer until the boss is loaded again.
It is lost ("Boss entity disappeared") only when that chunk has its entities loaded and the boss
stays missing for 5 seconds, or after 30 seconds in all. The tickets are given back when the run ends.

**No leftover bosses.** Whatever ends a raid (win, loss, `/exit` by everyone, staff force-end), its
boss is discarded if it is loaded, and its minions go with it. A boss that wasn't loaded then is
cleaned up by the next fight in that instance: when a battle starts, and every 5 seconds while it
runs, mobs of the boss's type that were spawned by a run (they carry the run-mob tag) and are no
raid's current boss are discarded within 96 blocks of the spawner horizontally and 64 up or down.

The **Raid Boss Spawner screen** holds only a mob id (with an entity dropdown), a read-only count of
linked respawn points, **Attributes**, **Equipment** and **Save**. Everything numeric lives on the
controller's tier tabs. A fresh spawner is a `minecraft:zombie` with `minecraft:generic.max_health` 300
and `minecraft:generic.attack_damage` 15.

### Boss gear and attributes

The shared **Attributes** editor is a list of attribute id + value rows (values are absolute, not
multipliers). **Save** applies without closing, so you can keep editing; **×** or **Esc** goes back
to the spawner screen that opened the editor — the same back-navigation the Equipment editor and the
room's Rewards screen use. The shared **Equipment** editor has six ghost slots — Head, Chest, Legs, Feet, Main Hand,
Off Hand — each with its own 0–100 % spawn chance rolled independently, plus an **Enable drops**
toggle. Clicking a slot with an item on the cursor stamps a template without consuming your item.

**Configured gear never drops** — its drop chance is forced to 0. *Enable drops* controls something
else: the mob's own natural loot table (bones, rotten flesh…), canceled when it is off.

On spawn the boss is healed to full, marked persistence-required (and protected from vanilla mob
conversions), and put on a no-friendly-fire team.

### Extra mob data and splitting mobs (4.30.0)

Every summon (dungeon mob spawner, dungeon boss spawner, raid boss spawner, and each row of an arena
spawner's mob list) can carry **extra mob data**. In a spawner screen it's the **Extra data…** button; in the
arena spawner it's the `{}` button on each mob row, saved with the list.

- **The data** is SNBT, merged into the mob before its attributes, equipment and run scaling, which still
  apply on top. It works as with `/summon`: `{Size:3}` is a size-4 slime or magma cube. `Pos`, `Motion`,
  `Rotation`, `UUID` and `Passengers` in it are ignored. Invalid SNBT isn't saved.
- **Splitting mobs:** when a run slime or magma cube (any slime-like mob) dies, its split parts stay in the run.
  - **Status:** they're run mobs on the same team, with the same run effects and run stats. A part of a boss
    is a boss too.
  - **Clearing:** they hold up the room, wave or raid until they die, and the run's cleanup takes them.
  - **Timing:** a dying slime keeps its room, wave or raid open until its parts appear, at the end of its
    death animation.
- **Part strength:** a part's max health is the parent's × (part size ÷ parent size)², and its attack is the
  parent's × (part size ÷ parent size). Both are then multiplied by the **split part strength** percent, which
  shows only for slimes and magma cubes. The default is 100.
  - For example, a size-4 slime with 400 HP and 20 attack splits into size-2 parts of 100 HP and 10 attack at
    100%, or 50 HP and 5 attack at 50%.
  - Other attributes are copied from the parent. Speed and armor stay as vanilla sets them for the part's
    size.
- **One boss bar:** a splitting boss or room miniboss and all its parts share the HUD's boss HP. The bar counts
  the whole tree: each part's health plus every part it could still split into (vanilla makes 2–4; 4 are
  counted). It only goes down, and reaches 0 with the last part. If fewer than 4 parts spawn, the bar drops a
  step at the split.
- **A raid boss that splits:** the raid is won only when the last part dies. Arena waves have no boss bar, so
  there the parts simply count as wave mobs.
- **Slime minions:** a slime spawned as a minion by another boss splits into minions as before.

### Tier scaling

| Setting | Easy | Normal | Hard | Nightmare |
|---|---|---|---|---|
| Health multiplier | 0.75 | 1.0 | 1.5 | 2.5 |
| Damage multiplier | 0.75 | 1.0 | 1.5 | 2.5 |
| Run time limit | 600 s | 600 s | 600 s | 600 s |
| Skill XP per win | 100 | 100 | 100 | 100 |
| Boss regeneration per player | 0 | 0 | 0 | 0 |
| HP scale per player | 0.10 | 0.10 | 0.10 | 0.10 |
| Loot table / currency | — / 0 | — / 0 | — / 0 | — / 0 |
| Commands on win | none | none | none | none |

- **The health multiplier scales the boss's max health:** its configured `max_health` row or, without one, the
  mob's own max health (since 4.62.5; before that, deleting the row turned HP scaling off).
- **The damage multiplier is applied once** (4.36.3; before that it was applied twice, so a tier hit × its
  multiplier squared): every point of damage a participant takes is × the tier, and the boss keeps its
  configured `attack_damage`. Unlike dungeons, the raid path has no damage-source filter, so fall damage,
  fire and drowning are multiplied too.
- **HP scale per player**: `1 + (players − 1) × hpScalePerPlayer` — at the 0.10 default a 4-player party
  faces +30 % boss HP. The stepper allows −0.99 to 10.0 in 0.05 steps, so it can shrink the boss too.
- **Boss regeneration per player** (`regenerationPerPlayer`, 4.37.0): HP per second for each player still
  in the run (downed ones too), healed every 100 ticks (5 seconds) in one go, for as long as the run is
  RUNNING. A 4-player party at 3 HP/s heals the boss 60 HP every 5 s. The old flat `regeneration` (HP per
  5 s) is no longer read: a controller that had it regenerates nothing until this is set.

The HUD shows "Defeat the boss", the countdown and the boss's remaining HP as a whole percentage
(rounded up, so it never reads 0 % while the boss lives). A tier time limit of 0 makes the run untimed
and hides the bar — though the admin stepper's minimum is 1 second, so that state cannot be configured
through the screen.

**Winning** is simply the boss no longer being alive; it pays the tier's loot, currency and skill XP (×2 loot
and currency, +25% XP in hardcore), runs the tier's [commands on win](#rewards-and-loot)
(edited in the tier tab like the dungeon's), and records the run time on that tier's top-10
leaderboard. **Losing** is the timer expiring, the boss vanishing, or everyone being eliminated; the
boss is despawned and nothing is paid.

Downed players drop to 1 HP as spectators and return in Adventure at the nearest respawn point
(or the entrance) after the controller's respawn time. In hardcore, a lethal hit puts them out at once: they
spectate the party without respawning, are revived and rewarded if it wins, and the raid is lost when everyone is out.

A player who disconnects in the fight costs the party the death time penalty, waits out a respawn when they are back, and
is removed with nothing past the usual grace window (5 minutes); for arenas see
[Waves, timing and the wave-clear bonus](#waves-timing-and-the-wave-clear-bonus). **With one life each** (hardcore raids and arenas, and
every raid with Prisms_LD) it costs no time, and back in time they stand at the respawn point with the health they left
with. Until 4.63.4 hardcore players had only 60 seconds.

### Raid Controller settings

The General tab, alongside the four tier tabs above.

| Field | Default |
|---|---|
| Raid name (shown in invites and hubs, max 48 chars) | — |
| Activity id (unique, see [Activity ids](#activity-ids-and-the-entry-gate)) | generated, e.g. `arenas_ld:raid_dragon` |
| Cooldown | 300 s (step 5, 0–86400) |
| Close timer | 30 s (step 5, 0–86400) |
| Max party size | 10 (clamped 1–20; the admin stepper goes to 64, values above 20 are clamped down) |
| Invite expiry | 30 s (step 5, 1–86400) |
| Respawn time | 1200 ticks = 60 s (step 20, 0–1200000): downed players come back together this often — the only General field in ticks |
| Death time penalty | 10 s (step 1, 0–600) |

The post-run instance cooldown is the **COOLDOWN** setting (300 s by default); it also feeds the queue's wait
estimate. Tier availability
works as for dungeons: disabled tiers can't be picked in the lobby and Start re-checks the selected one.

## Lobbies, parties and instances

All three systems share one player-facing flow. Right-click a controller — no permission needed — and
you get a four-tab screen: **LOBBIES**, **MY LOBBY**, **LEADERBOARD**, **INVITES** — the first,
second and fourth carrying a live count. The raid and arena screens add a strip of instance pills
above the tabs (FREE green, RUNNING amber, COOLDOWN red with seconds left); the dungeon lobby screen
has no instance strip, so its pool is only visible on the admin screen.

- **Create Lobby** makes one owned by you — hardcore off, PUBLIC, defaulting to Normal difficulty
  (or the first enabled tier when Normal is disabled; with every tier disabled no lobby can be
  created). Disabled tiers can't be picked, and Start re-checks the selected tier in case an
  admin disabled it while the lobby was forming. The same rules apply to raid lobbies.
- **Visibility**: PUBLIC (a JOIN button), FRIENDS (a REQUEST the owner accepts or declines), PRIVATE
  (invisible in the browser, invite only). FRIENDS has no actual friend system behind it — the only
  difference is the request step.
- **Invites** are owner-only and expire with the controller's invite expiry (default 30 s). An invitee
  also gets a chat line naming the content, the tier and a red hardcore warning, with clickable
  **[Accept] [Decline] [Open]** — no screen needed.
- **Ready** is per member and chats "<name> is ready (2/4)." to the party with a clickable toggle.
- **Only the owner starts**, and the button is disabled unless everyone is ready and online. Ownership
  transfers automatically if the owner leaves with members remaining; leaving alone disbands.
- **Hardcore** is the built-in run modifier `hardcore_run` ("Hardcore run"), switched on in the lobby's run
  modifier list like the others (since 4.20.0; before, a separate switch). One life each, as described above;
  rewards: loot rolls and currency more ×2, XP increased +25%, on every payout of the run (wins, dungeon rooms,
  arena waves and summary). The lobby and run stay "hardcore" (`hardcoreEnabled()`, the HUD tag, the invite
  warning) while a picked modifier has `effects.one_life`. Lobbies and runs saved with the old hardcore flag
  load with `hardcore_run` picked.
- **One activity at a time.** A player already in any Arenas_LD run is flagged busy through BusyLib and
  cannot create, join, request or accept. Without BusyLib every busy check silently returns false.
- **One lobby at a time** (4.21.0). Creating or joining a lobby (also by an accepted invite or join request) takes
  the player out of the lobby they were in, in any dungeon, raid or arena, once the new lobby has accepted them:
  ownership passes to another member, or the old lobby closes when they were alone. Chat: "You left the lobby
  <activity>." A run in progress (or BusyLib busy for another reason) still blocks.
- **Lobby badge.** While in a lobby (not yet in its run) the HUD shows "Lobby: <activity> (2/4, 1 ready)",
  top-left by default; `lobby_badge` in `config/arenas_ld-client.json` is `top_left`, `top_right` (under the
  effect icons) or `hidden`. With the chat open, clicking it opens the lobby's screen; `/arenasld lobby open`
  (no arguments) does the same from anywhere, and so can the hub through `ArenasApi.openOwnLobby`.
  (4.47.0) A dungeon or raid lobby waiting for an instance gets a second line, "#2 in queue"; when an instance
  frees up and it is the lobby's turn, a green "Your turn: Start (0:17)" counts down the 20 s before the turn passes
  to the next queued lobby (no timer when no other lobby waits), with one ping when the turn comes.
- **Run timer warnings** (4.47.0, both HUD looks). On a run clock of a minute or longer the digits turn amber in the
  last minute (at most the last 25%) and pulse red in the last 15 s (at most the last 10%). A jump of more than 2 s
  against the local countdown, such as a death penalty, flashes "−0:30" (red) or "+0:15" (green) by the timer; a new
  phase (next arena wave, the return-home countdown) does not. `run_timer_tick` in `config/arenas_ld-client.json`
  (`off` by default, `on`) adds a soft tick each second in the red zone.

**Instances.** Each linked spawner block is one instance — one physical copy of the content, so several
parties can play it at once. A run claims the first instance that is idle, off cooldown and not queued
for removal, so the admin screen's pool order is the order instances are handed out. Removing an
instance mid-run queues the removal until the run finalizes ("Instance is running. Removal queued until
run finalizes."); pressing the button again cancels it.

**The queue.** With every instance busy, a lobby is queued and told its position and an estimated wait
(the soonest instance's remaining run time plus its cooldown). Dungeons and raids then **never
auto-start**: when an instance frees, the front lobby gets a clickable **[Start]** and 20 seconds of
priority before it rotates to the back with "priority lost" and the next lobby is offered the slot.
A lobby leaves the queue with **Leave Queue** (raids, arenas) or when a member takes back "ready" (dungeons, 4.63.8).
**Arenas are the opposite** — the front queued lobby is promoted and launched automatically.

**Runs keep ticking while nobody is nearby.** Each controller force-loads its own chunk, at every
server start too, so runs saved in it come back after a restart. Only breaking the controller lets
go of that chunk, unless another controller shares it. A running **dungeon** also keeps its
instance's chunks and the entrance chunk (in its own dimension) loaded, with tickets that belong
to that run alone. They are let go when the run ends, even if the rooms were edited meanwhile, and
they never clear another run's chunks or an admin `/forceload`. A running **raid** holds the
same kind of tickets on its spawner's chunk, the entrance chunk and the chunk the boss stands in,
which follows the boss as it moves (see [Raids](#raids)). Arena runs keep only their controller's
chunk loaded, so keep arena instances inside an area that stays loaded.

**Who is in which run** is kept in one index that damage scaling, downs, item and block rules and
reconnects all read. A raid or arena player is found again as soon as the controller holding their
saved run loads (at server start), not only after the run's first tick. Every 10 seconds (every second
with `debug_logging`) the index is checked against the controllers; a server log warning starting with
"Run index:" means a player had been missing from it and was put back. Report it if you see one.

**The run HUD** replaces vanilla boss bars entirely (they are suppressed while it is up): a dark panel
at the top with a large MM:SS countdown, a red *Hardcore* tag, an objective line, and an optional
boss/protect health strip. It counts down locally between server updates and hides itself after 4
seconds of silence. Objective lines include "Explore • Rooms cleared: 2/7", "Fight starts in 3 s",
"Wave 2/3 • Enemies left: 4", "Protect the target • Enemies: 4", "Survive: 1:20", "Prepare for battle",
"Wave 4 • Enemies: 12", "Defeat the boss", and "Returning home — /exit to leave now".

**Players bring their own gear.** No inventory is stored, taken or handed back on entry or exit —
only game mode, health, status effects (wiped when leaving a dungeon or arena; a raid keeps them)
and the scoreboard team change.

**Run mates are allies.** Every dungeon, raid and arena run puts its players on their own
no-friendly-fire scoreboard team (`ald_d_*`, `ald_r_*`, `ald_a_*`) — even strangers from a PUBLIC
lobby — so where PvP is on they still can't hurt each other, and combat mods that check scoreboard
teams first (Spell Engine area effects, Better Combat sweeps) treat them as allies. Mobs stay on their
own team. Leaving the run (any way: exit, death-out, disconnect expiry, the end) gives each player back
the team they had before, even after a restart or while offline. A player is never put on, or given
back, Arenas_LD's mob teams `arenas_ld` / `arenas_dungeon` — anyone found on one at login is taken
off it, since that team would make every run mob their ally.

**Downed players watch their party.** A downed player in a dungeon, raid or arena run is a spectator,
but not a free one. Their camera is put on the nearest standing teammate of the run (one in the same
dimension first), with an action-bar hint "Watching <name> — sneak to switch". Sneaking switches to
the next teammate instead of leaving the camera. The spectator menu's teleport and clicking an entity
only work on a standing teammate, and only switch the camera. Anything else (other players, other
instances, mobs) is refused with "While downed, you can only watch your party." When the watched
teammate goes down, leaves, logs out or changes dimension, the camera moves to another one. With
nobody left standing the camera is the player's own, held near where they went down: a downed
player farther than [`downed_spectator_radius`](#config) blocks from that spot, or in another
dimension, is put back on it (checked every 5 ticks). This lasts from going down until they respawn,
leave (`/exit`, hardcore, disconnect expiry) or the run is finalized, so it covers the exit timer too.
A player who logs out downed is held again on reconnect, on the same spot. Normal spectators and
admins are not affected. All of this is server-side.

**Bosses that summon minions.** Mobs that a run mob (a boss or a wave mob) spawns by itself become
its **minions**. That covers a vanilla Evoker's Vexes, a Bosses of Mass Destruction lich's phantoms,
and your own bosses' adds. Arenas_LD spots them in two ways:
- a mob added while the run mob is acting: its tick (scheduled attacks it runs from its tick
  included), vanilla's damage code (`LivingEntity.hurt`, and a zombie's reinforcements), or a
  projectile it shot;
- a mob whose owner is the run mob.

A minion:
- is a run mob too: it doesn't despawn, convert or break blocks;
- is on its summoner's team, so it doesn't hurt the boss or other mobs;
- gets its summoner's health and damage scaling (difficulty tier, party size, arena wave), unless
  the summoner's spawner has **Scale minions** off (the button in every spawner's editor). Turn it
  off for a boss that already scales its own minions from its stats;
- drops no loot and no experience;
- never holds up a room, wave or raid;
- **vanishes when its summoner dies** or is cleaned up (room reset, run end). A minion's own minions
  belong to the same top summoner.

Nothing is spawned for a top summoner that is already dying. A slime doesn't split, and a boss's
death summons don't appear, since they would vanish with it at once. A dying minion's own spawns are
still minions of the top summoner. A mob owned by someone else, such as a player's pet or summon, is
never adopted, and nor is a mob converted during the boss's turn (a villager it killed).

A boss written in your own mod should do one of these:
- spawn from its tick (check its health there);
- set itself as the minion's owner;
- wrap the spawn in `ArenasApi.spawnAsMinions` (see [API.md](API.md)).

Spawning from its own `hurt` override, outside `super.hurt`, is not recognized on its own.

What is restricted is a config
[item blacklist](#config) (blocked on use in air, on a block and on an entity, with a red action-bar
message) and a config effect blacklist stripped every tick.

Quirks worth knowing: a dungeon lobby is **deleted** when its run starts, while raid and arena lobbies
stay as IN_RUN — so a dungeon party in progress is not in the lobby list. The lobby list draws at most
6 lobbies and the member list at most 5 rows. There is no minimum party size anywhere: a lobby of one
can start any run. And "Leave Queue" on the raid and arena screens leaves the whole lobby, not just the
queue.

## Activity ids and the entry gate

Every Dungeon, Raid and Arena Controller is one **activity** with a stable id, for other mods to list
and open (Eden_LD's Activities tab is built on it). Arenas_LD is a standalone mod and works the same
without any of them; whatever a hub shows about an activity — whether it's listed, its card art, level
requirements — the hub keeps itself, keyed by the id.

- **The id** is set on the admin screen's General tab (the arena's single settings page) — a resource
  location such as `arenas_ld:crypt`; type just `crypt` and the `arenas_ld:` namespace is added.
  Lowercase letters, digits and `_ - . /` only, and unique on the server: taking an id another
  controller already has is refused with the controller's location in chat. A controller without one
  gets a generated id on its first tick — `arenas_ld:<type>_<name>`, or `<type>_<x>_<y>_<z>` when the
  name has no Latin letters — and a controller from an older save also logs a warning about it. Set a
  real id before a hub stores it anywhere (unlock records, configs): hubs key everything by id.
- **Copying a controller** (a structure block, a schematic) copies its saved data, id included. The
  copy is recognized on its first tick: it gets its own id and keeps the settings (name, timers, tiers),
  but starts with no instances, lobbies, queue, invites, runs or leaderboard — those belong to the
  original — and the log says so. Link the copy's own instances. A copy made before 4.5.0 had no id
  to give it away and can't be told apart.
- **Ctrl+pick-block** (creative) copies none of that: the client doesn't hold a controller's settings, so
  since 4.47.0 a controller placed from an item with block data starts blank, and the placer is told.
  Copy a configured controller with a structure block, WorldEdit/Axiom or `/arenasld activity preset`.
- **Arena names**: arenas have a name field too (next to the id), used in chat and by other mods.
- **Breaking a controller** removes its activity. The id index lives in
  `<world>/data/arenas_ld_activities.dat`, so hubs list every activity even when its chunk isn't
  loaded; `/arenasld activity forget <id>` drops an entry whose block was removed by a tool that
  skipped block updates. It is refused while the controller is still there (it used to drop a live
  controller's entry too, which then vanished from hubs until the next restart): break the block
  instead.

**The entry gate.** A hub registers a gate (see [API.md](API.md)) that may refuse a player with a
reason, which is shown as is (Eden_LD sends text like "🔒 Lv 25+"). With no gate registered nothing
changes. A hub can also label the requirement (`registerEntryRequirement`, 4.16.0): players who meet it
then see it in green under each difficulty they may pick, and in the arena lobby header. It is asked:

| When | Who must pass | For which difficulty |
|---|---|---|
| Opening a lobby screen — right-clicking the controller, the chat **[Open]** button, a hub | the player | the activity itself |
| Creating a lobby | the owner | Normal, else the first enabled tier the owner may enter |
| Changing the lobby's difficulty | the owner | the new one |
| Joining, requesting to join, accepting an invite; an owner accepting a request or sending an invite | the joiner (the owner hears why when it's someone else) | the lobby's |
| Starting a run, and an arena queue launching on its own | **every** online member — the refusal names each one and why | the lobby's |

Every difficulty check asks about the activity itself first, and arenas have no tiers, so every arena
check is for the activity itself. On the dungeon and raid lobby screens a difficulty the viewer may not
pick is dimmed with the reason under it, and lobbies (and invites) for such a difficulty show the reason
instead of Join / Request / Accept. Open screens are re-checked every 2 seconds, so a level-up unlocks
them without reopening.

**Opening from anywhere.** A hub can open an activity's lobby screen for a player in any dimension, at
any distance — the same screen the block opens, kept open until closed. Lobby actions from it reach
the right controller, and an arena's lobby screen now comes from the server, so it works without the
controller's chunk on the client. Admins can do the same with `/arenasld activity open <id> [players]`.

**Staff tools.** A hub's moderation screen can do the admin side by id too (see [API.md](API.md#admin)):
- **Open the admin screen** from anywhere, the same one `/arenasld admin` opens. Operators (level 2)
  only, and it closes if they are deopped. Opened remotely it stays open at any distance; opened
  with `/arenasld admin` it closes once you walk more than 16 blocks off.
- **Teleport to the controller**: the closest free 2-high spot on solid ground within 3 blocks (no
  liquid, fire or other harmful block), else on top of the controller, facing it. Refused during a
  run or while BusyLib marks the player busy.
- **Status**: every instance (free, running, cooling down, waiting to be unlinked), the runs going on
  (players, a short phase such as "Room 3", "Boss 42%" or "Wave 4/10", time left), open and queued
  lobbies, and setup warnings: generated id, no name, no difficulty enabled, no instance linked,
  controller gone or not loaded. It never loads a chunk, so a hub can poll it.
- **Rename** it, **end its runs** (as `/arenasld activity stop`) and **forget** a stale entry.

## Rewards and loot

Rewards are shown as an animated popup under the run HUD — item cards in their rarity frames, tagged
`inbox` or `dropped` when the item did not fit, then a currency line and an XP line. A room reward's
status effects get cards of their own, split off with `Items:` / `Effects:` captions: the effect icon
in a frame colored by category (beneficial green, harmful red), the level as a numeral on the sprite
(Regeneration **II**), and the duration below (`5:00`, or `∞`). Headings read
Dungeon Reward, Room Cleared, Raid Reward, Wave Reward or Arena Reward. The popup holds for about
12 seconds — but entering the next room dismisses it (and anything queued behind it) at once, so a
bonus room's reward never clutters the screen once a fight is starting.

**Loot tables roll with the player's luck** (the `generic.luck` attribute — Luck effects, gear
and mods that raise it), so luck-weighted entries and quality behave as they do in chests and
fishing. A winner who is offline at the end rolls with no luck.

**Where a reward actually lands**: into the player's inventory first; overflow to the Economy_LD inbox
when that mod is present, otherwise dropped at their feet. A winner who is offline gets everything
through the inbox — without Economy_LD those items are logged and lost. Currency goes to the wallet
when online and to the claimable inbox when offline, and is a no-op without Economy_LD. Skill XP is
granted only when `puffish_skills` is loaded.

| Level | What it pays | When |
|---|---|---|
| **Per room** (dungeon) | loot table, currency, skill XP, status effects, commands | the moment the room clears |
| **Per wave** (arena) | one loot-table row, `rolls` times | each wave a row matches |
| **Per run** (dungeon, raid) | the tier's loot table, currency, skill XP and commands, plus the activity's [reward table](#reward-tables-4470) | on a win |
| **Per run** (arena) | the wave-curve currency and XP summary | on any outcome, win or loss |

**Room clear rewards** are edited from the Room Controller's *Rewards* button into a Room Rewards
screen. Everything defaults to empty, so an untouched room grants nothing. Loot and currency reach
offline players through the inbox; status effects (applied with no particles but a visible HUD icon)
and skill XP require the player to be online. Server-side limits: loot table id trimmed to 256 chars;
at most 16 effects, each 1–3600 s and amplifier 0–9 (shown as level = amplifier + 1); at most 8
commands, each trimmed to 256 chars; currency and XP clamped to ≥ 0.

**Reward commands** (a room's, and a dungeon or raid tier's *Commands on win*) run as the server at
permission level 2 with output suppressed, positioned at the room controller (room) or the boss
spawner (tier win). A command containing `@dungeonplayer` or `@s` runs once per loot-eligible winner
with the placeholder replaced by that player's name (`@s[...]` becomes `@a[name=<player>,...]`, so
selector arguments still work); a command without a placeholder runs once. A command that fails to
parse or throws is logged and skipped; it never breaks the rest of the reward. At most 8 commands,
each trimmed to 256 chars, a leading `/` dropped.

- **Tier win, winner offline**: their per-player commands are queued in
  `<world>/data/arenas_ld_pending_reward_commands.dat` and run when they next join (after any
  pending eject has sent them home), with their current name, positioned at the player. Commands
  without a placeholder are never queued; they already ran once.
- **Room clear**: online players only, nothing is queued (a room clears mid-run).
- Hardcore, [reward modifiers](#reward-modifiers) and [LuckPerms reward perks](#luckperms-reward-perks) don't change commands.
- The reward popup shows loot, currency and XP only. Whatever a command gives is delivered by the
  command itself (`give` puts items straight into the inventory) and does not appear in the popup.

Note the consequence: anyone who can edit a Room Controller or a controller's tiers (operators) can
have arbitrary level-2 commands executed on room clear or a win. Example for a raid:

```
give @dungeonplayer minecraft:diamond 3
tellraw @a {"text":"The Fallen Icon has been defeated!"}
```

**Arena per-wave rows** fire on wave *W* when `W ≥ minWave && W ≤ maxWave && every > 0 && (W − minWave) % every == 0`
— so "every" counts from that row's `minWave`, not from wave 1 (minWave 3, every 5 pays on 3, 8, 13…),
and an `every` of 0 disables the row. A row is either **each** (per-player: rolled separately for every
online participant, delivered to their inventory) or **Shared** (rolled for the party and scattered on
the arena floor). New rows default to per-player rewards. Loose items follow normal Minecraft despawn
rules between waves. Arena mobs suppress natural drops by default, so the reward rows supply wave loot.

### Reward tables (4.47.0)

A data pack can give a dungeon or raid its own completion items, per tier, in a file that lives in the pack repo and
survives a broken or re-placed controller: `data/<namespace>/arenas_ld/reward_tables/<path>.json`. The file pays for
the activity whose id is the file id (`data/falleneden/arenas_ld/reward_tables/frost_crypt.json` →
`falleneden:frost_crypt`), or for every id in `activities`. Without a file nothing changes: the tier config pays as
before. The tier's currency, XP and reward commands always come from the controller; a table only adds items.

```json
{
  "activities": ["falleneden:frost_crypt", "falleneden:frost_crypt_2"],
  "replace_tier_loot": false,
  "pools": [
    {"id": "void_thorn", "tiers": ["nightmare"], "items": [{"id": "falleneden:void_thorn", "count": 1}]},
    {"id": "frost_extra", "loot_table": "falleneden:arenas/frost_extra", "rolls": 1.5, "scaled": true},
    {"id": "rare_core", "tiers": ["hard", "nightmare"], "loot_table": "falleneden:arenas/cores", "chance": 0.1}
  ]
}
```

| Pool key | Default | Meaning |
|---|---|---|
| `id` | `pool N` | the name in the Rewards tab and logs |
| `tiers` | every tier | `easy`, `normal`, `hard`, `nightmare` (`legendary` = nightmare) |
| `loot_table` | none | rolled once per draw, with the winner's luck |
| `items` | none | exact stacks (components kept) handed out per draw; a pool needs `loot_table`, `items` or both |
| `rolls` | 1 | draws per winner, 0 – 64; a fraction is a chance at one more |
| `chance` | 1 | chance (0 – 1) the pool pays at all |
| `scaled` | false | the draws take the run's loot multipliers (hardcore, run modifiers, events, LuckPerms, rental cut) |
| `first_clear` | false | pays each player once per tier: skipped once it has paid them on that tier |
| `weekly_limit` | 0 (none) | pays each player at most this many times per week (Monday 00:00, server time zone) |
| `pity` | 0 (off) | after this many completions in a row that paid the player nothing from the pool (chance failed or the draws rounded to none), the next one skips `chance` and pays at least one draw |

- **Unscaled by default**: a guaranteed chase item stays one item on a hardcore run and for a rental player. A
  `scaled` pool takes only the "more" / "increased" loot multipliers; flat "+N rolls" bonuses and loot-to-XP
  conversions stay with the tier's own rolls.
- **`replace_tier_loot: true`** skips the tier's own loot table on the tiers the file has a pool for (the others keep
  theirs), so a dungeon is not paid twice; off, the pools add to it.
- Pool items go the normal way: inventory, inbox, the loot popup, the run's loot list, and one Rewards-tab line per
  pool that paid. "Possible drops" in the hub lists the pool tables and exact items.
- A run uses the table loaded when it started, so a `/reload` mid-run changes only the next run (a run restored after
  a restart reads the table loaded then). A file that fails to parse is skipped with an error in the server log, and
  its activities pay their tier config alone; two files for the same activity: the first by file id is used.
- `/arenasld activity rewards tables` lists the loaded tables; the [reward dry run](#reward-dry-run) shows and
  simulates them. **Arenas don't read reward tables** (they pay per wave).
- **Gated pools** (`first_clear`, `weekly_limit`, `pity`; all off by default, per pool) need an `id`, because each
  player's claims are saved under `<activity>#<id>` in `data/arenas_ld_reward_claims.dat` (renaming the id starts its
  claims over). A skipped pool says why in the Rewards tab ("weekly limit reached, resets 2026-12-07"); a skip does
  not count as a pity miss. A first clear is written to disk right after the payout, so a crash cannot hand it out
  twice. The dry run's simulation rolls gated pools as for a player who has claimed nothing.
- `/arenasld activity rewards claims <player>` shows a player's claims; `rewards reset <player> [<activity> [<pool>]]`
  takes them back (the pool pays again), `rewards reset everyone [confirm]` clears every player's (preview first).
  Season resets don't touch claims.
- **Contribution floor and top-damage pools** (opt-in per pool, nothing on by default). `requires_contribution` sets
  minimum shares, and meeting **any one** of them is enough, so a damage dealer, a healer and a tank each have their
  own way in. Each share compares the player with the other winners of that run (from the run stats), not with a
  fixed number. A winner below the floor gets `below_factor` of the pool's expected draws: 0.5 by default (soft), or
  0 for a hard gate. They never get a pity draw while below, and the Rewards tab says why. `"distribution":
  "top_damage"` pays the pool only to the winner who dealt the most damage (ties are a coin flip), for a raid's single
  showcase item. The others get a line naming who it went to. Without run stats (`run_stats.enabled` off, or a winner
  the stats never saw) nobody is cut, and a top-damage pool goes to a random winner. Tune the thresholds on TEST with
  real runs: the counters don't see crowd control or buffs, and a hardcore player downed early has little time alive.

  ```json
  {"id": "tier5_core", "tiers": ["nightmare"], "loot_table": "falleneden:arenas/cores",
   "requires_contribution": {"damage_share": 0.15, "healing_share": 0.3, "tanked_share": 0.3, "below_factor": 0.5}},
  {"id": "icon_trophy", "items": [{"id": "falleneden:fallen_icon_trophy"}], "distribution": "top_damage"}
  ```

  | `requires_contribution` key | Share of… (0 – 1; 0 = not used) |
  |---|---|
  | `damage_share` | the winners' total damage on run mobs |
  | `healing_share` | the winners' total healing of other players |
  | `tanked_share` | the winners' total damage taken from enemies plus damage blocked |
  | `alive_share` | the longest time alive of any winner (pair it with another key: an AFK player is alive too) |
  | `boss_time_share` | the most seconds any winner spent hitting a boss |
  | `below_factor` | default 0.5: the part of the draws a winner below the floor still gets |

  A key that nobody in the party scored on (no healer, so nobody healed others) is ignored for that run.

### The `arenas_ld:run` loot condition (4.47.0)

Any loot table Arenas rolls as a reward (a tier's table, a reward-table pool, a room reward, an arena wave row) can
gate an entry or a pool on the run it pays for, so one shared gear table can hold hardcore-only, modifier-only or
party-size entries instead of a copy per combination. Every key is optional; all given ones must hold:

```json
{"condition": "arenas_ld:run", "hardcore": true, "modes": ["dungeon", "raid"],
 "activities": ["falleneden:frost_crypt"], "difficulties": ["hard", "nightmare"],
 "modifiers": ["frozen_ground"], "excluded_modifiers": ["items_to_xp"], "min_party": 3, "max_party": 5}
```

- `hardcore` true/false (the `hardcore_run` modifier counts), `modes` `dungeon` / `raid` / `arena`, `difficulties`
  the tier ids (arena runs have none), `modifiers` = all of these run modifiers picked, `excluded_modifiers` = none
  of them, `min_party` = players still in the run at payout, `max_party` = players who started it (so players who
  leave neither fill a big party nor make a group "solo"; unknown on runs from before 4.47.0: a party bound then
  fails).
- Outside an Arenas reward roll (a chest, a mob drop, a loot bag opened later) the condition is **false**; wrap it in
  `minecraft:inverted` for "only outside runs". The reward dry run checks it with no run modifiers and an unknown
  party size.
- Per-tier gating needs no condition: give each tier its own loot table.
- "Possible drops" in the hub ignores conditions, so a gated item shows as possible on every run. A pack table that
  uses the condition fails to load when Arenas_LD is not installed.

### Reward modifiers

Every payout — a dungeon completion, a dungeon room's reward, a raid win, an arena's per-player wave rows and
its end-of-run summary — scales its loot rolls, currency and skill XP with one formula:

```
final = base × (1 + Σ increased) × Π more
```

**Increased** bonuses of a stat add up (+50% and +15% make +65%); **more** factors multiply on top (hardcore's loot
and currency are more ×2). Currency and XP round half up. Loot rolls stay fractional: the fraction is the chance of one more roll
(4.5 = 4 rolls and a 50% chance of a fifth), so the average is exact.

| Base | Value |
|---|---|
| Dungeon or raid completion: rolls of the tier's per-player loot table | `completion_loot_rolls` (config, default 3) |
| Dungeon room reward: rolls of the room's loot table | 1 |
| Arena per-player wave row | the row's `rolls` |
| Arena communal row | the row's `rolls`, run modifiers only (no one's LuckPerms bonus) |
| Currency, skill XP | the tier's, room's or arena summary's values |

Where modifiers come from:
- **LuckPerms** (each player, see below).
- **Hardcore** (`hardcore_run`, a lobby run modifier): more ×2 on loot and currency, increased +25% on XP.
- **Run modifiers** from the config: `run_modifiers` names them, `activity_modifiers` attaches them to every run
  of an activity (or one difficulty), `reward_events` switches one on server-wide for a time window.
- **Party size** (4.47.0, off by default): `party_size_rewards` gives a more factor per stat by how many players
  are in the run. Each stat takes the lower factor of two sizes, the players who started and the players still in
  at payout, so leaving never helps those who stay: four start and three leave → no solo bonus; one player starts
  with three alts that `/exit` → no 4+ bonus. Keys are a size (`"2"`)
  or a size and up (`"4+"`); an exact key wins, else the largest `N+` not above the size. Stats left out stay ×1.
  The breakdown names it «Розмір загону» / "Party size". The reward dry run doesn't apply it (no party yet).

  ```json
  "party_size_rewards": {
    "1": { "loot": 1.15, "xp": 1.1 },
    "4+": { "currency": 0.95 }
  }
  ```
- **Other mods**: `ArenasApi.registerRewardModifierSource`, or `registerRewardModifierContextSource` for run-aware
  ones (see [API.md](API.md)).

**Currency cap** (4.53.3, LeDok 2026-12-11): after every modifier, one player's currency from one payout (a raid or
dungeon completion, a dungeon room, an arena summary) is at most `currency_cap_per_level` × the tier's run level
(default 25: Lv 60 = 1500, Lv 40 = 1000, Lv 20 = 500). Where no run level is known (arenas, tiers without one)
`currency_cap_unleveled` is the cap (default 0 = none). `currency_cap_per_level: 0` turns it off. The breakdown shows
it: «Валюта: база 60000 · Хардкор ×2 · ліміт 1000 → 1000».

**Transaction log** (4.53.3): every currency payout writes an Economy_LD transaction row, type `RAID_REWARD`,
`DUNGEON_REWARD` or `ARENA_REWARD`, note e.g. `arenas_ld:void_blossom · nightmare · Lv 40` (a room adds
`· room Hall`, an arena `· wave 12`). Economy_LD 1.0.9+ writes the credit and the row together; with 1.0.8 Arenas
calls `give` then `logTransaction`. An offline winner's coins are mailed: their row says `· mailed`, and Economy_LD
adds its own `MAIL_CLAIM` row when they claim the mail (sum by type, not over all rows).

After a completion or a raid win, each player's breakdown per stat, e.g. «Здобич: база 3 · Prime +50% · Хардкор ×2 → 9
(випало 9)», goes to the run details' **Rewards** tab (4.36.0), with what they got. The arena summary (and a run
without run stats) still says it in chat. Lobby headers list the active run modifiers.

Config example (`config/arenas_ld.json`):

```json
"run_modifiers": {
  "treasure_hunter": {
    "name": "Treasure Hunter",
    "description": "More loot from every chest of the run",
    "modifiers": [ { "stat": "loot", "kind": "increased", "value": 0.15 } ]
  },
  "xp_weekend": {
    "name": "XP Weekend",
    "modifiers": [ { "stat": "xp", "kind": "increased", "value": 0.25 } ]
  }
},
"activity_modifiers": {
  "arenas_ld:crypt": [ "treasure_hunter" ],
  "arenas_ld:crypt#nightmare": [ "treasure_hunter" ]
},
"reward_events": [
  { "modifier": "xp_weekend", "start": "2026-11-07T00:00:00+02:00", "end": "2026-11-09T00:00:00+02:00" }
]
```

`stat` is `loot`, `xp` or `currency`; `kind` is `increased` (0.15 = +15%, negative values allowed) or `more`
(2 = ×2). `name` is literal text or a translation key. An event without `start` or `end` has no limit that side; an
unparseable time switches the event off (logged). Edit the file and `/arenasld reload`.

### Lobby run modifiers

The lobby owner switches run modifiers on in the lobby (everyone in the lobby sees them; the header
shows the total, e.g. "Picked: +3 loot · +35% XP"). They are fixed when the run starts and saved with it.

Each is a `run_modifiers` entry. The ten built-ins (`hardcore_run`, `frozen_ground`, `glass_cannon`, `tanky_mobs`, `bloody_mobs`,
`items_to_xp`, `currency_to_xp`, `speed_run`, `xp_to_loot`, `currency_to_loot`) are written into the config with all
their values on load when missing (since 4.20.0), so editing the numbers there is enough; an entry with the same id replaces one, and
`"enabled": false` hides it. A replacement whose `name`, `description` or `icon` is empty keeps the built-in's
(translated) one, and one without `effects` (or `conflicts`) keeps the built-in's (so tuning `hardcore_run`'s rewards
keeps its one life); everything else comes from the entry as written. Fields on top of the reward-modifier ones:

| Field | Meaning |
|---|---|
| `selectable` | shown as a lobby switch |
| `icon` | item id for the switch |
| `types` | `dungeon`, `raid`, `arena` it may be picked for; empty = all |
| `group` | picking one switches the others of the group off |
| `conflicts` | ids it can't be picked with; either side listing the other is enough. The lobby shows a conflicting row red ("Conflict: …"), the server refuses the pick in chat, and a lobby that holds a conflicting pair anyway (config changed) can't start. Built-in pairs: `items_to_xp`–`xp_to_loot`, `items_to_xp`–`currency_to_loot`, `currency_to_xp`–`currency_to_loot`, `currency_to_xp`–`xp_to_loot` |
| `effects` | `damage_taken`, `damage_dealt` (run players, ×), `mob_health`, `mob_speed` (run mobs, ×), `player_speed` (×), `frozen_ground`, `one_life` (hardcore: one life each; true/false). Between modifiers the factors add their bonuses, `1 + Σ (value − 1)` (since 4.38.0): Glass cannon `4` + Bloody mobs `2` = ×5 damage taken. The difficulty tier multiplies on top: on a ×1.5 tier that is ×7.5 |

`kind` may also be `flat` (added to the base before percentages; completions only) and `convert` (`loot`: every
final roll becomes `value` increased XP and no items drop; `currency`: no currency, `value` increased XP), applied
last, before XP's more factors. Effects reach only the run's players and mobs (minions copy their summoner's) and stop
when a player leaves or the run ends.

### LuckPerms reward perks

With [LuckPerms](https://luckperms.net) installed, meta values on a player (usually set on a group) add their
bonuses to every payout above, as **increased** modifiers:

| Meta key | Type | Effect |
|---|---|---|
| `arenas_ld.loot_bonus` | decimal | +loot (`0.5` = +50%: 3 base rolls → 4.5 on average) |
| `arenas_ld.loot_flat` | decimal | +N loot rolls at a run's **completion** (dungeon win, raid win), added to the base before any percentage: `2` = 3 → 5, and with a +50% event (3 + 2) × 1.5. Room clears and arena wave rows don't get it (4.53.1) |
| `arenas_ld.xp_bonus` | decimal | +skill XP (`0.25` = +25%) |
| `arenas_ld.currency_bonus` | decimal | +currency (`0.5` = +50%) |
| `arenas_ld.<mode>.loot_bonus`, `.loot_flat`, `.xp_bonus`, `.currency_bonus` | decimal | the same for one mode only (`dungeon`, `raid`, `arena`), replacing the general key there |
| `arenas_ld.bonus_name` | text | the name the breakdown shows ("Prime"); default "Rank bonus" |

Example for a `prime` group (Fallen Eden since 4.53.1, LeDok 2026-12-05: +2 rolls in dungeons and raids, nothing
extra on arena waves):

```
lp group prime meta set arenas_ld.dungeon.loot_flat 2
lp group prime meta set arenas_ld.raid.loot_flat 2
lp group prime meta set arenas_ld.currency_bonus 0.5
lp group prime meta set arenas_ld.xp_bonus 0.25
lp group prime meta set arenas_ld.bonus_name Prime
```

**Old keys** (before 4.18.0) are still read when the new one for that stat is missing, converted to the same bonus:
`arenas_ld.raid_loot_rolls` / `dungeon_loot_rolls` N → +(N / `completion_loot_rolls` − 1) (not read when a
`loot_bonus` or `loot_flat` applies), `arenas_ld.currency_multiplier` / `xp_multiplier` M → +(M − 1). The old
`arenas_ld.arena_loot_rolls` is not read at all: the ×3 it gave everyone is the config's `arena_player_row_rolls`. The
log notes once that old keys are in use.

**Offline winners keep their bonuses.** LuckPerms only has online players loaded, so each run snapshots every
player's bonuses when it starts and saves the snapshot with the run, so it survives a restart. A loot-eligible
player who is offline at payout (their reward goes through the Economy_LD inbox) is paid with that snapshot; an
online player always uses their current values. Without LuckPerms nobody has a rank bonus.

## Run details (run stats)

While a dungeon or raid run goes, every player of it has live combat totals, and the run details screen shows them
(4.36.0: in the player's Eden hub theme when Eden is there, text 1:1, fewer columns in a small window):
- the run's line: activity, difficulty, Hardcore, result, room/phase, time left or taken, boss HP; its modifiers; the
  highlights (top damage, top healer);
- **Party:** each player's head, class icon (spell book, or a book for a skill-tree class), name, state (alive,
  downed, out, offline, forfeited, won, lost), level, HP bar, damage dealt and taken, healing, deaths; everything else
  in the row's tooltip;
- **Damage:** share of the party's damage, dealt, taken, blocked, kills, deaths, and the boss phase marks;
- **Healing:** share, total, on others, on self;
- **Rewards:** the win's base rewards with the reward modifiers while it goes; after a win, what each player got and
  how it was counted, and (4.47.0) the items the run paid you as icons with counts — your own only; staff see
  everyone's. Items show as their base item (no affixes or custom names: the run file keeps only id and count)
  (the end-of-run screen opens on this tab). Players open it with the **Run details** key (default `;`), `/arenasld
run details` or a hub button (`ArenasApi.openRunDetails`); staff open any run's from their tools
(`ArenasApi.openRunDetails(staff, activity, instance)`), with the staff details. It updates about once a second while
open.

**When the run ends** every player of it gets the final numbers on the same screen (after the loot reveal) and a chat
line with the result, time and highlights (top damage, most blocked, top healer) with a **[Details]** link
(`/arenasld run last`).

**Run event log (4.37.0).**
- **What's recorded:** every run player's own events, at the tick they happened.
  - **Hits taken:** attacker, damage type, raw → after armor → after Resistance/enchantments, absorbed, and HP before →
    after.
  - **Procs during a hit:** the passives that fired inside it. A Cheat Death shows on the hit it refused.
  - **Flags:** "lethal" (it took them down) and "saved" (lethal, but they lived).
  - **Hits that didn't land:** dodge, shield or cancelled.
  - **Effects:** effects added (a refresh is only counted) and removed.
  - **Down and out:** downed, back up, death.
  - **Swaps:** hand, armor and Trinkets slots (relics); swaps of one slot within half a second merge.
  - **With Spell Engine Expansion 0.3.7+:** casts (start / end / cancel, with cast time and cooldown), channels (with
    real duration and pulses), passives (with their trigger and the container they fired from: main hand, off hand,
    a relic slot, the skill tree) and dodges.
- **Hit columns** (`hit_taken`):
  - attacker, damage type, raw, after armor, after Resistance/enchantments, absorbed, HP before, HP after, procs,
    flag;
  - then (4.37.1) **applied**, what really came off health, and **other**: what other mods took off between the
    vanilla steps and health (Eden's damage reduction and the like).
  - **Flags:** `lethal` = the hit took them down; `saved` = what came off health was at least their HP and yet they
    lived (a floor, a totem, an on-hit heal: `procs` names the passives that fired in that hit).
  - **Refused hits:** a hit refused before damage (Cheat Death) is a `hit_cancelled` row with the passive in its procs.
- **Counted, not stored:** hits ignored during the half-second invulnerability are only counted
  (`eventCounts.hit_ignored`), and so are effect refreshes at the same strength (`effect_refresh`).
- **Skill-tree spells:** their container shows as `skill_tree` (Spell Engine names it by a UUID); the spell id is the
  node.
- **How:** hooks only, no per-tick scan. Players outside runs cost one null check.
- **Storage:**
  - each event is a compact list `[tick, type, fields…]` in the run record (`players[].events`, version 2);
  - at most 5,000 per player, with every type counted in `eventCounts` (over the cap too) and `eventsDropped`;
  - the old `timeline` snapshot is now every 30 s only.
- **In game:** the run details' **Timeline** tab shows it per player, with type filters. A going run adds new events
  every 2 s.

**History.** Each finished run is saved once as a small gzip JSON file, `<world>/arenas_ld/runs/<runId>.json.gz`, with
an index (`index.jsonl`) for the history; files older than 30 days go at server start. Staff list runs with
`/arenasld run history [player]` and open one with `/arenasld run open <runId>` (or the API: `runHistory`,
`openRunDetails(staff, runId)`). Players list their own last 10 runs with `/arenasld run mine` and open one
(player view, no staff numbers) with its [Open] button, `/arenasld run open-own <runId>`.

**What counts.** Only HP really lost (after armor, enchantments, absorption; a killing blow counts the mob's
remaining HP, not the overkill), only the run's own mobs (and their minions), only the run's players.
- Damage dealt: the player's hits, projectiles and spells (their owner), pets and summons (their owner), damage over
  time (poison, wither, bleed: whoever last put a harmful effect on the mob), and anything else with no attacker
  (fire, falls, lava) the last player who hit the mob. What none of these names is "not credited" (staff see it).
  Boss damage is counted apart too; boss phases split at 75/50/25% HP.
- Damage taken: HP the player lost. Blocked: what a shield, armor, Resistance, protection enchantments and
  absorption hearts stopped.
- Healing: HP restored; a Spell Engine heal counts for its caster, everything else (potions, regeneration,
  lifesteal) for the player healed. Regeneration from a full hunger bar doesn't count.
- Kills (killing blows; boss kills apart), deaths, time alive. Staff also see overkill, overheal and assists.
- For balance (staff line and run file): each player's level (`loot_stage`), class (equipped spell book, else
  the class skill-tree branch with the most nodes) and gear when they joined (Dungeon
  Difficulty power level and Limit Break level per armor slot and hand), the run's level (its loot table's
  `level_N`), each player's three biggest hits (with the spell or weapon that dealt them) and damage per source;
  the bosses' max HP and HP left, the time limit, each player's seconds on the boss, their attributes and effects
  when the fight began and in their best minute, and their unlocked skill-tree nodes.

**Cost.** The run marks its own entities with a field; every hit or heal elsewhere costs one null check. Totals only,
nothing per hit is stored. Nothing is built or sent unless someone has the screen open; the run file is written once,
off the server thread. Totals are saved with the run, so a restart keeps them. `run_stats.enabled: false` turns
counting off (new runs).

## Rental builds in runs

A lobby member of a dungeon or raid can switch on the per-player **Rental build** modifier (its own row under the
run modifiers; it opens a preview of every kit, and picking a class confirms it): a preset loadout (kits `<ns>:rental/<level>/<preset>`; for each class, its presets from the highest level
folder at or below the player's `loot_stage` level), lent by a provider mod (Eden_LD, with Kits_LD hidden
kits) while their own items wait. Everything they earn in the run is halved. The loadout comes back after each
respawn in the run and goes when they leave or the run ends. Without a provider (or with no loadouts) the lobby shows
no rental option. See API.md.

**Rental kits only** (4.39.0): a controller can require rentals (admin screen → General → Run settings, or
`/arenasld activity settings <id> rental required|optional`). Then every member must pick a kit: the rental row has no
On/Off, the preview opens by itself, own gear is refused, getting ready and the start are refused until everyone has
picked ("Not picked yet: …"), and the lobby header says «Лише орендовані набори» / "Rental kits only". Such a run pays
renters in **full** (no ×0.5); the run keeps the mode it started with, and its record has `rentalMode`.

**Rental round 2** (4.40.0):
- **Kit level cap:** a kit's level folder is never above the run level of the lobby's difficulty (the level in its
  reward loot table) nor the player's level. When the difficulty changes, a pick that's no longer allowed is dropped,
  the member is told, and the preview opens again.
- **Recommended:** presets of the player's skill-tree class (the `falleneden:classes` branch with most unlocked nodes)
  show first, marked «Рекомендовано». Config `rental_class_presets` maps a skill class to the preset class where the
  names differ (`"earth": "terra"`).
- **Spell choice:** a kit whose spell book has a pool shows its spells in the preview. The player picks up to the
  book's size; the picker starts with their last pick for that preset, else their own book's spells (same pool),
  else the kit's. At the run start (and after each respawn or rejoin) the lent book holds the pick. Config
  `rental_spell_max_tier` (`"<kit level>": <max spell tier>`) limits the pool by kit level; empty = the whole pool.
  Picks are kept per player and preset (`arenas_ld_rental_spells` world data); run records have `rentalSpells` and
  `rentalPool`.

## Base loot rolls per controller (4.39.0)

A dungeon or raid controller can set its own base loot rolls for a completion (General → Run settings → Base loot
rolls, or `/arenasld activity settings <id> loot_rolls <n>|default`). Empty / `default` = the global
`completion_loot_rolls`. Fractions roll as a chance, and every modifier (difficulty, run modifiers, LuckPerms, rental)
multiplies on top as before. The payout, the lobby header ("Base loot rolls: 9", shown only when set), the run details
and the run record (`baseLootRolls`) use it. The old LuckPerms `*_loot_rolls` keys still convert against the global
value. `/arenasld activity settings <id>` shows both settings.

## Explicit run level per tier (4.47.0)

A tier's run level (the rental kit level cap, the run records' `runLevel`, the lobby difficulty card and the content
check) used to come only from its loot table id (`…/level_40` → 40). Each dungeon and raid tier can now set it
directly: Tiers tab → Run level (the field next to it shows the saved level and where it comes from), or
`/arenasld activity settings <id> level <tier> <n>|default`, or `/arenasld activity tier <id> <tier> run_level <n>`.
`-1` / `default` (the default, also for older saves) keeps reading `level_N` from the loot table, so nothing changes
until an admin sets it. Set it before renaming or splitting tier loot tables, or the levels move with the new names.
Saving a tier from an older client sends no level and resets it to `-1`, so admins update the client with the server.

## Difficulty card in the lobby (4.47.0)

Under the difficulty picker of a dungeon or raid lobby, one wrapped line says what the picked tier means: mob health
(with the per-extra-player HP share when it is on), damage taken, time limit and the run level (the number in the
tier's loot table, `level_40` → 40). It is built from the tier settings, so it changes when an admin edits them.
A controller can hide the health part (General → Run settings → Difficulty card, or
`/arenasld activity settings <id> tier_health show|hide`; shown by default). What a win pays is not on the card yet; it
joins with the reward rework.

## Breakable blocks in runs

Dungeon, raid and default arena runs use Adventure mode. A run can let them break chosen blocks (a
boss's vine walls, say):
- **Global list** `run_breakable_blocks` in the config: block ids or `#tags`.
- **Controller list**: the activity’s admin screen (or `/arenasld activity breakable <id>`): its
  own entries, **added** to the global list or **replacing** it (an empty replacing list allows nothing). Use it to
  let one raid break a block that another dungeon keeps protected.
- **Per difficulty**: the **Block breaking** switch in each tier tab, off by default for every tier. Off means
  nothing is breakable in that difficulty. For arenas, enable **Allow configured block breaking** on the
  Arena Spawner to use the same lists.

Only the run's own players in Adventure can break (not spectators or downed players); a broken block drops nothing
and gives no XP, and nothing is put back after the run. Other blocks show "This block can't be broken here".

## Commands

```
/arenasld admin                    open the admin screen of the controller you are looking at (within 10 blocks)
/arenasld reload                   re-read config/arenas_ld.json, then run the config check below
/arenasld config check             (op) list problems in config/arenas_ld.json (see "Config check")
/arenasld stats                    your lifetime dungeon / raid / arena runs, wins and best wave
/arenasld exit                     leave a run  (see /exit)
/exit                              top-level alias of /arenasld exit
/arenasld lobby ready   <dim> <pos>
/arenasld lobby start   <dim> <pos>
/arenasld lobby open    <dim> <pos>
/arenasld lobby open               your own lobby's screen, from anywhere
/arenasld run details              the live details screen of your dungeon or raid run (default key: ;)
/arenasld run last                 the final details of your last finished run
/arenasld run mine                 your own last 10 finished runs, each with an [Open] button
/arenasld run open-own <runId>     the details of a finished run you were in (no staff numbers)
/arenasld run history [player]     (op) the last finished runs, all or one player's
/arenasld run open <runId>         (op) a finished run's details, with the staff numbers
/arenasld activity resetcooldown <id> [pos [dim]]   free an instance on cooldown now (all of the activity's without pos)
/arenasld activity breakable <id> [mode add|replace | add <block|#tag> | remove <entry> | clear]   the controller's breakable blocks list
/arenasld lobby accept  <dim> <pos> <lobbyId>
/arenasld lobby decline <dim> <pos> <lobbyId>
/arenasld activity list            every activity: id, type, name, enabled difficulties
/arenasld activity status <id>     live state: instances, runs, lobbies, warnings, why the queue waits and the
                                   last refused start (see "Start and queue diagnostics"); never loads a chunk
/arenasld activity show <id> [tier]   the controller's general settings and its tiers (field = value)
/arenasld activity set <id> <field> <value>          change one general setting (see "Settings from the console")
/arenasld activity tier <id> <tier> <field> <value>  change one field of a dungeon or raid tier
/arenasld activity settings <id> keys | get <key> | set <key> <value>   every controller knob under one key
                                   (general, run settings, <tier>.<field>; see "One key per setting")
/arenasld activity preset list | export <id> <name> [overwrite] | import <id> <name> [confirm] |
                         copy <id> <from_tier> <to_tier> [confirm]   settings as JSON presets (see "Settings presets")
/arenasld activity restore <id> [backup] [at <pos>] [confirm]   put the automatic settings snapshot back onto
                                   a lost or broken controller (see "Settings snapshots and restore")
/arenasld activity check <id> [full]   content check: loot tables, run levels, reward commands, mob ids, SNBT,
                                   untouched spawners; full = also an outline of the tiers and first instance
/arenasld activity log [all <count> | near [radius] | <id> [count]]   the admin change log, newest first
                                   (see "Admin change log"); no argument = the last 10 lines
/arenasld activity rewards <id> <tier> [hardcore] [as <player>] [simulate <n>]   what a completion of that
                                   tier pays now, and a simulated item spread (see "Reward dry run"); gives nothing
/arenasld activity rewards tables   the loaded data-pack reward tables (see "Reward tables")
/arenasld activity rewards claims <player>   a player's first clears, weekly counts and pity misses on gated pools
/arenasld activity rewards reset <player> [<activity> [<pool>]] | everyone [confirm]   forget reward claims
/arenasld activity open <id> [players]   open its lobby screen from anywhere, entry gate included
/arenasld activity stop <id>       end every run of the activity as staff (see below)
/arenasld activity stop <id> <pos> [dim]   end only the run at that instance (its boss / arena spawner)
/arenasld activity forget <id>     drop an activity whose controller block is gone (and let go of its chunk);
                                   refused while the controller is still there
/arenasld activity season reset leaderboards [preview|confirm]   new season: empty every dungeon, raid and arena
                                   leaderboard (reaches controllers in unloaded chunks); no argument = preview;
                                   refused while any run is going on; logged with who did it
/arenasld activity season reset stats [preview|confirm]   new season: clear every player's lifetime runs/wins/best
                                   wave (/arenasld stats). Run history files (arenas_ld/runs) are not touched:
                                   move them with the server stopped
/arenasld team release <player>    take a player off a stale run team (ald_*), giving back their previous team
/arenasld instance add <activity> <pos> [dim]   link a pasted instance to the activity's controller, then check it
/arenasld instance check <activity>             check every instance of the activity
/arenasld instance check at <pos> [dim]         check one Dungeon Boss / Raid Boss / Arena Spawner
/arenasld instance list <activity>              the activity's instances: free, run in progress, cooldown, removal pending
/arenasld instance remove <activity> <pos> [dim]   unlink an instance; one with a run going on leaves when the run ends
/arenasld instance keep <activity> <pos> [dim]     take back a pending removal
/arenasld instance accept_loaded <pos> [dim]     drop the kept original save of a controller, room or spawner
                                                whose save failed to load; what it holds now is saved from then on
/arenasld instance test room <id> <pos> <dim> <number>   test one linked dungeon room
/arenasld instance test wave <id> <pos> <dim> <number>   test one linked arena wave
/arenasld instance rooms <activity> [number]    open the Instance Overview of a dungeon instance (default 1)
/arenasld instance rooms at <pos> [dim]          open the Instance Overview of the boss spawner at pos
/arenasld room here                             (op) the overview of the instance around you, your room picked
/arenasld room back                             (op) teleport back to where your first overview Go started
/arenasld room undo                             (op) undo your last room/spawner paste or bulk edit (the last 10 are kept)
/arenasld nextwave                              mark yourself ready during arena intermission
```

`admin`, `reload`, `activity`, `instance` and `room` require **permission level 2**; everything else is open to all
players. The `lobby` subcommands exist as the click targets behind the chat buttons and re-validate
membership, ownership and invites server-side (and ask the [entry gate](#activity-ids-and-the-entry-gate)),
which is why they need no permission. `lobby open` opens the screen from any distance.

`activity stop` ends a run that is still going as a loss marked as ended by staff: its players read
"Dungeon ended by an admin." (or Raid / Arena), get no rewards (an arena still pays for the waves
reached, as on any loss), the boss is removed (a dungeon clears its boss room, as on any loss: the
room being fought keeps its mobs until the players leave), and they are returned after the usual exit
timer (`/exit` leaves at once). A run already on its exit timer is closed on the spot instead, keeping
its result. Hubs are told the run was `FORCED`, so it counts as neither a win nor a loss.

### Start and queue diagnostics

A Start that does not go through says why, to the party in chat and in the lobby screen's footer: a member
not ready or offline, a party over the size limit, an instance taken a moment earlier, held by another
activity or on cooldown, or a missing boss / arena spawner (tell staff). Refusals that already had a line
(entry gate, disabled tier, busy member, rental builds, a raid boss that could not spawn) keep it.

While lobbies wait in the queue, the controller checks once a second why: no usable instance, every
instance running, the next one on cooldown, a free one held by a start countdown or another activity, or a
free one that is the front lobby's turn. Joining the queue already says so, so the first reason is only
remembered; the waiting lobbies are told when it changes, at most once per 30 seconds per activity.

`/arenasld activity status <id>` shows the queue's current reason and the activity's last refused start
with how long ago, next to its instances, runs and warnings. Nothing of this is saved: a restart starts
clean.

### Admin change log

Every change staff make to a controller, room or spawner is kept in `<world>/arenas_ld/admin_log.jsonl`
(one JSON object per line), so it survives restarts: who, when, which activity or block, what carried it
(the admin packet's type, or `command`), and every changed saved value with its old and new value. Edits are
diffed from the block's saved data, so each admin screen field is covered; runtime state (runs, lobbies,
cooldown timers, leaderboards) is left out. A burst of edits by one op on one block (a dragged slider, a
row of fields) becomes one line once it has been quiet for 2 seconds. Staff actions that are not block
edits are logged too: `activity stop`, `resetcooldown` and the season resets. The file rotates at 1 MB and
keeps three older files (`admin_log.1.jsonl` … `.3`, about 4 MB in all); it is written off the server
thread.

`/arenasld activity log` shows the newest lines in chat (5 changed values per line, hover it for the
rest; the console gets all of them): `all <count>` (up to 50), `<id> [count]` for one activity, or
`near [radius]` (default 32) for blocks around you; rooms and spawners carry no activity id, so use
`near` for them.

### Settings from the console

`activity show`, `activity set` and `activity tier` replace `data modify block` on a live controller (a bad
edit there can drop part of its saved state without a word). Every value is typed and range-checked, goes
through the same setter as the admin screen, refreshes open screens, is broadcast to ops and is logged with
its old and new value (`<who> set <field> of <id> (tier <tier>): old -> new`). A refused value changes
nothing. Times are in seconds (stored as ticks). The field names are stable: scripts may use them.

| Field (`activity set`) | Dungeon | Raid | Arena | Range |
|---|---|---|---|---|
| `cooldown_seconds`, `respawn_seconds`, `death_penalty_seconds`, `disconnect_grace_seconds`, `lobby_offline_timeout_seconds` | ✓ | ✓ | ✓ | 0 – 107374182 (a weekly cooldown is 604800) |
| `invite_expiry_seconds` | ✓ | ✓ | ✓ | 0.05 – 107374182 |
| `close_timer_seconds` | ✓ | ✓ | ✓ | 1 – 107374182 (whole seconds) |
| `max_party_size` | ✓ (1 – 16) | ✓ (1 – 20) | ✓ (1 – 20) | |
| `hp_scale_per_player` | ✓ | per tier | ✓ | 0 – 100 |
| `hp_scale_per_wave`, `max_wave` (−1 = endless) | | | ✓ | 0 – 100, −1 – 100000 |
| `reward_currency_base`, `reward_xp_base`, `reward_currency_exp`, `reward_xp_exp` (the reward curve) | | | ✓ | 0 – 1000000, 0 – 10 |

| Field (`activity tier`) | Dungeon | Raid | Value |
|---|---|---|---|
| `enabled`, `block_breaking` | ✓ | ✓ | `true` / `false` |
| `health_multiplier`, `damage_multiplier` | ✓ | ✓ | 0.01 – 1000 |
| `loot_table` | ✓ | ✓ | a loot table that exists, or `none` |
| `time_seconds` | ✓ | ✓ | 1 – 107374182 |
| `reward_currency`, `skill_xp` | ✓ | ✓ | 0 or more |
| `regen_per_player`, `hp_scale_per_player` | | ✓ | 0 – 10000, 0 – 100 |
| `run_level` (4.47.0) | ✓ | ✓ | −1 (from the loot table's `level_N`) – 10000 |

Tiers are `easy`, `normal`, `hard`, `nightmare` (`legendary` is accepted for a raid's top tier). Arenas have no
tiers. Reward commands are not set here: use the admin screen or the keyed table below. A tier change applies to
runs started after it.

#### One key per setting (4.47.0)

`/arenasld activity settings <id> set <key> <value>` reaches every knob with one command shape (for scripts and
MCP eden); `settings <id> keys` lists every key with its value, `settings <id> get <key>` one of them. The keys:

- the `activity set` fields as they are (`cooldown_seconds`, `max_party_size`, an arena's `reward_xp_base`, ...);
- the run settings (dungeon and raid): `rental` (`optional` / `required`), `loot_rolls` (0 – 100, or `default` for the
  global `completion_loot_rolls`), `tier_health` (`show` / `hide`);
- each tier's `activity tier` fields as `<tier>.<field>` (`hard.reward_currency`, `easy.loot_table`,
  `nightmare.run_level`), plus `<tier>.reward_commands` as a JSON list (`["give @dungeonplayer minecraft:diamond 1"]`,
  `[]` clears; sanitized like the admin screen's).

A value gets the same checks, refusal text, broadcast and change log as `activity set` / `activity tier`. Keys are
stable: new ones are added, none are renamed. A value the admin screens send that the controller refuses (or would
clamp) now answers "Invalid value — change not applied." on dungeon, raid and arena screens alike.

### Settings presets

`/arenasld activity preset` moves tuned settings as a reviewable JSON file, in `config/arenas_ld/presets/<name>.json`
on the server (names: `a-z`, `0-9`, `_`, `-`). On the live server the file is uploaded or fetched through MCP eden
like any other file.

- `export <id> <name> [overwrite]` writes the controller's settings: `type`, `general` (the `activity set`
  fields), `run_settings` (rental mode, base loot rolls, tier health line), `breakable_blocks`, and `tiers` (the
  `activity tier` fields plus each tier's `reward_commands`). An existing file is only replaced with `overwrite`.
- `import <id> <name>` previews every field that would change (old → new); add `confirm` to apply.
- `copy <id> <from_tier> <to_tier>` copies one tier onto another of the same controller (all its fields and
  reward commands), with the same preview and `confirm` (for example `copy <id> normal hard`, then raise Hard's
  multipliers with `activity tier`).

Only settings travel: the name, instance links, leaderboards, cooldowns and runs stay. A preset may leave out
any key or field; what it leaves out is not touched. Values go through the same checks and setters as
`activity set` / `activity tier` (reward commands are sanitized). Two differences: a value equal to what the
controller already holds is never checked (so an unchanged odd value never blocks an import or restore), and a
loot table that isn't loaded is copied as it is with a warning in the server log, as the admin screen does
(`activity check` lists such tables). Every
changed field lands in the admin change log, and nothing is applied while the file has a problem: a bad value,
an unknown key, or a preset of another controller type (a dungeon preset never goes onto a raid). Applying
stops at the first value the controller refuses; the fields before it stay applied.

### Settings snapshots and restore

Every activity keeps an automatic snapshot of its controller in `<world>/arenas_ld/snapshots/<namespace>~<path>.json`
(`/` in the id becomes `+`): the preset fields above plus the id, name, position and instance links. It is written
about 5 seconds after an admin change (screens, commands, Dungeon Tool links, preset imports), once per session on
the controller's first tick, and only when something really changed; the write is on a background thread.
One older generation is kept as `.json.bak`.

- `restore <id>` previews putting the snapshot back onto the controller at the snapshot's position: the id (a fresh
  controller placed there gets a generated one), the name, every setting that differs (old → new), and each
  missing instance link. An instance whose spawner block is not there any more is skipped and named. The preview
  shows when the snapshot was saved and the time of both files. Add `confirm` to apply.
- `backup` uses the older `.json.bak` instead; `at <pos>` restores onto a controller at another position in your
  dimension. A restore is refused while the target has runs going, or while another live controller still holds
  the id.

Two guards keep a broken controller from overwriting its good snapshot. A controller whose saved data failed to
load is never snapshotted until it is restored. And while the snapshot has no instances, the backup is not
replaced if it still has some, so a controller that came up empty and was then edited still leaves the last
good instance links in `restore <id> backup`. Leaderboards, cooldowns, lobbies and runs are not in a snapshot.
Rooms and spawners inside an instance are their own blocks and are not covered. A snapshot never expires, so
check the saved time in the preview before you confirm.

### Reward dry run

`/arenasld activity rewards <id> <tier>` shows what one player's completion of a dungeon or raid tier pays right
now, without running it: the tier's loot table, the base rolls (the controller's own or the global
`completion_loot_rolls`), and the loot / currency / XP breakdown with every run-wide modifier that applies now
(activity modifiers, reward events, other mods' sources), as the Rewards tab shows it. `hardcore` adds the
hardcore modifier; `as <player>` adds that online player's LuckPerms bonuses and rolls with their luck.
`simulate <n>` (1 – 10000) then rolls the table for n completions into a throwaway list and lists each item:
total, per completion, and in what share of completions it came out. A simulation stops at 5000 table rolls.
The activity's [reward table](#reward-tables-4470) is listed (file, each pool of the tier, whether it replaces the
tier's table) and its pools are rolled in the simulation too.

Nothing is delivered, no reward command runs and nothing is saved. Lobby-picked run modifiers and the rental cut
are not included. Loot functions with side effects (some mods count unique drops) do run on each roll, so
simulate on TEST. Arenas have no tiers: `activity show` lists their reward curve.

`/exit` is registered as an unconditional top-level alias and can collide with another mod or plugin
that registers the same name.


### Dungeon files (4.52.0)

| Command | What it does |
|---|---|
| `/arenasld dungeon list` | Lists the loaded dungeon files, where each came from, and broken ones with their error. |
| `/arenasld dungeon export <activity> [instance] [id] [replace]` | Writes a block dungeon (instance 1 unless given) as a dungeon file, `config/arenas_ld/dungeons/<namespace>/<path>.json` (id = the activity id unless given), loads it and checks it. Never overwrites a file without `replace`. Nothing runs it until it's linked. |
| `/arenasld dungeon new <id> [x y z]` | An empty dungeon file (working copy); with a boss spawner's position also links it. Then the Dungeon Tool's **Dungeon file** mode draws and edits it in the world (4.55.0). |
| `/arenasld start` | Players: presses the dungeon's or raid's START (4.59.0 / 4.60.0; the chat fallback of the START button). |
| `/arenasld dungeon edit <id> room\|start\|final\|autostart\|startbutton\|progression\|encounters\|testnopayout\|spawn …` | Changes a dungeon file's rooms, start/final room, auto start, progression mode and encounter order (4.63.0), test-run payout and spawns (mob, count, wave, boss, remove); see [docs/DUNGEON-FILES.md](docs/DUNGEON-FILES.md). |
| `/arenasld dungeon link <id> [x y z]` | Links a dungeon file to every instance of its `activity` (or to the boss spawner at x y z); runs there then use the file. `/arenasld dungeon unlink <x y z>` or `unlink all <activity>` undoes it. |
| `/arenasld dungeon proximity <x y z>` | Staff (4.63.0): the proximity run at that boss spawner: encounter, state, players in its triggers, live mobs (position, HP, summons), then a JSON line. See [docs/DUNGEON-FILES.md](docs/DUNGEON-FILES.md#proximity-progression-4630). |
| `/arenasld dungeon check <id>` | Checks a file, then every loaded instance of its activity in the world; one line per finding and a JSON line for agents. See [docs/DUNGEON-FILES.md](docs/DUNGEON-FILES.md). |
| `/arenasld raid list\|check <id>` | Raid files (4.56.0): `data/<ns>/arenas_ld/raids/` and `config/arenas_ld/raids/<ns>/`; the check works like the dungeon one. See [docs/DUNGEON-FILES.md](docs/DUNGEON-FILES.md#raid-files). |
| `/arenasld raid export <activity> [instance] [id] [replace]` / `raid new <id> [x y z]` | Writes a raid instance's boss, entrance and respawns as a raid file (working copy); `new` with a raid spawner's position also links it. |
| `/arenasld raid link <id> [x y z] [force]` | Links a raid file to every instance of its `activity` (or one spawner). Refused while an instance's own setup differs from the file, unless `force`. `raid unlink <x y z>` or `unlink all <activity>` undoes it. |
| `/arenasld raid edit <id> mob\|scaleminions\|startbutton\|team\|activity\|box clear …` | One change to a raid file's working copy. |
| `/arenasld raid doors [activity] [radius]` | Lists legacy raid doors (old Linker phase blocks watching a raid spawner) per raid instance, with a JSON line. Loads the chunks it searches, 2 a tick, so the answer comes after a while. |

## Config

One pretty-printed JSON file at `config/arenas_ld.json`, created with defaults on first launch and
**rewritten on every load** — hand-added keys and comments are erased on the next start or
`/arenasld reload`.

### Config check

Every load lists keys no option reads (a typo such as `run_modifierz`, or `efects` inside a run modifier) in the
server log, and copies the file as written to `config/arenas_ld.json.unknown` before the rewrite drops them, so the
value can be recovered. With the server up (on start, `/arenasld reload` and `/arenasld config check`) it also checks
item, block, effect and tag ids in the run lists, run modifier icons, types, stats, kinds and conflicts,
`activity_modifiers` keys (activity id and `#difficulty`) and the modifier ids they name, and `reward_events`
(modifier id, ISO times, end after start). On start the problems go to the log only; the commands send them to whoever
ran them (a player's chat shows the first 25, the console all). It only reports: nothing is changed.

| Option | Default | Meaning |
|---|---|---|
| `puffish_skills_tree_id` | `"puffish_skills:combat"` | The Puffish Skills category skill-XP rewards go into. Ignored without the mod. |
| `dungeon_damage_source_filter` | `"ALL"` | Which damage the **dungeon** tier damage multiplier applies to: `LIVING` (only from a living entity), `MOB` (only from a mob), anything else = all. Case-insensitive. Raid multipliers ignore it; arenas do not use this path. |
| `run_item_blacklist` | `["minecraft:ender_pearl", "minecraft:chorus_fruit"]` | Items unusable during any run. Item ids, or tags with a `#` prefix. |
| `run_effect_blacklist` | `[]` | Mob effects stripped from run participants every tick. **Plain ids only** — the `#` tag syntax is not supported here. |
| `run_breakable_blocks` | `["bosses_of_mass_destruction:void_blossom", "bosses_of_mass_destruction:vine_wall"]` | Blocks dungeon/raid players may break, in difficulties with Block breaking on. Block ids or `#tags`. See [Breakable blocks in runs](#breakable-blocks-in-runs). |
| `run_blocked_use_blocks` | `["minecraft:respawn_anchor"]` | Blocks raid, dungeon and arena players can't right-click during a run. Block ids or `#tags`. |
| `run_prepare_seconds` | `10` | The start countdown of dungeon, raid and arena runs: the arena's chunks load while the party waits (title "Preparing… N"), and the run starts when it ends, never earlier, so everyone can finish what they're doing (4.63.8: up to 5 s later when the entrance isn't loaded yet). A party change, an offline member, a member on the death screen (4.63.8) or (dungeon) an un-ready member cancels it. `0`: start at once. |
| `run_prepare_radius_chunks` | `8` | During the countdown, the square of chunks loaded around the entrance (and the raid spawner), besides the run area. Match it to the run dimension's view distance. Max 16. |
| `debug_logging` | `false` | Verbose `[debug]` INFO logging of teleports, reconnect decisions and the chunks a run keeps loaded ("home chunks: ... kept" and "... let go" for the way home). |
| `downed_spectator_radius` | `16` | How far (blocks) a downed run player with no standing teammate to watch may fly from where they went down before being put back. `0` or less pins them to the spot (1 block of slack). See [Downed players watch their party](#lobbies-parties-and-instances). |
| `dungeon_respawn_min_ticks` | `200` | A downed **dungeon** player waits the controller's respawn time, but at least this (ticks; 20 = 1 s). A protect room adds 50% on top. |
| `respawn_per_death_ticks` | `100` | Each earlier death of the same player in the same **dungeon or raid** run adds this to their wait (counted per run, kept across restarts). |
| `respawn_per_death_max_ticks` | `1200` | Cap on that extra. |
| `respawn_invulnerable_ticks` | `20` | After a dungeon or raid respawn the player can't be hurt for this many ticks (0 = off). Ends early on their first swing or the first damage they deal; void and /kill still hurt. |
| `run_briefing_runs` | `3` | A player's first this-many runs of each type (dungeon, raid, arena, counted apart; practice runs don't count) start with a gray chat line on how runs work: the run details key, that `/exit` forfeits, what a death takes off the timer and, with hardcore, that a death puts you out. Numbers come from the run's controller. 0 = off. |
| `raid_respawn_together` | `true` | Downed **raid** players come back together at the next mark of a shared clock (all countdowns and the party bar show the same time). The interval is each raid controller's "Respawn interval (s)" (admin screen, default 60 s). `false` = each on their own timer: the controller's interval plus the per-death extra. |
| `raid_per_death_extra` | `false` | With `raid_respawn_together`: earlier deaths (`respawn_per_death_*`) delay a player past the shared mark. |
| `raid_respawn_wave_ticks` | `1200` | Fallback interval for a raid controller whose interval is 0. |
| `raid_start_wait_seconds` | `300` | Raids with a START button: how long the party may wait before pressing it. The HUD counts down, chat warns at 60 s and 10 s, then the raid is lost and the instance is free again. `0` = no limit. |
| `relic_refill_boss_room` | `true` | With Prisms_LD: every player of the run gets their relic charges back when the party reaches the dungeon's boss room (the Final room), once per run. `false`: only at the start and the end of a run. |

Downed players see their countdown on the action bar ("Respawn in 12 s · Watching Bob", arenas: "Respawn with the
next wave"), and their party sees a red boss bar naming everyone downed and their time left while anyone is.

## File locations

| What | Where |
|---|---|
| Config | `config/arenas_ld.json` |
| Instances, lobbies, queue, invites, tier settings, leaderboards, in-flight runs | the controller block's own NBT, i.e. that chunk |
| Rooms, doors, respawn points, objectives, room rewards | the Room Controller block's NBT |
| Dungeon files (4.52.0; runs use them since 4.53.0 once linked) | `data/<namespace>/arenas_ld/dungeons/<name>.json` in a datapack; working copies in `config/arenas_ld/dungeons/<namespace>/<name>.json` win (see [docs/DUNGEON-FILES.md](docs/DUNGEON-FILES.md)) |
| Lifetime player stats | `<world>/data/arenas_ld_player_stats.dat` |
| Activity ids and what the API reports about each | `<world>/data/arenas_ld_activities.dat` |
| Pending ejects for players offline when a run ended | `<world>/data/arenas_ld_pending_restores.dat` |
| Reward commands waiting for winners who were offline | `<world>/data/arenas_ld_pending_reward_commands.dat` |
| Saved pre-run scoreboard teams | `<world>/data/arenas_ld_party_teams.dat` |
| Finished runs (run stats history, 30 days) | `<world>/arenas_ld/runs/` (`<runId>.json.gz`, `index.jsonl`) |

Because lobbies, instance links, tier settings and leaderboards live in the controller's block entity,
**breaking or replacing a controller block destroys all of them.** Only the world-level files above
survive it (and the activity index forgets the broken controller).

## Addon API

`net.ledok.arenas_ld.api.ArenasApi` (common module, server side) lists the activities with their
enabled difficulties, opens an activity's lobby screen for a player, lets other mods veto entry through
an entry gate, reports every finished run, and gives staff tools each activity's live status, a
teleport to its controller, its admin screen from anywhere, renaming, ending runs and forgetting stale
entries. Eden_LD's Activities tab uses it; Arenas_LD never depends on its callers. See [API.md](API.md).

## Compatibility

| Mod | Required | What it adds |
|---|---|---|
| Fabric API | Fabric only | Required on Fabric. The NeoForge build needs nothing extra — no Forgified Fabric API; the shared code talks to each loader through its own small platform layer. |
| VectorLib ≥ 0.7.2 | yes | Every screen and HUD. **Bundled in both jars** — no separate download. |
| [BusyLib](https://github.com/ledokua/BusyLib) | yes | The cross-mod "player is busy" flag that stops a player being in two activities at once. **Not bundled**, and it has no published release yet — build it from source (`./gradlew build`) and drop the jar in the server's `mods/` folder next to Arenas_LD. |
| Economy_LD | optional | Currency rewards and the inbox that delivers loot to offline players or a full inventory. Without it, currency is skipped silently and an offline player's items are logged and lost. |
| [Pufferfish's Skills](https://modrinth.com/mod/pufferfishs-skills) | optional | Skill XP on tier and room rewards. Every call is guarded, so the XP part of a reward is simply skipped when absent. |
| Prisms_LD | optional | Its rescue module: a deadly hit in a run puts a player on the ground, where the party can help them up. Only when their time there is over do they die: in a dungeon or raid they are then out until the party wins, as in hardcore (no respawn, no time penalty), and the lobby doesn't offer hardcore there. Arenas keep their rules. Its own effects (0.5.0 and later) that end by a death or by the end of a run end in runs too. |
| Eden_LD | optional | Its Activities tab lists the activities, locks them by player level through the [entry gate](#activity-ids-and-the-entry-gate) and opens their lobby screens; its card art, levels and visibility settings live in Eden. Uses the [API](API.md); Arenas_LD has no dependency on it. |
| [LuckPerms](https://luckperms.net) | optional | [Reward perks](#luckperms-reward-perks) from player/group meta: extra loot rolls and currency / XP multipliers for raids, dungeons and the mob arena. Same API on Fabric and NeoForge; without it everyone gets the defaults. |

Both jars are side `BOTH` and load on client and server. The Fabric jar pins Minecraft to exactly
1.21.1; the NeoForge jar accepts `[1.21.1,1.22)`. Java 21.

One gap to plan around: **Economy_LD has no NeoForge build**, so on NeoForge currency rewards and the
reward inbox effectively do not exist, even though Arenas_LD's own integration is loader-neutral
reflection.

### Network protocol

Since 4.61.0 the client and server compare an Arenas protocol number (`ArenasNetwork.PROTOCOL`, now `1`) at login.
**Bump it whenever a payload codec or a synced data-component codec changes** (a field added, removed, reordered or
retyped; a payload added or removed). A client with a different number is refused with "Arenas_LD versions differ
(server protocol X, client Y): update your modpack" instead of being kicked mid-run with "Network Protocol Error".
On Fabric the client announces the number through the configuration channel `arenas_ld:protocol_<number>`; clients
from before 4.61.0 have no such channel and are let in (one log line), so the check needs no forced pack update.
On NeoForge the number is the payload registrar's version.

## Game tests

For developers: `./gradlew :fabric:runGametestServer` runs the game tests on a headless Fabric server and writes
`fabric/build/gametest-report.xml`. `-PgametestSkipSlow=true` passes the long boss minion tests (evoker, lich) at
once; CI runs it that way after the build, as a non-blocking step, and uploads the report. The 4.47.0 restart tests
cover a controller's save and reload, dungeon and raid disconnect grace (back in time, and past it), a run ending
while its player is offline, a hardcore raider who drops (4.62.2), and the store that sends such players home on their next login.

## License

MIT — see [`LICENSE.txt`](LICENSE.txt).
