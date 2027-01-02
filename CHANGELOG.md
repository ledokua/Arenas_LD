# Changelog

## 4.63.8

Teleports wait for their destination, and the fixes of the review of 2027-01-02. Mostly **server side**; no wire format
changed, old clients can join (a few new chat texts carry fallbacks). The same as 4.62.8, on 4.63.7
(proximity), plus what is marked "4.63.8 only".

**Teleports**

- **The way home stays loaded during a run** (the few chunks around the spot each player came from), so the end of a dungeon,
  raid or arena no longer waits for that area to load while the server stands still.
- **A run starts when its entrance is loaded**, at most 5 s later than before. The log says when it waited, and warns when it
  started without.
- A player whose way home fails is kept for their next login; the others go home as usual. Before, the whole party stayed.
- A way home into a dimension that is gone leads to the world spawn.
- Who was sent home is saved at once, so a server crash right after a run doesn't put them back into the instance.

**Runs and rewards**

- Rewards are paid once per player and the run always ends, also when another mod or a loot table fails on the way. The log
  then names the player and what they may have missed, currency with its amount.
- First-clear and weekly rewards are only used up when something came out.
- No start while a member is on the death screen ("Can't start: ... is on the death screen").
- **Hardcore arenas pay** (4.63.8 only, not in 4.62.8): each player gets the normal end reward once, when they fall, for the
  waves cleared by then, and their wave goes on the leaderboard. Before, whoever died got nothing.
- **Coming back to an arena is fair** (4.63.8 only): leaving never costs the place and never heals or revives. In at once
  between two waves, after the whole party was away, after a restart (full health) and when nobody else stands; the run
  waits up to 5 minutes for the last one standing.
- Dungeons without doors: a fight that asks for several players (`minPlayers`) asks for no more than are still standing.
- Arenas: the wave reached counts for the leaderboard and the player's best also after **Exit Now**. An arena everyone has
  left closes at once. Players who are offline between two waves stay down instead of counting for the next wave.
- Raids with a START button: the boss is made for the players who are still there, the time limit starts in full with the
  boss, and a raid with one life each ends when everybody is out before START. The owner's name survives a restart.
- Raids: nobody is respawned before they are fully back after a disconnect.
- The countdown of a SURVIVE room survives a restart (to about 10 s).

**Lobbies**

- Dungeons: a member who stays offline past the timeout leaves the lobby, as in raids and arenas; before, only a lobby with
  nobody online was closed, and an offline owner blocked it. Everywhere a leaving owner hands over to someone online.
- Dungeons: who takes back "ready" takes the lobby out of the queue. One reminder that it is your turn instead of one every
  20 s (raids too).
- Accepting an invite says why it didn't work: expired, full, or already started.
- The invite picker offers a player again after they refused or let the invite run out.
- The waiting time in the queue message is translated.

**Setup**

- Bulk edit: a change of **Auto start** alone is found and applied.
- `/arenasld activity restore` takes every value the admin screens can save (a multiplier of 0, a raid without a time
  limit), and drops a controller's broken save also when its settings already match.
- `instance accept_loaded` and renames through the API are in the admin log and the snapshot.
- Tier multipliers keep up to 4 decimals in the admin screens (2 before).
- An empty entry in a config list (`["a", ]`) is ignored with a warning.
- Config copies of dungeon and raid files are written in one step.

## 4.63.7

Prisms_LD's own effects hear of deaths and run ends (ordered 2027-01-01). **Server only**; no wire format changed. Without
Prisms_LD, or before its 0.5.0, nothing changes. The same as 4.62.7, on 4.63.6 (proximity).

- **A death in a run** (dungeon, raid or arena: downed, one life, hardcore) ends the effects that end by a death, such as
  Unstoppable. Runs stop Minecraft's own death, so Prisms_LD never heard of it and the effects ran on. Not on the ground,
  where the party can still help, and not for a lethal hit after the fight.
- **The end of a run** ends them too: at once when a dungeon is won or lost, and for everyone on the way home.
- Both are told through `EffectsApi.happened`, by reflection (`RescueCompat.died`, `RescueCompat.runOver`).

## 4.63.6

"Leave" in a hub leaves the lobby from any dimension. **Server only**; no wire format changed. The same as 4.62.6, on 4.63.5
(proximity).

- Fixed: with the lobby shown in a hub (Eden_LD), **Leave** went back to the list but the player stayed in the lobby, with
  no message, unless they stood in the controller's own dimension with its chunk loaded. Dungeons, raids and arenas. The
  screen closes right behind the "leave" packet, and the server then looked for the controller in the player's dimension
  only. It now leaves the player's own lobby at that controller, wherever the player is.

## 4.63.5

Health multipliers also work for spawners without a max-health row (LeDok 2026-12-27). Server side; no wire format
changed. The same as 4.62.5, on 4.63.4 (proximity).

- **A mob whose spawner has no `minecraft:generic.max_health` row** now gets the health multipliers on its own max
  health: the tier's and the party's in dungeons and raids, the party's and the wave's in arenas. Before, it spawned
  with the same health on Easy and Nightmare while the lobby promised more. A spawner with the row is unchanged.
- **Its minions** get the same health scaling, unless *Scale minions* is off.
- A row written as `generic.max_health`, without `minecraft:`, is scaled too.
- The *Difficulty card* switch still hides the mob-health line in the lobby; its hint no longer says the multiplier
  needs the row.

## 4.63.4

One life with Prisms_LD, 5 minutes to rejoin in hardcore, and LeDok's answers to the four open audit points. No wire
format changed; new chat texts carry fallbacks for older clients. The same as 4.62.4, on 4.63.3 (proximity).

- **With Prisms_LD** (LeDok 2026-12-25): a deadly hit injures a player; one who isn't helped up in time dies and is out
  until the party wins, in every dungeon and raid. No respawn, no time off the timer; the run is lost when everyone is
  out, so alone at the first deadly hit. The lobby doesn't offer hardcore for dungeons and raids any more; a lobby or run
  that has it keeps it. Arenas are unchanged. Without Prisms_LD nothing changes.
- **Hardcore raids and arenas:** 5 minutes to come back after a disconnect, like every other run (the controller's
  disconnect grace), instead of 60 s (LeDok 2026-12-25). They still return with the health they left with. After it they
  are out of the raid, without its rewards. If only a disconnected player is left, the raid waits for them that long.
- Fixed: an arena whose players were all away (a player alone who lost the connection, or everyone after a server restart)
  was lost the moment the first of them came back. It waits until they are back in, as meant.
- **M11:** a raid waits at most 5 minutes for START (`raid_start_wait_seconds`, 0 = no limit). The HUD counts down, chat
  warns at 60 s and 10 s, then the raid is lost and the instance is free again. The time waited is saved.
- **L3:** a run whose last room lost its Room Controller is still won, and the log now has an error with the dungeon, the
  instance and the room.
- **L15, L18:** stay as they are (a staff end or a missing spawner pays the wave reached; luck counts for loot rolls).

## 4.63.3

Prisms_LD's rescue module works in runs (optional, by reflection; without it nothing changes). **Server only**; no wire
format changed. The same as 4.62.3, on 4.63.2 (proximity).

- A deadly hit in a dungeon, raid or arena asks the module first (`RescueCompat`). A player it puts on the ground is no
  death for the run: no penalty, no respawn wait, no hardcore out. When their time there is over, the run handles the
  death as before.
- Players on the ground stand up when the fight ends, when they leave the run or are sent home (also on login), and when
  an arena wave is cleared. They stay on the ground when the party enters the next room (they are moved along) and when
  they disconnect and rejoin.
- A REACH_ZONE room doesn't count them, they trigger no encounter in a dungeon without doors, and SURVIVE_UNTOUCHED is
  failed as by a down.
- Relic charges (a rescue costs one) come back at the start, at the boss fight and at the end of a run (LeDok 2026-12-24).
  - Start: done by Prisms_LD.
  - Boss fight: at a dungeon's boss room, once per run, for every player of the run; `relic_refill_boss_room: false` turns
    it off. A raid's boss fight is its start.
  - End: when a player is sent home, however they leave the run (also at login), as with their health.

## 4.63.2

Leaving the server during a run is handled on the server thread (Fabric). **Server only**; no
wire format changed. The same as 4.62.2, on 4.63.1 (proximity). NeoForge already worked this way.

- Fixed: when a connection dropped, Fabric reported it on the network thread, where no run controller can be read:
  - dungeons told the party "0s to rejoin" instead of the real time, and the run changed next to the server tick;
  - raids and arenas skipped their disconnect handling; only the check for players without a disconnect record (4.61.0)
    caught them.
- **Hardcore raids and arenas** (LeDok 2026-12-23): a player who disconnects has 60 seconds to come back, standing at
  the respawn point with the health they left with. After that they are out: a raider as if they fell (they can come back
  to spectate and are rewarded if the party wins), an arena player out of the run. A server restart doesn't count.
  Dungeons keep the usual grace.
- **What else players will notice**, as the README already said: leaving a timed raid (not hardcore) takes the death time
  penalty off the timer, and the raid party is told how long the player has to rejoin.

## 4.63.1

API for a mod that shows allies' health itself (Eden_LD's ally frames, player suggestion 57). **Server only**; no wire
format changed (protocol stays 1). The same as 4.62.1, on 4.63.0 (proximity).

- `ArenasApi.runAllies(server)`: every player in a run with all members of it and their state (alive, downed with the
  seconds left, out, offline).
- `ArenasApi.setAllyFramesHost(predicate)`: those players get no Arenas ally sidebar, in runs and parties. Without a
  host the sidebar stays.
- Fixed: a player who left a run (`/exit`, or offline too long) kept seeing its members in the ally sidebar until that
  run ended, even from another run. They see their party or new run now.

## 4.63.0

Proximity progression for file dungeons (opt-in, `"progression": "proximity"`). **Server and client**, either order:
no wire format changed (protocol stays 1); the client part is the new lang keys only (the server sends every new text
with its English fallback). Includes 4.62.0. Doors files, block dungeons and raids are unchanged.

- **Format** (docs/DUNGEON-FILES.md "Proximity progression", schema updated): `progression` (`doors` default, not
  written), `encounters` (ordered room keys, the last = `finalRoom`), `proximity` {`warningTicks` 60, `checkInterval`
  5, `minPlayers` 1, `retryTicks` 40, `maxRetries` 5}, room `triggers` (boxes vs a player's feet block), spawn
  `alternatives` (backup spots relative to `at`), `testNoPayout`. Old files decode and re-encode unchanged.
- **Runs**: no door arming, lock-in, room-entry teleport, vote or door glow. Every `checkInterval` ticks only the
  current encounter's triggers are tested against eligible players (online, alive, not spectator, not downed, same
  world); `minPlayers` inside → warning (markers + "Get ready"), nobody → cancelled, re-checked on the spawn tick.
  The pack spawns all at once after a free-spot check (loaded, floor, room for the body, no player), using
  alternatives; a blocked spawn tells the party and retries after `retryTicks`, `maxRetries` blocked spawns in a row
  end the run (LOSS_FORCED). One encounter at a time; a retreat leaves the pack (no refill, heal or teleport). The
  win needs the recorded death of the final encounter's tracked boss; a boss gone without dying ends the run without
  a win. Restart: progress saved by room key, a warning becomes dormant, an active pack is matched by UUID.
- HUD "Find / Warning / Blocked / Fight" + the encounter name; one `[proximity]` log line per transition;
  `/arenasld dungeon proximity <x y z>` (staff debug: state, players in triggers, live mobs with HP and summons,
  JSON line); `/arenasld dungeon edit <id> progression|encounters|testnopayout`. The Dungeon Tool refuses doors on a
  proximity file; triggers and alternatives are edited in the JSON.
- **Checks**: 22 new codes (e.g. `encounter_no_triggers`, `triggers_overlap`, `final_boss_count`,
  `doors_in_proximity`, `alternative_in_block`); a proximity file with errors doesn't start.
- **`testNoPayout`** (any file dungeon): no completion payout, room rewards, leaderboard entry, run hooks or run
  record/stats; proximity mobs drop no loot or XP; the cooldown still applies; one `[proximity] WIN (testNoPayout,
  nothing paid)` line.
- Tests: unit tests 246/246 (24 new: machine, codec, checks, run save); game tests 191/191 (4 new proximity tests).

## 4.62.0

The Low findings of AUDIT.md (LeDok 2026-12-20). **Server and client**, either order: no wire format changed (protocol
stays 1); the client part is UI polish only. Includes 4.61.0.

- Dungeons: **L1** stray mobs of earlier runs swept from the held chunks; **L3** a legacy room that loses its controller
  counts as cleared (respawns and disconnect expiry keep ticking); **L4** START chat once per run, prompt hidden at run
  end / `/exit` / grace, `pressStart` checks the phase (raid too); **L5** door glow removed on disconnect/reconnect;
  **L6** linear/branching mode saved at start; **L7** no downing after a loss, the current room's mobs are removed;
  **L8** a throw during start is rolled back, `ownerName` saved; **L16** room-clear XP uses the XP level window.
- Raids and arenas: **L9** a broken raid spawner ends the raid (LOSS_FORCED); **L10** dying split slimes discarded
  without splitting; **L11** no downing during CLOSING (stood up at the respawn point); **L12** the shared respawn wave
  can't be missed; **L13** dying split parts discarded at raid end; **L14** instances stuck RUNNING without a run are
  freed; **L15** a wipe/timeout pays the cleared waves only.
- Rewards: **L17** the controller chunk and the players are saved at run end, pending reward commands at once;
  **L19** Arenas blocks are `#wither_immune`/`#dragon_immune`, currency and XP capped at 1,000,000,000 per payout,
  LuckPerms bonuses clamped to −100%…+1000%.
- Client/UX: **L20** missing lang keys, uk raid lobby title, START texts sent with fallbacks for older clients;
  **L21** reward commands no longer sent to lobby viewers, Dungeon Tool shift-scroll only without a screen, "+N more"
  loot card, kick needs a second click, file view cleared on disconnect and capped at 512 rooms, telegraphs per
  dimension.
- Performance: **L22** controllers saved on change or every 1200 ticks (all on server stop) instead of every tick,
  lobby actions rate-limited (burst 20, then 10/s), Dungeon Tool view needs builder rights, server-stop clears, null
  `rental_*` config values sanitized, dead `deliverCurrencyByName` removed.
- Not done: **L18** (luck in loot rolls) needs LeDok; L3 last-room and L15 staff-end payout questions for LeDok;
  L8 State decoding, L13 first half, L21 Rewards tab / HUD work, L22 heal-label walk not worth fixing (see AUDIT.md).
- Tests: game tests 187/187 (2 of 3 runs; one run hit the known `roomSetupOverviewEditTickets` chunk-load timing
  flake), unit tests 222/222.

## 4.61.0

The Medium findings of AUDIT.md (LeDok 2026-12-20). **Server and client** (the client part: the real "Leave Queue",
boss bars, the protocol channel); a 4.58.0–4.60.x client still works with this server. Includes 4.60.4.

- **M1** dungeon/raid file ids may not contain `.` (no `..`), the path must stay in `config/arenas_ld/<kind>/`, and
  `new` refuses an existing file.
- **M2** dungeon invites need an online invitee, don't repeat a pending invite (and its chat lines), at most 16 pending
  per lobby.
- **M3** a current room reset mid-run (branching dungeons) is activated again instead of caging the party; a run
  restored from disk re-applies its door states on its first tick.
- **M4** a file dungeon keeps the file it started with for the whole run (also across a restart), saves room keys and
  the current room's doors, re-maps rooms by key when the file changes, and a lost room opens its doors.
- **M5** after a restart, a missing run mob counts as dead only once the chunks around the run's held chunks have their
  entities loaded too (at most 200 ticks), and the end of the close timer waits for entities before despawning.
- **M6** raid and arena: a participant a crash left absent (offline, no disconnect on record) is treated as
  disconnected, so the grace removes them (an untimed raid no longer runs forever; an arena wipe is seen).
- **M7** raid leaderboard time = win − boss spawn (START raids) or run start, saved on the run; no close timer.
- **M8** the raid leaderboard lists only players still in the run at the win.
- **M9** arena wave mobs past the battle radius (+4) are put back in the arena every second.
- **M10** arena players who leave for good (/exit, grace, hardcore knock-out) leave the running lobby; members offline
  at launch are dropped from it, as raids do.
- **M12** "Leave Queue" (raid and arena) takes the party out of the queue and keeps it (new `raid_leave_queue` payload;
  arena `dequeue` action). An older client still sends "leave".
- **M13** vanilla boss bars are hidden only while the run HUD shows a boss HP row (arena boss bars show again), and
  move below the run HUD.
- **M14** network protocol number (`ArenasNetwork.PROTOCOL`, 1): Fabric refuses a client with a different Arenas
  protocol at login with a clear message; clients without it (4.60.x and older) are let in. NeoForge `versioned` uses it.
- **M15** a winner who can't be paid XP (offline, no Puffish Skills) keeps the loot and currency a "to XP" modifier
  would have converted.
- **M16** Economy_LD item delivery reports failure; failed or unavailable inbox deliveries drop at the player's feet
  instead of vanishing; every Economy_LD future is watched.
- **M17** the run-record cache keeps at most 8 records / 100,000 events (was 64 full records); older ones are read
  from disk.
- Not done: **M11** (raid START wait limit) needs LeDok's value.
- Tests: game tests 178/178, unit tests 204; new MediumAuditGameTests, busy/invite/leash tests and unit tests. Some
  timing-fragile game tests were made robust (own batches, persistent test mobs, a clock-based wait).

## 4.60.4

The three High findings of AUDIT.md (2026-12-19). **Server only.** Includes 4.60.3.

- **H1:** players who left an arena run (/exit, hardcore knock-out, expired disconnect grace) no longer get the wave
  loot, wave heal and gear repair, or the run's chat lines (`onlineParticipants` skips REMOVED participants).
- **H2:** a run tick that throws no longer crashes the server. `RunTickGuard` logs it; after 20 failed ticks in a row
  the run is force-ended as staff would; if the ending fails too, the run stops being ticked until the next restart,
  so the server keeps running (the 2026-12-06 bug would have ended one run instead of crash-looping live).
- **H3:** raid and arena players who reconnect into a restored run are marked busy again (BusyLib keeps busy marks in
  memory only, so a restart dropped them); dungeons already did this.
- Tests: unit `RunTickGuardTest`, game test `busyAfterRestart`, and `arenaExitMidRun` checks H1.

## 4.60.3

**Server only.** Includes 4.60.2 and 4.53.3 (shipped to live from branch hotfix-4.53.2).

- **Currency cap** (from 4.53.3, LeDok 2026-12-11): one player's currency from one payout (raid/dungeon completion,
  dungeon room, arena summary) is at most `currency_cap_per_level` (default 25) × the tier's run level, after every
  modifier; `currency_cap_unleveled` (default 0 = none) for payouts without a run level. The breakdown shows "cap N".
- **Transaction log** (from 4.53.3): every currency payout writes an Economy_LD transaction row (RAID_REWARD /
  DUNGEON_REWARD / ARENA_REWARD, note: activity · difficulty · Lv N); Economy_LD 1.0.9's logged give, else give +
  logTransaction.
- Tests: unit `CurrencyCapTest`.

## 4.60.2

**Server only.** Includes 4.60.1 and the 4.53.2 live fix.

- **Crash fix (from 4.53.2):** a cleared dungeon room's reward crashed the server ("AbstractMethodError:
  RoomControllerBlockEntity.getBlockPos is abstract"), in every build since 4.53.0. RunRoom's position method is now
  `roomPos()`: named like Minecraft's `BlockEntity.getBlockPos`, it was renamed in Minecraft's class in the built jar
  but not in ours. Game tests run with dev names and can't see this.
- `build` now runs `checkRemap` on both loaders (`tools/check_remap.py`): every class in the built jar must implement
  all of its interfaces' methods, so this kind of bug fails the build.
- `.gitignore` no longer hides the source package `dungeon/build/` (BuilderAccess), which was missing from the commits.

## 4.60.1

**Server only.** Includes 4.60.0.

- Raid files keep the boss's scoreboard team: new optional `"team"` (blank = the default `arenas_ld`); `raid export`
  copies the spawner's team (it used to drop it with a warning), `raid check` lists a different team under
  `instance_differs`, and `/arenasld raid edit <id> team <name>|clear` sets it. The boss's minions join its team, and
  Mobs_LD counts teammates as allies, so a converted raid now behaves exactly as before.

## 4.60.0

The raid START button (LeDok 2026-12-05: "for raids, the same press spawns the boss"). **Server only.** Includes 4.59.0.

- A raid file with `"startButton": true` (`/arenasld raid edit <id> startbutton true`) brings the party to the entrance
  without the boss: every member sees START at once, any member presses it, a 3 s countdown (3, 2, 1) follows, then
  the boss spawns and the raid timer starts. While waiting there is no timer and no boss; downed and disconnected
  players are handled as usual, and a raid everyone left ends.
- The same chat fallback as dungeons: **[START]** runs `/arenasld start`, which now presses a raid's START too.
- The waiting state and countdown are saved with the run. Block-built raids come later.
- Tests: game test `startButtonRaid`.

## 4.59.0

The dungeon START button (LeDok 2026-12-05). **Server only** (the button itself is Eden_LD 1.3.149's click layer).
Includes 4.58.0.

- A dungeon file with `"startButton": true` (`/arenasld dungeon edit <id> startbutton true`) starts its run with a
  START button instead of the walk-in lock-in: the start room's way in stays closed, every party member sees START
  at once (no waiting for the others), any member presses it, a 3 s "Get ready" countdown with the spawn markers
  follows, then the way in opens fully with the first wave. No teleport inside the dungeon, no lock-in. Later rooms
  keep their door or auto start.
- Without Eden's click layer (or on an older client) the player gets one clickable chat line, **[START]**, which runs
  the new player command `/arenasld start`.
- The waiting state is saved with the run (a restart keeps the button).
- Block-built dungeons and raids (where the press will spawn the boss) come later.
- Tests: game test `startButtonRun`.

## 4.58.0

API only (no behavior change). Includes 4.57.0.

- `ArenasApi.PromptProvider`, `Prompt`, `PromptStyle`, `PromptAnchor`, `setPromptProvider`, `promptPressed`: the seam
  for clickable buttons through Eden_LD's click layer (mirrors `EdenClickPrompts`). Nothing shows a prompt yet; the
  room START button (no walk-in teleport, no lock-in) comes next. API.md "Click prompts".
- Tests: unit `RunPromptsTest`.

## 4.57.0

Raid files step 5 (docs/PLAN-raid-files.md): the Dungeon Tool edits raid files. **Server and client** (screen and
overlay). Includes 4.56.1.

- The Dungeon Tool's **Dungeon file** mode also takes a Raid Boss Spawner that runs a raid file: the arena box, the
  entrance, the respawn points and the boss's spot are drawn in the world. Right-click the air to pick what clicks do:
  Box A, Box B, Entrance, Respawn (toggles), Boss. Entrance, respawns and the boss stand on top of the clicked block.
  Every edit writes the working copy in `config/arenas_ld/raids/` and loads it; a raid already running keeps its file.
- New S2C `raid_file_view` packet, only sent to clients that know it. No change to the tool's item data, so older
  clients don't break: they just get no raid view or raid buttons.
- Tests: game test `raidFileTool`.

## 4.56.1

**Server only.** Includes 4.56.0.

- `/arenasld raid doors` loads its chunks 2 a server tick instead of all at once (on TEST the one-tick scan of 28
  raid instances stalled the server 8 s). The command says how long the search takes and prints the result when it's
  done; one search at a time. Safe to run on live with players online.
- Tests: game test `legacyDoorScan`.

## 4.56.0

Raid files, phases 1–4 of docs/PLAN-raid-files.md (dungeon files phase 6). **Server only.** Includes 4.55.0 (which
still needs the client update for the Dungeon Tool).

- **Raid files**: a raid's boss, entrance, respawn points and optional arena box in
  `data/<ns>/arenas_ld/raids/<name>.json` or a working copy in `config/arenas_ld/raids/<ns>/`. Schema
  `docs/raid-file.schema.json`. Raids keep their own run code; only the setup moves (why: docs/PLAN-raid-files.md).
- **`/arenasld raid list|check|export|new|link|unlink|edit|doors`**. `link` refuses while an instance's own setup
  differs from the file (`instance_differs`), unless `force`. `doors` lists the legacy raid doors still in use.
- A linked instance runs the file: boss, entrance (always in the spawner's dimension), respawns. With a box, the
  stray-boss sweep searches the box (plus 8 blocks) and the start preload loads the box's chunks. A `/reload` during a
  run doesn't move it. A missing file refuses the start with the reason.
- The Dungeon Tool's entrance, mob-spawn and respawn modes refuse on a linked raid spawner; its screen says its setup
  is unused. `instance check` and `activity check` read the file.
- Internal: the file loader is shared (`ActivityFiles<T>`); dungeon files behave as before.
- Tests: unit `RaidFileTest`, game test `fileRaid`.

## 4.55.0

Dungeon files, phase 5 of 5 (docs/PLAN-dungeon-files.md). **Server and client** (the tool screen and overlay).
Includes 4.54.1.

- **Dungeon Tool "Dungeon file" mode** (operators): click a boss spawner that runs a dungeon file; the file is drawn
  in the world (room boxes, doorways, respawn points, spawn blocks, mob spots; the picked room bright). In the tool
  screen pick what clicks do (box corner A/B, doorway, respawn point, spawn) and the room, or add a new room. Clicks
  add, or remove when clicked again; every edit writes the working copy in `config/arenas_ld/dungeons/` and loads it.
- **`/arenasld dungeon new <id> [x y z]`**: an empty file, linked to the boss spawner at x y z (taking its activity).
- **`/arenasld dungeon edit <id> …`**: rooms (add, remove, name), start and final room, auto start, and a spawn's mob,
  count, wave, boss flag or removal.
- New S2C `dungeon_file_view` and C2S `set_dungeon_tool_file_target` packets; the tool keeps the picked room and
  action (`file_room`, `file_action`).
- Tests: unit `DungeonFileEditTest`, game test `dungeonFileTool`.

## 4.54.1

**Server only.** Includes 4.54.0.

- `dungeon export` writes each doorway as its canonical block (the lowest one). Rooms linked before door links were
  canonicalized may name different blocks of one doorway (Desert Temple did), which made the file's own check warn
  that rooms weren't connected; runs were unaffected (they always match whole doorways).

## 4.54.0

Dungeon files, phase 4 of 5 (docs/PLAN-dungeon-files.md). **Server only.** Includes 4.53.1.

- **`/arenasld dungeon export <activity> [instance] [id] [replace]`** converts a block-built dungeon into a dungeon
  file: rooms (keyed by name), spawns (the boss spawner as a `boss` spawn), doors, respawns, objectives (protect
  position and zone moved to the anchor), rewards, Start/Final rooms; a guessed box per room (`boxGuessed`). It writes
  the working copy `config/arenas_ld/dungeons/<namespace>/<path>.json` (not a separate `exports/` folder as first
  planned, so export → check → link needs no file move), loads it at once, and checks it. It never overwrites without
  `replace`, and nothing runs the file until it's linked.
- docs/DUNGEON-FILES.md: converting, and the steps for an agent.
- Game test `dungeonExport` (export, JSON round trip, clean check, the same door graph as the blocks once linked).

## 4.53.1

**Server only.** Includes 4.53.0.

- **Flat loot rolls perk** (LeDok 2026-12-05: Prime = +2 rolls in dungeons and raids, not a percentage, since a dungeon
  run drops far more than a raid): LuckPerms `arenas_ld.loot_flat`, or per mode `arenas_ld.<mode>.loot_flat`. It adds
  N rolls to a run's completion payout (dungeon or raid win) before any percentage, once per run: room clears and arena
  wave rows don't get it. The breakdown shows it as "<bonus_name> +2". Where it applies, the old
  `dungeon_loot_rolls` / `raid_loot_rolls` keys are no longer read.
- README: the old `arena_loot_rolls` key isn't read (the config's `arena_player_row_rolls` replaced it); the docs said
  otherwise.
- Unit test `LuckPermsFlatLootTest`.

## 4.53.0

Dungeon files, phase 3 of 5 (docs/PLAN-dungeon-files.md). **Server only.** Includes 4.52.0.

- **File dungeons run.** `/arenasld dungeon link <id>` links a file to every instance (boss spawner) of its
  `activity`; `link <id> <x y z>` links one boss spawner; `unlink <x y z>` and `unlink all <activity>` go back to the
  linked Room Controllers. Refused while a run is in the instance. The link is saved on the boss spawner (it travels
  with a pasted copy).
- A linked instance takes its rooms from the file: spawns (same spawning as the Mob Spawner block, `boss: true`
  marks bosses), doors (the phase blocks stay in the world), respawn points, objectives (PROTECT, SURVIVE,
  REACH_ZONE, KILL_BOSS), rewards and auto start all work as with blocks. File dungeons always use the door graph
  (start and final room). Linked Room Controllers are ignored.
- Room run state is saved on the boss spawner, so a restart mid-run resumes. After `/reload` a changed file is used
  from the next run; a run keeps the rooms it started with.
- A linked file that isn't loaded refuses the run with a message; `/arenasld instance check` runs the file's world
  checks on file-linked instances; `dungeon check` warns about instances not linked yet.
- Internals: `RunRoom` (what the run asks of a room; the Room Controller and `FileRoom` implement it) and
  `RoomSource` (block or file rooms) replace every `RoomControllerBlockEntity` lookup in the run lifecycle and the
  room graph. Mob spawning moved into `RunMobSpawning`, shared by the block and file spawns.
- Game test `fileDungeonRun` (a two-room file dungeon from start to win, with auto start and the saved state).

## 4.52.0

Dungeon files, phase 2 of 5 (docs/PLAN-dungeon-files.md). **Server only**; runs don't use the files yet (phase 3).
Includes 4.51.0.

- **Dungeon files load:** `data/<namespace>/arenas_ld/dungeons/<name>.json` from datapacks, and working copies in
  `config/arenas_ld/dungeons/<namespace>/<name>.json` that win over the datapack file of the same id (LeDok
  2026-12-05: the Dungeon Tool will edit those). Both load on `/reload`; a broken file is kept with its error.
  Format: docs/DUNGEON-FILES.md; JSON schema: docs/dungeon-file.schema.json.
- **`/arenasld dungeon list`** lists the loaded files; **`/arenasld dungeon check <id>`** checks one: the file itself
  (rooms, unknown mobs and loot tables, waves and counts, boxes, PROTECT / REACH_ZONE setup, start entrance,
  connections), then every loaded instance of its activity in the world (the anchor is a boss spawner, doors are
  phase blocks, doorways connect every room to the start, no mob or respawn inside a block). Never loads chunks.
  One line per finding, then one JSON line with stable codes for agents.
- Tests: `DungeonFileTest` (parse, round trip, file checks, config copies), game test `dungeonFileWorldChecks`.

## 4.51.0

Dungeon files, phase 1 of 5 (docs/PLAN-dungeon-files.md, LeDok 2026-12-05). **No visible change**; server and
client. Includes 4.50.0.

- The room wave machine (alive and boss mobs, waves, SURVIVE / REACH_ZONE / PROTECT progress, activated and
  cleared) moved out of the Room Controller block into `RoomState`, which runs against a `RoomHost` (the room's
  objective, spawns, protect position and goal zone) and `RoomSpawn`s (a room's mob sources). The Room Controller is
  one host, with its spawner blocks as spawns; rooms from dungeon files will be the other. The block's methods and
  its save format are unchanged, so existing dungeons and saves work as before.
- New unit test `RoomStateTest` (save round trip, tracking).

## 4.50.0

Room auto start for linear dungeons (LeDok, 2026-12-05). **Client and server update** (room screens). Includes 4.49.2.

- **Auto start** (new room option, off by default): when the room before it is cleared, the door between opens fully and
  this room starts at once. Nobody is teleported or locked in, and its first wave comes after the usual 3 s "Get
  ready" countdown with spawn markers. Cleared rooms stay open behind the party, so it can fall back while mobs are
  alive.
  - Only when it is the cleared room's one uncleared neighbor. At a branch the doors open armed as before and the party
    picks a side. The first room starts as before (walk in through the entrance).
  - Set it on the Room Controller screen ("Auto start: On/Off" next to the entry share), in the instance overview's
    room objective row, or for many rooms at once with Bulk edit (new "Auto start" field). Copy/paste and template
    paste carry it.
- New game test `autoStart` (linear start, option off, branch).

## 4.49.2

No XP, no conversion (LeDok, 2026-12-05). **Client and server update** (one lobby text; an older client falls back to
English). Includes 4.49.1.

- A winner the XP level window gives 0 XP (by default 10+ levels above the run) no longer has loot or currency
  converted: "Items to XP", "Currency to XP" and other "to XP" picks are off for them, so they keep their loot and
  currency. Players with some XP (25% band) still convert, and the conversion XP is paid in full (4.49.1).
- The lobby's difficulty card says so: "Your level is 12 above this tier: no XP, so loot and currency are not converted".
- `/arenasld activity rewards` dry runs follow the same rule.
- LeDok's decision: the raid XP cap stays off (`raid_xp_min_wins_per_level` 0); the level window is the only XP limit.

## 4.49.1

Raid XP cap fix (LeDok, 2026-12-04, after Kohaj's report). **Server only.**

- **Conversions are never capped:** XP from conversion modifiers ("items to XP", "currency to XP", any "X to XP") is
  paid in full on top of the raid XP cap. The cap limits base XP plus the normal bonuses; the conversion XP is added
  after it. The XP level window spares conversion XP the same way: the player paid loot or currency for it.
  - Kohaj's case (class level 22, base 185, hardcore +25%, frozen ground +15%, speed run +10%, items to XP +80%,
    cap 203): before, 426 was cut to 203; now 203 + 148 = 351.
- The breakdown lists "Raid XP cap" (and the level window line) before the conversion line.
- New config `raid_xp_cap_applies_to`: `"base_and_bonuses"` (default, as before) or `"base"` (the cap limits the
  base XP only, so every bonus counts on top).
- Normal XP and conversion XP are now rounded separately, so a payout with a conversion can differ by 1 XP from before.

## 4.49.0

Progression after the season opening (LeDok, 2026-12-04). **Client and server update** (a new lobby packet).
Includes 4.48.0 and the live hotfix 4.48.0-raid-xp.1, which is now in this source tree.

- **Raid XP pacing** (ported from the live hotfix 4.48.0-raid-xp.1, unchanged): `raid_xp_min_wins_per_level` caps a raid
  win's XP so a level-matched player needs that many wins per level, from their current class level (live: 10;
  0 = off). Shown as "Raid XP cap" in the payout breakdown.
- **XP level window for raids and dungeons** (LeDok's numbers): a winner whose class level is above the tier's run level
  gets a share of the XP — 0–4 levels above 100%, 5–9 above 25%, 10+ above 0%. Loot and currency are unchanged. It
  applies after every modifier, Prime and the raid cap. Config `xp_level_window` (`enabled`, `steps` with `above` and
  `share`, `applies_to` "raid"/"dungeon"; on by default). Dungeons had no XP limit before.
  - Players see it in the payout breakdown and the run's Rewards tab ("7 levels above the run: XP ×0.25") and, before
    entering, on the lobby's difficulty card ("Your level is 7 above this tier: XP ×0.25").
  - `/arenasld activity rewards <id> <tier>` applies the cap and the window too, for the player (`as <player>`), a level
    (`level <n>`), or a level-matched winner (default), and prints the class and run levels.
- Modifier names can carry arguments (`key|arg`), used by the level window line.

## 4.48.0

Faster room setup for builders: rooms are set up from one screen, copied and pasted, and edited in bulk, without
walking back and forth to room controllers. **Client and server update:** new packets, so install matching builds
on both sides. Includes 4.47.0.

### Room screens from anywhere

- **Room screen from anywhere:** the Room Controller screen no longer closes when you walk more than 8 blocks away.
  A new ⚙ opens it remotely from the Dungeon Tool screen ("Room: <name>" row above the spawner list) and from every
  room row in the Dungeon Boss Spawner screen.
- **Editors are operator-only:** the Room Controller, Mob Spawner, Dungeon Boss Spawner and Raid Boss Spawner screens
  open only at permission level 2, the same check as their saves. Before, a creative non-op could open them, but Save
  silently did nothing. Attribute, equipment and summon-data saves now need level 2 too; before, attribute and
  equipment saves also accepted creative non-ops. The Dungeon Tool's clicks still accept creative.
- **Edits never load chunks synchronously:** a room, spawner or boss spawner edit to a block in an unloaded chunk is
  refused ("The block at … is not loaded", on the action bar) instead of loading it on the server thread, unless the
  Instance Overview holds that instance (see below). Open editors close when their block's chunk unloads. Edits work
  at any distance in your own dimension and are allowed during runs and countdowns (from the next wave).
- **Mob Spawner Apply keeps tool-placed positions:** the screen sends spawn positions only when you changed them on
  the screen, so positions placed with the Dungeon Tool while it was open are no longer overwritten. Open spawner and
  room screens update when the tool changes their positions.
- **Dungeon Tool feedback on the action bar**, ending with the room's name when the click worked on a room. The Copy
  settings paste result stays in chat.
- The server clamps spawner screen values (mob id 256 characters, count 0–64, wave 1–100). Room objective and reward
  clamps now live in `RoomObjectiveConfig.sanitized`, `RoomRewardConfig.sanitized` and `EntityDefinition.sanitized`.
- After an edit, new screen data goes only to ops who have that block's screen open, not to every op online, and the
  room's loot-table list is sent once, when the screen opens.

### Instance Overview

- New **Instance Overview** screen (ops only): every room of a dungeon instance on one screen, with status and checker
  problems, and editing from anywhere. It opens from the Dungeon Boss Spawner header ("Rooms"), the admin Instances
  rows ("Rooms"), `/arenasld instance rooms <activity> [n]`, `/arenasld instance rooms at <pos> [dim]` and
  `/arenasld room here`.
- Edit a room's name, objective (type, entry %, mob cap, survive/interval, protect mob), order and Start/Final
  markers. Per spawner: mob, count, wave and name, with buttons to the attribute, equipment and extra-data editors and
  to the full room and spawner screens; closing those screens returns to the overview.
- Room actions: **Select with tool** (the overlay draws the room and its linked spawners from any distance); **Go**
  (ops only; teleports to a respawn point; refused while you are in a run or busy, or while the instance is held),
  with a **Back** button and `/arenasld room back`; **Test** (the same as `/arenasld instance test room`); and per
  problem **Go** and **Fix** (a tool mode or an unlink).
- Live updates: any edit through the editor packets or a Dungeon Tool click is pushed to everyone viewing that
  instance (at most every 5 ticks). What you are typing is never overwritten.
- **Edit chunk tickets:** non-ticking (level 33), loaded in passes, at most 256 chunks, at most a 5 s wait. Held 2
  minutes after closing (renewed by tool clicks in the instance), 5 minutes idle cap, released at logout and server
  stop. A client-sent position is used only if a controller lists it or it is already loaded. Nothing is ever loaded
  synchronously.
- **Alt+scroll** with the Dungeon Tool cycles the selected room's acting spawner; the tool mode is kept.
- The Dungeon Tool selection sync also sends a room's linked spawners (up to 64) when they are out of view.

### Copy, paste and undo

- New **Copy** / **Paste…** buttons in the Instance Overview (on the picked room and on every spawner row), and in the
  Room Controller and Mob Spawner screen headers (**Copy mob** / **Paste mob…** there). New **Undo** button in all
  three, and the command `/arenasld room undo` (op).
- The clipboard is on the server: one room or spawner per player. It works across dungeons and dimensions, and reward
  commands never pass through the client.
- **Paste…** always opens a preview first: target, changed blocks and parts, and a switch per part (objective, room
  reward, name, mob setups, waves, mob counts, spawner names, positions). Apply sends only a token valid for 60 s. If
  the target changed after the preview, nothing is written and a new preview is shown.
- Room pastes pair spawners by the same place, then the same name, then link order (boss spawners only with boss
  spawners). Unpaired spawners are skipped and counted.
- Positions (respawn points, protect position, goal zone, spawn positions) are pasted only onto a room with the same
  layout. Counts follow positions by default. A spawner paste always keeps the target's spawn positions, and keeps
  its count when it has positions.
- Links, doors, room order, Start/Final markers and run state are never pasted. Pastes onto rooms with a run on them
  are allowed and take effect from the next wave.
- Undo keeps the last 10 pastes per player (at most 512 spawner snapshots) and writes the old setup back through the
  block setters. Clipboard, previews and undo are dropped on logout and restart.
- Only loaded blocks are read or written; nothing is chunk-loaded. Every paste and undo is in the admin change log
  (`setup_paste` / `setup_paste_undo`).

### Bulk edits across rooms

- The Instance Overview has a **Bulk edit** mode. Tick rooms in the list (shift-click for a range; All / None /
  Invert, or tick by objective type or mob id), pick one operation, preview, apply. Operations:
  - set objective values (only the ticked fields: type, survive seconds, wave interval, protect mob, entry %, mob cap);
  - replace a mob id (attributes, equipment and the rest stay);
  - scale mob counts by a percent (rounded, 1–64; counts of 0 and boss spawners stay; optional cap at the
    spawn-position count);
  - shift or set waves (clamped 1–100);
  - paste the copied spawner's mob setup onto matching spawners (counts, waves, names and positions stay);
  - set the copied room's reward.
- The spawner operations can be limited to one mob id and/or wave. The preview is a table of absolute Before → After
  values per room and block, with skipped and live rooms noted; Apply writes exactly what was previewed (a changed
  room shows a new preview instead).
- A bulk edit is one entry on the paste undo stack (Undo, [Undo], `/arenasld room undo`) and is logged in the admin
  change log (`setup_bulk` / `setup_bulk_undo`). Ops only; only loaded blocks; allowed during runs (from the next
  wave); one instance at a time (copies are re-pasted from the template).

### API and internals

- New `RoomControllerBlockEntity.setRespawnPointOffsets(List<BlockPos>)`. The builder overview, copy/paste and bulk
  packets and classes are not API.
- `InstanceCheck.Problem` carries room, target and `Kind` (chat check output unchanged); new
  `InstanceCheck.checkRoom` / `roomLabel`.
- New packet `arenas_ld:spawner_set_basics`, plus the overview, copy/paste and bulk packets.
- Tests: unit tests `SetupPasteTest` and `BulkOpTest`; game test `roomSetupCopyPasteUndo` (Fabric and NeoForge).

### Known limits

- Not tried in a real client yet: overview layout at different GUI scales and narrow windows, the paste dialog, and
  the spawner rows' extra Copy / Paste… buttons.
- Rooms are reordered with ▲▼ buttons, not drag and drop. Rewards are edited through "Full editor".
- Overview edits work only in the instance's own dimension; elsewhere the screen is read-only.
- The Dungeon Boss Spawner screen has no Copy / Paste buttons; a boss linked as a room spawner is copied from the
  overview's spawner rows.
- The Undo tooltips ("Undo the paste onto …") also show for bulk edits.
- Not built (later or dropped): apply to copies, Dungeon Tool stamp mode, named templates, in-world HUD /
  auto-focus / keybinds, HP/damage multiplier ops.

## 4.47.0

Improvements from the 2026-11-28 review. **Client and server update:** the lobby, HUD and run details packets
changed, so install matching builds on both sides. Includes 4.46.0.

### Players

- **Downed recap:** when you go down in a dungeon or raid, chat tells you what took you down, how many seconds the
  run timer lost, and when you are back, with a [Timeline] link to the run details. Fixed: the Timeline's "downed"
  entry named the hit before the lethal one.
- **Your own runs:** `/arenasld run mine` lists your last 10 finished dungeon and raid runs, each with an [Open]
  button. `/arenasld run open-own <runId>` opens a finished run you were in (player view, no staff numbers).
- **Difficulty card:** dungeon and raid lobbies show what the picked tier means under the difficulty picker: mob
  health (and extra HP per player, if on), damage taken, time limit and run level.
- **Lobby footer notices:** when Start or Ready is refused, the open lobby screen (Arenas' own and the hub's lobby
  view) says why in its footer: level or entry gates, a missing rental pick, a disabled difficulty, a busy party
  member, no free instance. It also shows your queue place, when an instance frees up for you, and when your lobby
  lost its turn. Chat messages are unchanged.
- **Queue turn alert:** the HUD lobby badge shows your place in the instance queue ("#2 in queue"). When it is your
  turn, it shows a green "Your turn: Start (0:17)" countdown (no timer when no other lobby waits) and plays one ping.
- **Low-time warning:** the run timer turns amber in the last minute and pulses red in the last 15 seconds (on
  clocks of a minute or longer), in both the wide and the classic look. A jump of more than 2 seconds (a death
  penalty, or added time) flashes "−0:30" in red or "+" in green by the timer. New client setting "Low-time tick"
  (`run_timer_tick`, off by default) ticks softly each second in the red zone.
- **Onboarding:** your first 3 dungeon, raid and arena runs (each type counted on its own) start with a gray chat
  line on how runs work: the run details key, /exit forfeits, the timer cost of a death, hardcore deaths. The empty
  "My lobby" tab shows a "How this run works" card, and a new "?" tab shows it at any time.
- **Personal best on a win:** a dungeon win says where you placed on that difficulty's leaderboard ("New best! #2 on
  Hard", "#2 on Hard", or "Your best: #2 on Hard"); a raid win in the top 10 gets the same gold line. The Leaderboard
  tab shows "Your best: #N · time" and highlights your name. Fixed: its difficulty description was always English.
- **Rewards tab items:** the run details Rewards tab shows the items the run gave you as icons with counts and
  tooltips (your own; staff see everyone's). Gear shows as its base item, without affixes or names.
- Leaving an arena with /exit before the run ends now counts as a forfeit, as in dungeons and raids. An arena
  hardcore death out removes your run timer, and a player offline past the arena's disconnect grace is removed like
  in dungeons and raids (the party is told, and the player is sent home on next login).
- Lobbies follow the same rules in dungeons, raids and arenas: joining a party clears your other invites and join
  requests at that activity; leaving or being kicked clears only that party's. A kicked player can no longer rejoin
  a raid or arena lobby with an old invite, and leaving a dungeon lobby keeps the invites other parties sent you.
  Raid and arena lobbies show the right Ready/Forming state after joins, leaves and kicks. Players busy elsewhere (a
  duel, the tutorial) can no longer be invited to, join or be accepted into arena lobbies, or join raid lobbies.
- Raid players are recognized as being in their raid right after a restart, before the raid's first tick (before,
  they could briefly die for real, take unscaled damage, or not be sent back in on login). A raid still counts its
  players while the boss spawner's chunk is unloaded.

### Admin and builders

- **Console settings:** `/arenasld activity show <id> [tier]`, `activity set <id> <field> <value>` and
  `activity tier <id> <tier> <field> <value>` read and change a controller's settings and tiers with checked values,
  read-back, an ops broadcast and an old → new log line, instead of `data modify block`.
  `activity settings <id> keys | get <key> | set <key> <value>` puts every setting under one key, including the run
  settings and `<tier>.reward_commands` as a JSON list, so reward commands can be set from the console.
- **Instances:** `/arenasld instance list <activity>` shows each instance's state; `instance remove <activity> <pos>
  [dim]` unlinks one (a busy one leaves when its run ends); `instance keep` cancels a pending removal.
- **Instance sync:** `/arenasld instance diff <activity> [from]` shows which blocks of each pasted copy differ from
  instance `from`. `instance sync <activity> <from>` previews, then (after [Confirm sync] within 120 seconds) copies
  that setup into every matching copy, skipping copies with a different structure, a run, a pending removal or a
  failed save, each with its reason. `instance sync undo` puts back what your last sync replaced.
- **Dungeon Tool "Copy settings" mode** (under "Copying"): click a mob spawner, room controller, dungeon or raid boss
  spawner or arena spawner to copy from it, then click blocks of the same type to paste its setup (sneak-click also
  copies the name). Positions, links and run state are never copied; busy instances and mid-fight rooms are refused.
- **Presets:** `/arenasld activity preset export|import|copy` saves a controller's settings (with tiers and reward
  commands) to `config/arenas_ld/presets/`, loads them back after an old → new preview and `confirm`, and copies one
  tier onto another. Bad values, unknown keys or a different controller type apply nothing.
- **Automatic snapshots:** every dungeon, raid and arena keeps a settings snapshot in `<world>/arenas_ld/snapshots/`
  (written after admin changes and once per session, previous version kept). `/arenasld activity restore <id>
  [backup] [at <pos>] [confirm]` puts it back onto a lost or broken controller after a preview.
- **Change log:** every staff change to a controller, room or spawner (screens, editors, commands, presets, syncs)
  plus run ends, cooldown resets and season resets goes to `<world>/arenas_ld/admin_log.jsonl` with who, when and
  old → new values (rotates at 1 MB, keeps 3 files). `/arenasld activity log [all <count> | <id> [count] | near
  [radius]]` shows it. Rapid edits by one op on one block are merged. Dungeon Tool clicks and vanilla `/data` edits
  are not logged yet.
- **Content check:** `/arenasld activity check <id> [full]` reports missing loot tables, tiers without a run level or
  without pay, reward commands that don't parse, unknown mob, attribute and effect ids, bad summon SNBT, and blocks
  still on their default setup, grouped across instance copies. `full` prints an outline of tiers and the first
  instance.
- **Status and start reasons:** `/arenasld activity status <id>` shows live instances, runs, lobbies, the queue's
  wait reason and the last refused start, without loading chunks. Start now always says why a run did not begin
  (member not ready or offline, party too large, instance taken, on cooldown or used by another activity, missing
  spawner), and queued lobbies are told when their wait reason changes (at most every 30 seconds).
- **Config check:** unknown keys in `config/arenas_ld.json` are logged with their path, and the file as written is
  saved to `config/arenas_ld.json.unknown` before the rewrite drops them. `/arenasld reload`, server start and the
  new `/arenasld config check` list unknown item, block, effect and tag ids, broken run modifier settings, and
  `activity_modifiers` or reward event entries that point at missing things.
- **Reward dry run:** `/arenasld activity rewards <id> <tier> [hardcore] [as <player>] [simulate <n>]` shows what one
  completion pays now (loot table, rolls, loot/currency/XP breakdown with every modifier, the activity's reward table
  and gated pools); `simulate` rolls the table n times and counts the items. Nothing is given and no commands run.
- **Run level per tier:** set a dungeon or raid tier's run level on the Tiers tab, with `activity settings <id> level
  <tier> <n>|default` or `activity tier <id> <tier> run_level <n>`. The default (-1) still reads `level_N` from the
  loot table id. The rental level cap, run records, difficulty card and content check use it. Saving a tier from an
  older client resets it to "from the loot table".
- **Difficulty card switch:** hide its mob-health part on controllers whose spawners have no max_health row (General
  → Run settings → Difficulty card, or `activity settings <id> tier_health show|hide`; shown by default).
- **Season reset:** `/arenasld activity season reset leaderboards|stats [preview|confirm]` empties every leaderboard
  (unloaded controllers included) or every player's lifetime runs, wins and best wave. Both refuse while any run is
  going on and are logged.
- **Failed saves are kept:** a controller, room or spawner whose save fails to load keeps the original save and
  writes it back unchanged, with an ERROR in the log, so the restart after a fix loads everything again.
  `instance check` and `activity check` report such blocks; `/arenasld instance accept_loaded <pos> [dim]` (or
  `activity restore` for a controller) keeps what the block holds now. A bad number in a save falls back to its
  default instead of failing the whole save.
- The raid and arena admin screens now say "Invalid value — change not applied." when a value is refused or
  clamped, like the dungeon screen.
- New config key `run_briefing_runs` (default 3; 0 turns the run-start line off).
- A "Run index: ... repaired" warning in the server log means a player was missing from the new run index and was
  put back; please report it.

### Rewards (hooks, mostly off by default)

- **Reward tables:** data-pack files in `data/<namespace>/arenas_ld/reward_tables/` give a dungeon or raid its own
  completion items per tier: guaranteed items, extra loot-table pools, a chance to pay, fractional draws. Pools are
  not multiplied unless marked `scaled`; `replace_tier_loot` takes over the tier's own loot table (by default a
  table adds to it). Items are delivered like normal loot and show in the Rewards tab and the hub's possible drops.
  A run keeps the table it started with; a broken file is skipped with a log error. `/arenasld activity rewards
  tables` lists the loaded tables. Arenas (wave runs) don't use them.
- **Gated pools:** `first_clear` (once per player and difficulty), `weekly_limit` (N per week, reset Monday 00:00
  server time) and `pity` (guaranteed after N empty completions); they need an `id`. The Rewards tab says when a
  pool was skipped or guaranteed. `/arenasld activity rewards claims <player>` and `rewards reset <player>
  [<activity> [<pool>]] | everyone [confirm]` show and remove claims (logged).
- **Contribution floor and top damage:** `requires_contribution` gives players who did too little (damage, healing,
  tanked, alive time, boss time; any one minimum is enough) half a pool's share by default, or none with a hard gate.
  `"distribution": "top_damage"` pays a pool only to the top damage dealer. Nobody loses loot when run stats are off.
- **Party size:** config `party_size_rewards` (off by default) raises or lowers loot, XP and currency by the number of
  players who started a run (keys like "1", "2", "4+"). It shows as "Party size" in the reward breakdown.
- **Loot condition `arenas_ld:run`:** entries in any loot table Arenas rolls as a reward can depend on hardcore, mode,
  activity, difficulty, run modifiers (required or excluded) and party size. Outside an Arenas reward roll it is
  false.
- Dungeon and raid wins pay out through one shared step (`CompletionPayout`), so the two can no longer pay
  differently by accident; rewards, inbox reasons, popups and the Rewards tab are unchanged. The dry run reads tier
  rewards the same way.
- **API:** `ArenasApi.registerCompletionRewardSource(name, source)` gives each dungeon or raid winner extra items,
  delivered like Arenas loot and not scaled by bonuses. `ArenasApi.registerRewardModifierContextSource` adds
  run-aware reward modifiers (party size at start, run modifiers, hardcore). `ArenasApi.settingKeys`, `setting` and
  `setSetting` read and write the keyed settings table. `RewardDelivery.rollLoot` and `CompletionPayout.payPools`
  take the run, and `RunLootCondition.with(run, ...)` sets it for your own rolls.

### Performance

- The server builds the run timer HUD only once a second, when it is sent, instead of every tick.
- Ending a run writes the full run record in the background, and autosaves of long runs only extend the saved event
  log instead of rebuilding it. Saves stay compatible.
- Finding a player's raid (on every hit, lethal-damage and block-break check) is faster, and arena lethal hits no
  longer check every arena controller.
- Dungeon and arena runs check held chunks only when a run mob can't be found. Instance cooldowns count down once a
  second and save only when an instance frees up; staff resets still free it at once.
- The run-minion tick check skips players, dropped items and experience orbs straight away.
- The live Run Details screen no longer copies every event log once a second or re-reads class book icons, and no
  longer re-sends unchanged rows.
- The client run timer bar and ally health sidebar do less work each frame.
- Controllers send clients only their instance list, name and activity id (run data, lobbies, tier configs with
  reward commands and leaderboards stay on the server), and block updates no longer build a full save.

### Code health

- Dungeons, raids and arenas share one "player leaves the run" routine (`RunExit`) for /exit, disconnect grace and
  the arena hardcore death, and one core for run player state (`RunCore`). Saved runs load unchanged.
- One run index (`RunIndex`) answers who is in which run, checked against the controllers every 10 seconds.
- Removed the one-time cleanup for runs started before 4.7.0 (force-loaded chunks); such a leftover run is ignored.
- New game tests: dungeon and raid wins end to end (paid once, only eligible players, practice pays nothing),
  controller save and reload, disconnect grace, runs ending while a player is offline, lobby cleanup and start
  diagnostics. CI runs the Fabric game tests as a non-blocking step and uploads `gametest-report.xml`;
  `-PgametestSkipSlow=true` skips the long minion tests.

## 4.46.0

Review fixes for the season. **Client and server update:** the spawner editor menus carry more data, so install
matching builds on both sides. Includes 4.45.2.

### API

- **`ArenasApi.RunResult.finishers()`:** the players still in the run at its end, the ones a win belongs to.
  Players who left, forfeited or ran out of disconnect grace are not in it; a player who died out on a hardcore
  dungeon or raid is (they watch and are revived at a win). An arena hardcore death leaves the run, so that player
  is not. The old seven-argument constructor stays and sets `finishers` to `players`.
- **Friends-only lobbies are enforced on the server.** A FRIENDS lobby shows on the controller screens and takes
  join requests (screen, packet or `joinOpenLobby`) only from its members, invited players and players the
  `setPlayerRelations` provider reports as `FRIEND` of the owner. With no provider, it works like a private lobby
  (members and invites only). Invites work as before. `joinOpenLobby` refuses others with "Only the lobby owner's
  friends can ask to join."

### Fixes from the 2026-11-28 review

- Fixed: using /kill (or any instant kill) on run mobs or players could stop the dungeon/raid controller from
  saving and crash the server when the run ended.
- Fixed: a modified client could flood the server with run Timeline requests. Timeline pages now load on a per-
  player budget. Normal use is unchanged, though very large party logs may take a few seconds to fill in.
- Dungeons: copying a dungeon instance with WorldEdit or Axiom while a run is live no longer despawns the original
  run's mobs or protect target, and no longer clears or fails its rooms.
- Dungeons: hardcore can no longer be switched on in a dungeon lobby when the server config makes it unavailable
  for dungeons.
- Dungeons, raids and arenas: a start, or a start countdown, is now refused or cancelled when a party member is
  busy elsewhere (for example in a duel), and the busy member is named. Before, that member was pulled out of the
  duel.
- Dungeons: in linear dungeons, a room that can't spawn any mobs (no spawners, or a mob id that no longer exists)
  now clears and opens its door instead of blocking the run until time runs out. Its log warning is printed once
  instead of every tick.
- Dungeons: logging out and back in during a run no longer heals you to full health.
- Raids: a split (slime) raid boss no longer loses track of its parts after a server restart or a chunk unload.
  Before, a party could win by killing just one part. Parts that are not loaded are now waited for and are never
  dropped.
- Raids: a raid starts only when every member is ready, online and not busy in another activity (a duel, the
  tutorial). This applies to the chat [Start] button as well. Players busy elsewhere can no longer be invited,
  accept an invite, or be accepted from a join request.
- Raids: a player who leaves a running raid (with /exit or by staying offline past the grace time), or who was
  offline when it started, is taken out of its lobby and can join or create other lobbies right away.
- Raids: ordinary losses (time out, wipe, boss gone) now show as a fail in run details and history. Only a staff
  end shows as "forced".
- Fixed: players could lag the server by sending lobby button commands that point at far-away, unloaded locations.
  Those commands now fail without loading the area.
- Fixed: opening a far spawner's Attributes editor from the Dungeon Tool crashed the builder's game. The editor
  now takes the attributes from the server and works from any distance.
- Fixed: opening a far spawner's Equipment editor from the Dungeon Tool disconnected the builder. The editor now
  uses the server's current equipment, so it also never shows outdated items.
- Fixed: if a rental kit could not be restored after a server restart in a run where rentals are optional, the
  player finished in their own gear and still got the rental reward cut. They now get full rewards.
- Fixed: the "no reward loot table" log message for possible drops could be spammed with made-up difficulty names.
  It now logs once per real difficulty tier.

### Lobbies and runs

- Raid and arena **hardcore** switches go through the run modifier checks (the config's selectable list and the
  pick refusal), as the dungeon one already does.
- Arena start refuses at once when a party member is busy in another activity (a duel, the tutorial), instead of
  holding an instance first.
- An optional rental that couldn't be restored after a restart is saved as abandoned, so the player keeps full
  rewards even if the server restarts again before the payout.
- The raid run save gets a new optional `bossSplit` field (older saves load as before).

### Builder tools

- The mob spawner, dungeon boss spawner and raid boss spawner editors take the attribute list from the server, so
  the attribute editor no longer shows stale values and works for a spawner whose chunk the client hasn't loaded.
  The raid boss spawner screen no longer crashes in that case.
- Opening a spawner menu by packet no longer loads the chunk at that position on the server.

## 4.45.2

For Eden_LD 1.3.140 staff `/vanish`. **Server only.**
- **`ArenasApi.setPlayerVisibility(BiPredicate<ServerPlayer viewer, ServerPlayer candidate>)`:** false hides the
  candidate from that viewer in the online-player lists Arenas sends: the lobby invite picker and the dungeon and raid
  controllers' busy-player marks. A party member always shows in their own lobby's picker. A throwing filter is
  dropped (everyone visible).
- Inviting by typed name is not covered: use `ArenasApi.setInviteFilter` to refuse invites to a hidden player.

## 4.45.1

**Server only.** Rental restoration after a restart counts an unavailable rental provider, or a failed
rental status check, as one of its three attempts, so a "Rental kits only" player is returned from the run
only after three real failures, never on a single missed check. Regression tests cover the rental retries
and the cleanup of raid bosses from before the ownership tag.

## 4.45.0

**Client and server update.** Install matching builds on both sides because the run HUD, arena
settings, and lobby kick packets changed.

### Arenas

- Players enter and revive in **Adventure** by default. Enable **Survival mode** on the Arena
  Spawner for builds that need vanilla placing and breaking. Enable **Allow configured block
  breaking** to use the same global and controller block lists as dungeons and raids.
- The lobby's chunk-loading countdown is followed by **Arrival grace**, which defaults to three
  seconds and accepts zero. During intermission, every standing player can click **Ready for next
  wave** in chat or use `/arenasld nextwave` to continue early.
- Zero arrival grace starts wave one, and zero intermission advances immediately. A cleared wave
  pays loot and applies its heal and repair bonus once. A mob falls back to the arena center when
  no clear spawn spot is found. A wave that still fails to spawn any enemies awards no progress or
  loot for that wave.
- New arena reward rows default to **Each**. Select **Shared** for loot scattered on the arena
  floor. Loose items now follow normal despawn rules between waves.
- New mob rows cover all later waves by default. Arena waves cap their mob count at 64 and build
  the weighted selection once per wave.

### Dungeons, raids, and rentals

- Controllers respect each other's instance reservations. Preparations and runs track the
  spawner's dimension and position, so copies at identical coordinates in different dimensions
  no longer interfere with each other.
- Raid cleanup discards stray bosses from the same instance, including legacy bosses saved
  before raid ownership tags. Active raid and tracked dungeon bosses stay in play.
- **Rental kits only** waits for every rental to equip before launch. If a handoff fails, the
  lobby can retry and any kits already handed out are returned. After a restart, rental restoration
  gets three attempts before a "Rental kits only" player is returned from the run. Rentals work with
  combat stats disabled. Payout modifiers and loot statistics use the run that awarded the loot.
- **Reach the zone** rooms can activate without linked mobs. The client draws the goal outline,
  replacing the server's per-particle updates. Restored dungeons register their mobs once.

- **Healing and buff projectile spells reach teammates in runs again** (Waterballs, Magical Ballad with
  Soothing Verse, Penance with Hysteria; Duels 2v2 partners too). Arenas no longer stops Spell Engine
  projectiles at allies with friendly fire off and leaves the target check to Spell Engine. Arrows,
  tridents and other projectiles still pass through teammates.

### Builder tools and records

- The instance checker reports shared links, invalid arena waves, missing room respawn points
  or goal-zone corners, and unreachable Final rooms.
- Operators can open **Test Run** from the checker and choose a room or wave to play solo.
  Test runs skip Arenas_LD rewards, lifetime stats, and rankings.
- `/arenasld run last` continues to return the last PvE run after a server restart. New run
  records use unique IDs to prevent filename collisions.
- Lobby kick notices match the activity and lobby, so a controller at the same coordinates in
  another dimension keeps its hub view open. A controller without an activity ID shows the notice in
  the action bar.

## 4.44.0

LeDok's room-building requests (2026-11-20). **Client and server** (new packets, screen and overlay changes).
- **New room objective: Reach the zone.** Waves spawn every *Wave every (s)* seconds, looping, with no time
  limit, until *Required players %* of the active party (online, not downed) stand in the goal zone at once.
  The room then clears and its remaining mobs are discarded. The zone is a box set with the Dungeon Tool's
  new **Goal zone** mode (first click one corner, then the opposite one) and cleared from the Room
  Controller screen. Players see its edges as green particles; the HUD shows *Reach the zone: x/y ·
  enemies n*. Without a full zone the room plays as Kill everything (with a warning in the log).
- **Mob cap** for Survive and Reach the zone rooms (a field shown only for those two; 0 = none, at most 500):
  a wave spawns only as many mobs as fit under it. Boss spawners always spawn.
- **Outlines stay when you walk away from the selected block.** The Dungeon Tool overlay keeps the last data
  it saw for the selection, its spawners and its doors after their chunks leave your view distance, and a
  tool click on an out-of-range block sends you its new data (`ToolSourceSyncPayload`), so doors, spawn and
  respawn positions placed far from the room controller still show and update.
- The Room Controller's objective buttons wrap onto a second row when they don't fit.
- **Run stats: FloraFare's natural regen no longer counts as healing.** With FloraFare's `regenMode "curve"`
  (the live server's) the hunger heal runs in `NaturalRegeneration#curveHeal` instead of `FoodData#tick`, so it
  slipped past the natural-regen exclusion. A Fabric compat mixin marks it too (found by Eden_LD).

## 4.43.2

For Eden_LD 1.3.126 (LeDok on TEST, 2026-11-19: the create panel's «Таблиця лідерів» opened what looked like the
controller screen). **Client and server.**
- **`ArenasApi.openLeaderboard(player, activity)`:** as `openLobbies`, but it opens on the Leaderboard tab (hosted in
  the hub or on Arenas' own screen). The tab stays until the player picks another, even when they are in a lobby.
- **A hub-hosted lobby view is titled with the activity's name** («Забуті печери»), not the controller block's name;
  an activity without a name keeps the block's name. The opening packet carries the name and the tab.

## 4.43.1

LeDok's follow-up on the hub pass (2026-11-19). **Client and server** (a new packet).
- **Kicked from a lobby: back to the hub's lobby list with a notice.** The server tells the kicked player
  (`LobbyRemovedPayload`). A hub-hosted view on that controller closes as after «Leave», and a toast says
  "You were removed from the lobby." On Arenas' own lobby screen it's the toast only; elsewhere, the action bar.
  This replaces the raid and arena kick chat line, whose key was missing (it showed the raw key).
- There is no "owner disbands" case to cover: in dungeons, raids and arenas an owner who leaves hands ownership to
  another member, and a lobby only dissolves when nobody else is in it (or everyone has been offline past the
  timeout). The packet still carries a "disbanded" reason, with its text, should one be added.
- A run start never sends the notice: the hub closes as before.

## 4.43.0

Hub layout pass with Eden_LD (LeDok 2026-11-19, Issues/2026-11-19-hub-ui). **Client** (and server: same jar).
- **Leaving a lobby in the hub goes back to the hub's lobby list** («Покинути», and a raid's «leave queue»): the
  hosted view closes itself from the client and reports `closed()`. It no longer stays on "You're not in a lobby".
  Arenas' own lobby screen (no hub) is unchanged.
- **The rental build box never draws buttons over text.** «Change» and «Use my own gear» sit beside the title only
  when everything fits; otherwise they go under it, one row each if needed (GUI scale 3, narrow window).
- **The rental box's text wraps** instead of being cut with "…" (the hint, the reward cut line, your rental).

## 4.42.2

TEST duels (2026-11-19). **Server only.**
- **Every duel fighter's stats are taken at the start** (max health, damage reduction and the rest), also for a
  fighter who never lands a hit. Runs take them at the first hit, so a 3 s duel had none for the side that dealt 0.
  The gear and skills snapshot is also taken at once instead of at the next full second.

## 4.42.1

Duels_LD's dev test of 4.42.0 (2026-11-18). **Server and client** (the Rewards tab); duels only otherwise.
- **A duel credits only real attackers.** Damage with no attacker or effect applier (falls, lava, an effect given
  from the console) used to go to the last fighter who hit; it is now nobody's dealt damage. Kills still go to that
  fighter (knocked into lava).
- **A duel's top hits are the HP they took off,** not the raw amount (a 1000 hit on 70 HP counts 70).
- **The Rewards tab is hidden when there are no rewards** (duels).
- **Duel staff line** without the boss and loot parts.

## 4.42.0

LeDok, 2026-11-18 (option D, via the Duels_LD session): the duel combat log. **Server and client:** the pack needs it
for the details screen title fix; the API is server side.
- **New `ArenasCombatLog` API** (API.md, "Combat log sessions"): Duels records a match with the run recorder and opens
  the result in the run details screen (Party, Damage, Healing, Timeline with the 4.41.0 toggles). Duels uses it only
  when Arenas is installed, and Arenas doesn't depend on Duels.
- **Duel hits count:** a fighter's hit on another fighter (pets and summons, and damage over time from their harmful
  effects, included) is dealt damage, with top hits and the best minute. A hit to 0 HP is a kill and a death, with
  assists at 10%+ of max HP.
- **Stored like a run**, as type "duel": kept 30 days; left out of the run history, `/arenasld run last` and the
  run-end chat line. Arenas' own run lookups (rentals, `/exit`, live details) skip duel sessions.
- **The event log names player attackers** as `player:<name>`, in runs too; it used to say `minecraft:player`. Top
  hits on players name the player as well.
- **Details screen:** no " — " after the title when there is no difficulty. A duel's result is "<names> won" or
  "Draw".
- Staff line: a rental kit without a class shows its kit id.
- New game test: a duel session's hits, kill, record and cancel (52 tests); 4.42.1 adds environment damage.

## 4.41.1

LeDok's TEST run, 2026-11-18, via MCP eden. **Server fix;** the jar also carries the 4.41.0 client changes.
- **Fix: a picked rental could be dropped at a dungeon run's start, so the player ran with their own gear.** Starting a
  dungeon run removes its lobby at once, but the run's stats only appear at the controller's next tick. A once-a-second
  check that landed in between saw the player in neither a lobby nor a run and dropped the pick. A pick now survives 5
  seconds without its lobby before it goes.
- **Logs:** a WARN when a pick can't be lent at the start (the kit isn't offered at the run's level, or the rental
  couldn't begin), and an INFO when a pick is dropped because its player left the lobby.

## 4.41.0

LeDok, 2026-11-18, via MCP eden: run details «Timeline». **Client only:** the pack and Client TEST need it. The packets
are unchanged, so old clients and old servers keep working with it.
- **One timeline for the whole party.** The tab loads every player's log and merges them in time order. In a party run
  each line names its player.
- **Toggles instead of tabs.** The event kinds (Hits, Casts, Procs, Effects, Swaps, Downs) are on/off toggles, several at
  once. With all on, a click shows that kind alone; after that each click adds or removes one. "All" turns them all back
  on, and so does switching the last one off.
- **Player toggles** in a second row, the same way, with "Everyone" first (party runs only).
- The counter says "N of M events" while a kind is off.
- Layout: each toggle row has a fixed height and the counter sits below them with its own space, so the rows, the counter
  and "Show earlier (N)" can't overlap.

## 4.40.8

Live bug (LeDok, 2026-11-18, via MCP eden). **Server only.**
- **Fix: the invite picker stayed on "Loading…" in a lobby opened from the Eden hub.** The server looked for the
  controller in the player's own dimension. It now uses the lobby screen's bound controller, as every other lobby
  packet does.
- The server now always answers. If there's no lobby to invite to, the picker gets an empty list instead of an endless
  "Loading…".

## 4.40.7

LeDok, 2026-11-18, via MCP eden. **Client change:** the pack and Client TEST need it; the server takes it too.
- **The kit's spell book in the preview's item row now holds the current pick.** Its tooltip lists exactly the picked
  spells and follows every tier click.
  - When the preview opens again after Pick/Save, it starts from the stored pick.
  - The kit files are unchanged: their own spell_ids stay as the fallback book.

## 4.40.6

TEST fix (LeDok, 2026-11-18, via MCP eden). Server only; the client can stay on 4.40.5.
- **Fix: the picked spells weren't in the lent book.** Spell Engine caches each player's spell sources. In the tick
  the kit was handed out, the cache still held the player's previous book. When that book had the same pool (their own
  book, just put aside), the pick went into it and counted as done.
  - The spells now go in a second later.
  - Spell Engine's sources are rebuilt before the book is looked up and after it's changed, and the result is read
    back. A failed read-back retries.
- **Logs:** INFO `[Arenas] Rental: <player>'s <pool> book [old] -> [new]`, or "already holds", or "has no spell pick".

## 4.40.5

The GUI/UX overhaul (`docs/ui-rework/gui-ux-overhaul.md`). **Needs the client update** (screens only; the packets
are the same as 4.40.4).
- **Lobbies (standalone and hub-hosted):** tabs wrap; titles and status stay in their rows; instance states are
  translated.
- **Rental dialog:** sizes to the screen, wraps kit items, has an empty state and keyboard focus. The one-spell-per-tier
  rows stay.
- **Run Details / Timeline:** title and stats in separate rows; controls wrap; focus survives refresh; a missed
  Timeline reply offers a retry.
- **HUDs:** respond to GUI size.
- **Admin and configuration editors:** keep their width in a scrollable body with Tab navigation; ID suggestions open
  and close by keyboard.
- **Run settings:** Enter applies the rolls, and invalid values are explained.

## 4.40.4

Spell picker round 3 (LeDok, 2026-11-18, via MCP eden). **Needs the client update:** the preview packet changed.
- **One spell per tier ("3 pairs"):**
  - The picker shows only the tiers in the new config `rental_spell_tiers` (default `[2, 3, 4]`), one row each («Тир 1/2/3»), picked like radio buttons.
  - Other tiers are hidden and refused, which removes the lne_* tier-5 spells.
  - The server keeps exactly one spell per tier, at the pick and again at the run start. An empty tier gets the kit's own spell of that tier, else the row's first.
  - `rental_spell_max_tier` still drops rows above its cap. An empty `rental_spell_tiers` brings back the free choice.
- **Performance:** spell slots no longer poll anything per frame; they rebuild only on a click. Icon textures are checked once. A new preview closes the old one instead of stacking modals.
- **API:** `ArenasApi.completionLootRolls(server)` and `effectiveLootRolls(server, id)` (for Eden's hub).

## 4.40.3

Lobby UI (LeDok, 2026-11-18, via MCP eden). **Needs the client update:** new packets and the lobby screen.
- **No "Lobbies" tab:** the tabs are My lobby / Leaderboard / Invites. Without a lobby, the screen opens on My lobby
  with "Create lobby" in the footer. The Eden hub lists the open lobbies.
- **The invite picker:**
  - "+ Invite a player" opens a picker with a search and the online players: heads, names, state, and an Invite
    button each.
  - Groups: friends, then party & guild, then everyone else.
  - In your lobby, invited, busy, in a run, or not accepting your invites: the row is disabled and says why.
  - The name field, its dropdown and the INVITE button are gone.
- **API:** `ArenasApi.setPlayerRelations` (friend / party / guild, for sorting the picker), `PlayerRelation`, and
  `ActivityHost.pendingInvites()`.

## 4.40.2

TEST feedback on 4.40.1 (LeDok, 2026-11-18, via MCP eden). **Needs the client update** (the preview screen only; the
packets are unchanged).
- **The spell picker looks like the spell binding table:**
  - Each pool spell is an icon slot, the same size as the kit's item slots.
  - A spell in the book has an accent frame; the others are dimmed.
  - Hovering shows Spell Engine's own spell tooltip (name, description with values, cast, range, cooldown). Without it,
    the name and description.
  - The counter reads "Spells in the book: 2 / 3". When the book is full, a click on another spell does nothing and the
    tooltip says to take one out first.
- **Preview header:** it shows the kits' level ("level 5"). Before, it showed the cap itself, the lower of the player
  and run level (e.g. 6).

## 4.40.1

TEST feedback on 4.40.0 (LeDok, 2026-11-18, via MCP eden). **Needs the client update** (lobby + end screen).
- **Fix: the spell picker never showed.** Fallen Eden's kit books have no `max_spell_count` (Spell Engine reads it as
  0). Such a book now holds as many spells as its `spell_ids`. The book itself isn't changed. A game test covers it.
- **Base loot rolls and "Rental kits only" are shown in the own lobby**, above Run modifiers. The hub-hosted lobby has
  no title bar, so it didn't show them before.
- **End screen:** the Rewards tab starts with "Base loot rolls: 9". The per-player breakdown already had
  "Loot: base 9 · Rental kit ×0.5 → 4.5 (rolled 4)". The rental source is now translated («Орендований набір»).
- **Unit tests:** updated to the current code (they had stopped compiling).

## 4.40.0

**Needs the client update.** Rental round 2 (LeDok, 2026-11-17, via MCP eden), plus a 4.39.0 fix:
- **Fix: `/arenasld activity settings` was nested under `breakable`.** It's its own branch now; a game test parses it.
- **Kit level cap:**
  - **The rule:** the kit's level folder ≤ min(player level, run level of the lobby's difficulty). The run start
    checks the same cap.
  - **Difficulty change:** a pick that's no longer allowed is dropped («… оберіть орендований набір знову») and the
    preview opens again.
- **Recommended presets:** presets of the player's skill-tree class come first, marked «★ Рекомендовано».
  - **Config:** `rental_class_presets` maps a skill class to a preset class where the names differ.
- **Spell choice for the rental spell book:**
  - **In the preview:** spell toggles from the book's pool, up to its size.
  - **Prefilled from:** the last pick for that preset, else the player's own book (same pool), else the kit's.
  - **In the run:** the lent book gets the pick at the run start, after each respawn and after a rejoin. If the book
    isn't equipped yet, it's retried every second.
  - **Config:** `rental_spell_max_tier` limits spells by kit level (empty = the whole pool).
  - **Saved:** picks are kept per player and preset; run records have `rentalSpells` / `rentalPool`.
  - **Spell Engine:** read by reflection (no new dependency); no Eden_LD change.

## 4.39.0

**Needs the client update** (lobby, admin screen and network changes). Two per-controller run settings for dungeons
and raids (LeDok, 2026-11-17, via MCP eden). Both live in admin screen → General → Run settings, in
`/arenasld activity settings <id> …` and in `ArenasApi`, and are saved with the controller.
- **Rental kits only** (`rental optional|required`):
  - **Required:** every member must pick a rental kit. The lobby's rental row has no On/Off and opens the preview by
    itself. Own gear is refused, and getting ready and the start are refused until everyone has picked.
  - **Label:** the lobby header says «Лише орендовані набори».
  - **Rewards:** full (no ×0.5 rental cut; the cut stays for optional rental).
  - **Run:** keeps the mode it started with; the run record has `rentalMode`.
- **Base loot rolls** (`loot_rolls <n>|default`):
  - **Default:** empty = the global `completion_loot_rolls`.
  - **Where it's used:** the completion payout, the lobby header ("Base loot rolls: 9", only when set), the run
    details and the run record (`baseLootRolls`).
  - **Modifiers:** multiply on top as before.

## 4.38.0

**Server only** (the lobby texts are in the jar's lang, so clients see the new wording after their update; the
numbers come from the server either way). LeDok's decision via MCP eden, 2026-11-17:
- **Run modifiers add their bonuses instead of multiplying:** factor = `1 + Σ (value − 1)`, never below 0. The
  difficulty tier still multiplies once on top. Glass cannon (`4`) + Bloody mobs (`2`) now take ×5 (×7.5 on a ×1.5
  tier) instead of ×8 (×12). The same rule applies to `damage_dealt`, `mob_health`, `mob_speed` and `player_speed`.
  Config values are unchanged (`4` still means +300%).
- **Descriptions** say percentages: "+300% damage", "+100% health", "50% faster" (en_us and uk_ua).

## 4.37.1

**Needs the client update.** Includes 4.37.0. From the first TEST runs (MCP eden):
- **`hit_taken` gets two columns at the end** (older positions unchanged):
  - **What they are:** `applied` is what really came off health (read where `Player.actuallyHurt` sets it, so other
    mods' reductions such as Eden's damage reduction are in it). `other` = after Resistance/enchantments − absorbed −
    applied.
  - **Example:** the Wither row "raw 77, after magic 77, HP 46.8 → 23.7" now says applied 23.1 and other 53.9.
- **`saved` fixed:** it now means "what came off health was at least their HP, yet they lived". It used to be judged
  from the vanilla steps alone, which missed other mods' reductions, so that hit was wrongly marked saved.
- **Skill-tree passives:** the container shows as `skill_tree` instead of Spell Engine's UUID.
- **README:** explains the hit columns, the flags, and that `hit_ignored` / `effect_refresh` are counts only.

## 4.37.0

**Needs the client update.** Includes 4.36.3. Run record version 2.
- **Run event log** (LeDok 2026-11-17, with Spell Engine Expansion 0.3.7). What run players do and what happens to them,
  as events at the exact tick, instead of once-a-second snapshots:
  - **From Arenas' own hooks:**
    - hits taken: attacker, damage type, raw → after armor → after Resistance/enchantments, absorbed, HP before →
      after, the passives that fired inside the hit, and a lethal/saved flag;
    - hits that didn't land: dodge, shield or cancelled; a hit inside the half-second invulnerability is only counted;
    - effects added and removed; a refresh is only counted;
    - downed, back up, death;
    - swaps: hand, armor and Trinkets slots.
  - **From SEE's `SpellActivityEvents`** (read by reflection; SEE's jar is built with a newer Loom): casts, channels,
    passives with their source container, dodges.
  - **Storage:** `RunRecord.Player.events`, at most 5,000, plus `eventCounts` and `eventsDropped`. The `timeline`
    snapshot is every 30 s only, attributes and hands.
  - **Code:** `stats/RunEvents`, `ServerPlayerRunEventsMixin` (the hit window around `ServerPlayer.hurt`) and hooks for
    `onEffectRemoved`, the equipment check, `die`, and downed/released.
  - **Run details: a Timeline tab.**
    - **What it shows:** per player, with filters (hits, casts, procs, effects, swaps, downs).
    - **How it loads:** paged from the server (`RunTimelinePayload`), with "show earlier" in steps of 300. A going
      run adds new events every 2 s.
    - **Finished runs:** opened from [Details] or the staff history, the tab reads the saved record.
- **Raid regeneration per player** (LeDok).
  - **The new field:** the tier field `regenerationPerPlayer` = HP per second for each player still in the run, healed
    every 5 s.
  - **The old field:** the flat `regeneration` (HP per 5 s) is no longer read, so those controllers regenerate nothing
    until it is set.
  - **Admin screen:** "BOSS REGEN / PLAYER" (HP/s, steps of 0.5).

## 4.36.3

Includes 4.36.2.
- **Raid tier damage applied once** (LeDok: "fix the bug").
  - **The bug:** the boss's `attack_damage` was set to base × the tier's `damageMultiplier`, and every hit on a raid
    player is multiplied by that tier again, so raids hit × tier²: easy ×1.44, normal ×2.25, hard ×4, nightmare ×9.
  - **Now:** the boss keeps its configured attack damage, and only the hit on the player is × tier.
  - **Dungeons:** they already applied the tier once (bosses and mobs spawn with damage ×1); no change.

## 4.36.2

**Needs the client update.** Includes 4.36.1.
- **Class icon = the player's own spell book.** The pack has one book item (`spell_engine:spell_book`) and takes each
  class's look and name from its components.
  - **Saved with the run:** the book stack itself, as SNBT with its components (`RunRecord.Gear.playerClassStack`).
  - **On screen:** the run details send it (`RunDetailsPayload.Row.classIcon`) and draw it, with the book's own name
    as the tooltip.
  - **Older records:** runs saved before this build fall back to the item id.

## 4.36.1

**Needs the client update.** Includes 4.36.0. LeDok's feedback from a real raid on TEST:
- **Heads:** a skin's hat layer drew beside the face, over the name (a dark square). It's on the face now, in the run
  details, the lobby and the ally sidebar.
- **Class icon:** only a real spell book shows one. A skill-tree class no longer shows a vanilla book, and its name
  is in the row tooltip. The icon has no item tooltip.
- **Start closes every screen:** every party member's screens close on Start, the Eden hub and a hosted lobby too.
  - The same happens when players are moved into a dungeon, raid or arena run, and when they go home.
  - What was on the cursor or in a crafting grid, anvil or other input slot goes back into the inventory.
  - If the inventory is full, it goes to the economy inbox with a chat line, not the ground (`util/RunPlayerSafety`,
    `InventoryDropMixin`).
- **Old looks back as client settings:** `run_hud_style` and `loot_reveal_style` ("new" / "classic").
  - "Classic" is the small centered timer and the reveal without a panel, as before 4.34.0.
  - `ArenasClientApi.settings()` lists these and the sidebar/badge settings for a hub's settings page.
- **No auto-opened end screen.** The chat line's [Details] opens it, and a finished run you got rewards from opens on
  Rewards.
- **Rewards tab:**
  - each player's totals are right under their name (they were on the far right);
  - "how it was counted" is always listed, even when no modifier changed anything;
  - a payout of nothing says so.
- **Timer HUD:** the panel widens (up to 480) so the objective fits ("Returning home — /exit to leave now" was cut).

## 4.36.0

**Needs the client update.** Includes 4.35.0. UI rework step 5.

**Run details screen, reworked** (LeDok's D1/D3/D5):
- **Look:** 1:1 text and the hub theme (parchment without Eden). The shell fills the window up to 720×420, and below
  560 GUI px it drops columns instead of shrinking.
- **Title bar:** activity — tier, Hardcore and result pills, phase, time and boss HP. The modifiers line sits under it,
  with the highlights beside the tabs.
- **Tabs:**
  - Party: head, class icon, level, state word, HP bar, dealt, taken, healed and deaths, with the rest in the row
    tooltip;
  - Damage: share bar, blocked, kills, boss phases and the staff lines;
  - Healing: share, on others, on self;
  - Rewards (below).
- **Rewards tab (D5 = B: the top loot reveal stays):**
  - a dungeon or raid win's per-player breakdown now goes there instead of the gray chat line: the totals ("6 loot
    rolls · 840 currency · 1,200 XP") and how they were counted;
  - the end-of-run screen opens on it;
  - the arena summary, and runs without run stats, still use chat.
- **Data:**
  - `RunRecord.Player.rewards` (JSON text lines) is saved with the run;
  - `RunDetailsPayload.Row` gets uuid, playerClass, level, healedOthers and rewards;
  - `RunStats.recordRewards` and `RewardPayout.summary` are new.
- **Dev check:** `-Darenas_ld.devRunDetails=live|end` opens the screen with sample numbers.

## 4.35.0

**Needs the client update.** Includes 4.34.x.

**The lobby can live inside the Eden hub** (LeDok: "only the hub's screens when Eden is there"; built with Eden_LD):
- **New client API:** `ArenasClientApi.setLobbyHost`. When a host is registered, every lobby opening (controller
  block, `/arenasld lobby open`, invites, the badge, joining or creating from the hub) hands the lobby view to the host
  instead of opening Arenas' screen. Without a host, or when it declines, Arenas' own screen opens as before.
- **What stays the same:** the server side doesn't change. The lobby menu stays open while the view is hosted, so every
  action and update works as usual.
- **Hosted view:** it has no title bar (the hub shows the name and ← Back). Popups open on the hub's canvas, and
  closing the view closes only its own menu.
- **`LobbyOpeningPayload`:** tells the client the lobby's activity right before the menu opens.
- **Dev check:** `-Darenas_ld.devLobbyHost=true` hosts the view in a bare test screen.
- `possibleDrops` keeps its diagnostic log line (4.34.5). Eden no longer shows drops.

## 4.34.5

Includes 4.34.4.
- `possibleDrops` diagnostics: when no items are found, the log line now says what the walk saw for each table: missing,
  its class, how many pools and entries, the entry classes, and the last error. For the "No drop data" Fallen Eden's
  gear tables still showed on TEST.

## 4.34.4

Includes 4.34.3.
- `ArenasApi.possibleDropsCount(server, activity, difficulty)`: how many distinct items `possibleDrops` would list
  without its 64 cap (same rules and cache). Eden's create panel uses it for its "+N" cell.

## 4.34.3

Includes 4.34.2.
- **`possibleDrops` reads tables with modded loot functions.** Fallen Eden's gear tables (with
  `dungeon_difficulty:local_scaling`) gave "No drop data": the table was written out to JSON to be read, and that
  mod's function threw while being written, which hid the whole table.
- It now walks the loaded tables directly (pools → entries: items, tags, nested tables by id or inline,
  alternatives / groups / sequences). Fields are found by type, so it works under any mappings.
- The test adds a nested-table check (fishing → fish → cod).

## 4.34.2

Includes 4.34.1.
- **`possibleDrops`** (Eden's create panel showed "No drop data" for a raid):
  - also reads the loot tables a tier's reward commands hand out (`loot give … loot <table>`);
  - keeps whatever part of a table it can read when a mod's loot function can't be written out (that used to drop
    the whole table);
  - logs when an activity has no reward table at all.
- The test now checks real items (a dungeon chest table via a reward command), for one tier and for all tiers.

## 4.34.1

Includes 4.34.0 (needs the client update).

**Lobby screen fixes from LeDok's first look** (GUI scale 2, dark hub theme):
- **Rental build box:**
  - follows the hub theme (it was a light parchment box in a dark theme);
  - the title and its Change and On/Off buttons sit on one line, so the button no longer squeezes the text;
  - the hint, the "−50% to everything you earn" line and the picked build each get a full-width line that ends in
    "…" with the full text in the tooltip, so nothing runs into the other column;
  - more space below it.
- **Rental preset popup:** follows the hub theme too.
- **Run modifier rows:** the reward text gets the room the name doesn't need, so "×2 loot · ×2 currency · +25% XP"
  shows in full. Anything still cut ends in "…" (full text in the tooltip).

## 4.34.0

**Needs the client update.** Includes 4.33.1 and 4.32.0.

**Fix: the start countdown (4.29.0+) never ran on real servers.**
- **Cause:** the game-test class switched it off in a static block, and Fabric API's game-test module creates that
  class on every server.
- **Fix:** the override now applies only in a real game-test run. Live got the same fix as hotfix 4.29.2.

**UI rework, step 4: run HUD and ally HP sidebar** (LeDok's D3, D4, D5):
- **Timer HUD:**
  - a wide dark translucent panel with the countdown in big digits and the objective beside it;
  - a "Hardcore" tag;
  - a long boss-HP bar with the percent in bold (a split boss counts its whole tree);
  - the border uses the hub theme's accent;
  - a narrow window shrinks it slightly instead of clipping it.
- **Ally sidebar** (new): your teammates in a dungeon, raid or arena run, or in a party.
  - **Each row:** head, name, health numbers, an HP bar with absorption in gold, and downed (with the respawn
    seconds), out or offline.
  - **Lowest health:** whoever is lowest, under half, is outlined.
  - **Sync:** the server sends it four times a second, only when it changed.
  - **Visibility:** hidden when you're alone.
  - **Placement:** `ally_sidebar` ("left" / "right" / "hidden") and `ally_sidebar_offset_y` in arenas_ld-client.json,
    built as an anchor plus offset so drag-to-move can come later.
  - **Parties:** `ArenasApi.setPartyProvider` lets Eden_LD feed its parties outside runs.
- **Loot reveal:** stays at the top (D5) and gets a dark translucent backing panel so it reads over terrain.

## 4.33.1

- `ArenasApi.lobbySettings(owner)` returns the owner's forming lobby's settings (private lobbies too), for the hub's
  «Змінити лобі» form (Eden_LD).

## 4.33.0

Includes 4.32.0 (needs the client update).

**Lobby creation API for the hub** (UI rework step 3; Eden_LD builds the browser and «Створити лобі» panel on it):
- `ArenasApi.createLobby(owner, activity, LobbySettings, openScreen)`, `updateLobby(owner, settings)`,
  `activityInfo(server, activity)` and `possibleDrops(server, activity, difficulty)`. `setLevelProvider` sets where a
  player's level comes from. See API.md.
- **Minimum join level:**
  - a new lobby setting, checked on join and on asking to join (not on invites);
  - only checked while a level provider is set (Eden: its activity level);
  - shown as an "Lv N+" pill in the lobby list;
  - a change to it is announced like other setting changes;
  - `OpenLobby` gains `minLevel`.

## 4.32.0

**Needs the client update.** Includes 4.31.0.

**UI rework, step 1 + 2: one lobby screen for dungeons, raids and arenas** (LeDok's decisions D1, D2, D3, D6;
mockups in docs/ui-rework/mockups.html):
- **Shared view:** the three controller screens are now one shared lobby view (LobbyView + a small adapter each).
  It went from about 5,500 lines to about 1,800.
- **Text:** always 1:1, never shrunk. The view fills the window (at most 720×440).
- **Layout:**
  - two columns, party | settings, when there is room (at least 560 GUI px wide, e.g. GUI scale 3 at 1920×1080);
  - one column with Party / Settings sub-tabs below that (e.g. scale 3 at 1366×768);
  - a fixed action bar at the bottom: status line, Leave, Ready, Start.
- **Lists:** members and lobbies are no longer capped at 5 / 6, and everything scrolls.
- **Member cards:** player head, ★ owner, rental, offline, ready, and kick for the owner. A "+ Invite a player" slot
  opens the invite field.
- **Owner settings:** live controls for the owner (tier, visibility, run modifiers as compact rows with the reward
  on the right; details and conflicts in tooltips). Everyone else sees a read-only summary.
- **Hub theme:** with Eden_LD, the screens use the player's hub theme (EdenHubThemeApi by reflection); otherwise the
  Arenas parchment.

**Settings can be changed with others in the lobby** (D2):
- The other members get a line naming what changed.
- A change to the run (difficulty, hardcore, modifiers) un-readies everyone but the owner. Visibility changes only
  notify.

## 4.31.0

Server-only API (no client change of its own); includes 4.30.0.

**Open lobbies server-wide** (player suggestion, Tend1tnuy; for Eden_LD's hub):
- `ArenasApi.listOpenLobbies(server)`: every PUBLIC/FRIENDS lobby forming now across all dungeons, raids and arenas,
  with activity, owner, members/max, ready, tier, hardcore, modifiers and JOIN/REQUEST.
- A revision plus a listener that fires once a second at most when the list changes.
- `ArenasApi.joinOpenLobby(player, activity, lobbyId)` joins or requests through the usual flow, then opens the
  activity's lobby screen.
- See API.md.

## 4.30.0

**Needs the client update** for the new editor. The server works with old clients, but they can't open the editor,
and an old client saving an arena spawner's mob list drops these fields.

**Extra mob data and splitting mobs** (LeDok, high priority):
- **Extra mob data:** every summon (dungeon mob and boss spawners, raid boss spawner, arena mob rows) can carry
  extra mob data as SNBT. It's merged in before Arenas' attributes, equipment and scaling, e.g. `{Size:3}` for a
  size-4 slime.
  - The spawner screens have an **Extra data…** button, and each arena mob row has a `{}` button.
  - Invalid SNBT isn't saved.
- **Split parts stay in the run:** a run slime's or magma cube's parts are run mobs (same team, effects, stats).
  - They hold up the room, wave or raid, and are cleaned up with the run.
  - Before, Arenas stopped run slimes from splitting at all.
- **Part strength:** health is the parent's × (size ratio)², attack is the parent's × size ratio, both × the new
  **split part strength** % (slimes and magma cubes only, default 100).
- **One boss bar:** a splitting boss or room miniboss and its parts share the HUD's boss HP over the whole tree.
  It only goes down.
- **Raids:** a raid with a splitting boss is won when the last part dies.

## 4.29.1

Server-only; includes 4.29.0.
- The start countdown always runs to the end (LeDok: everyone gets the full 10 s to finish what they're doing).
  4.29.0 started early once the arena was loaded, which in practice was at about 2 s.
- The chat line now reads "Preparing the run: it starts in 10 s. Finish what you're doing."

## 4.29.0

Server-only (4.27/4.28 clients are fine); includes 4.28.0 and 4.27.1.

**Start countdown with an arena preload** (LeDok): before, a run start loaded the arena's chunks from disk and sent
them to the whole party at once, which made everyone stutter.
- **What the party sees:** pressing Start in a dungeon, raid or arena lobby (or a queued arena lobby reaching the
  front) now closes the lobby screens, posts one chat line and shows a countdown title, "Preparing… 10" … "1".
- **Preload:**
  - while the countdown runs, temporary chunk tickets load the run area and a square around the entrance (and the raid
    spawner) in the background;
  - these tickets load the chunks but don't tick them, so nothing in them runs;
  - the run starts when the countdown ends, or as soon as everything is loaded (at least 2 s in).
- **Instance:** the instance is held for the lobby during the countdown and isn't offered to anyone else. Lobbies that
  queue in the meantime wait behind it.
- **Cancel:** the party changing, a member going offline, the lobby going away, or (dungeon) a member un-readying
  cancels the countdown with a line saying why. The instance is free again, and the owner can press Start again.
- **Tickets:** they go 10 s after the start (the players and the run's own tickets hold what they need by then), or at
  once on a cancel. Nothing stays loaded, and nothing is saved: a restart during a countdown drops it.
- **Config:**
  - `run_prepare_seconds`: default 10; 0 brings back the old instant start;
  - `run_prepare_radius_chunks`: default 8, max 16.

## 4.28.0

Server-only; includes 4.27.1.

**Invite filter API** (TODO 19, for Eden_LD's privacy setting): `ArenasApi.setInviteFilter(InviteFilter)`, where
`InviteFilter.refuse(ServerPlayer inviter, UUID invitee, String activityId)` returns null to allow the invite or a
line to refuse it.
- It's asked at the start of every raid, dungeon and arena invite.
- On a refusal there is no invite, the inviter gets the line and the invitee hears nothing.
- Without a filter, nothing changes. See API.md.

## 4.27.1

Server-only (4.27.0 clients are fine).

**Fix (urgent, MCP eden A1): long raids broke chunk saving.** A run's stats go into its controller's save as JSON, and
since 4.27.0 (weapon pairs + timeline) a long raid's JSON passed 65,535 bytes, the most one NBT string can hold. C2ME
then failed to write the controller's chunk (`UTFDataFormatException … too long`) every save, so that chunk stopped
saving.
- Longer JSON is now saved as a list of parts of at most 16,000 chars. Short JSON stays one string, and both forms
  (and older saves) read back.
- The timeline keeps at most 240 entries per player (2 h of 30 s entries). Past that the oldest go, except the first.

**Respawn anchors can't be right-clicked in runs** (TODO 17). The new config list `run_blocked_use_blocks` (block ids
or `#tags`, default `minecraft:respawn_anchor`) is checked for raid, dungeon and arena players. They get "That can't be
used during a run."

## 4.27.0

Needs the client update (the run details screen has new player states).

**Run states "forfeited", "won", "lost"** (LeDok):
- A player who leaves a dungeon or raid with `/exit` (or the exit button) before it's over is **forfeited**, even if
  the run goes on and is won without them. Leaving after a win isn't a forfeit.
- When a run is won, everyone still in it (downed and hardcore-out players too) is **won**; in a failed or abandoned
  run they're **lost**.
- Shown in the run details and end screen with their own color and name (en: Forfeited / Won / Lost; uk: Покинув /
  Перемога / Поразка), saved in the run file's `state` (and `forfeited`), and in the staff view.

**Fight stats over the whole fight** (TODO 10), per player in the run file:
- `weapons`: every boss hit filed under the weapon pair in hand (main hand + offhand): hits, damage, and
  [min, mean, max, count] of attack speed, attack damage, crit chance and damage (melee and spell), and the spell power
  of the hit's school; plus the effects active while hitting (highest amplifier). E.g. "two daggers, attack speed 5.2
  on average, 6.1 at most, under Haste".
- `timeline`: a stats snapshot (attributes, effects, items in hand) every 30 s, and on a weapon change or a move of
  more than 10% in attack speed or damage (at most every 5 s).
- `statsStart` / `statsBestMinute` stay as they are; old files stay readable.
- Cost: a few attribute reads and an effect pass per boss hit; one snapshot per player per 30 s (or per change).

## 4.26.5

Needs the client update (the message fix is client-side).
- Fix: players in dungeons and raids kept getting "This block can't be broken here" while fighting. The client asks
  on every attack swing that hits a block, and holding attack asks again every tick, so missed swings in a fight
  counted as break attempts. The line now shows only when the player keeps attacking the same block for about a
  second, and at most once every 3 seconds.
- Rental builds:
  - after a restart, a re-begin that fails (the kit is gone) is tried at most 3 times, 10 s apart, instead of on
    every stats tick;
  - the preview leaves out a stack that can't be sent (e.g. an empty stack nested in a shared rune pouch) instead of
    breaking the player's connection.

## 4.26.4

Server-only.
- Fix: rental builds never began in **dungeons** (raids were fine). A dungeon removes its lobby when the run starts,
  and a raid keeps it as "in run"; the rental code required the lobby to still be there "in run", and its
  once-a-second lobby sync dropped the pick as soon as the lobby was gone. Now a pick is kept while its player is in a
  run and is taken by that run's first stats tick, whatever happened to the lobby; it's only held back while its own
  lobby is still waiting.

## 4.26.3

Server-only (records only). Healing by source in the run stats (LeDok: why does a berserker "heal" more than a water
mage?). Started by MCP eden, finished here. Per player in the run file:
- `healBySource`: effective healing (overheal left out) by source; for a caster it holds the healing they did on
  themselves and on others. `healOthersBySource`: the part on other players.
- Sources:
  - `spell:<id>`: Spell Engine heals (its heal event names the spell and the caster);
  - `effect:<id>`: effect ticks such as `minecraft:regeneration` and modded heal-over-time (wrapped at the
    `applyEffectTick` call in `MobEffectInstance.tick`), and vanilla instant health;
  - `other:<Class>`: anything else, e.g. lifesteal or relic passives, named after the first non-vanilla, non-Arenas
    class on the stack (a short StackWalker, only for run players).
- Natural food regeneration is still not counted.
- `topHeals`: the five biggest single heals (amount, source, seconds into the run, and the healed player's name for a
  heal on someone else).
- Cost: for anything but a run player, an effect tick costs one field check. For run players, a label per effect tick
  and a stack walk only for heals with no known source.

## 4.26.2

Server-only (4.26.1 clients stay compatible). Players revived in a dungeon or raid run come back with a full hunger
bar (food level 20); saturation is left as it is (LeDok 2026-11-09).

## 4.26.1

Needs the client update (lobby screens). Rental builds follow LeDok's preset layout (`falleneden:rental/<level>/<preset>`,
e.g. `rental/25/paladin_holy`, `rental/0/warrior`):
- The provider offers presets, not classes: `RentalProvider.presets(level)` (for each class, all its presets in the
  highest level folder at or below the player's `loot_stage` level that has that class, 0 included) and
  `displayName(kitId)`; `classes()` and `kitFor()` are gone. Needs Eden_LD built against 4.26.1.
- No fixed bands and no "level 5" minimum: a level-0 kit serves level 0.
- The preview lists every offered preset with its name, its own level ("— level 5") and items; the player picks a
  preset. The class (badge, records) is the preset name up to the first "_".
- Records: `loadoutId` = the kit id, `rentalClass` = the class, `rentalBand` = the preset's level folder.

## 4.26.0

Needs the client update (lobby screens). Design: Balance/RENTAL-BUILDS.md.

**Rental builds in dungeons and raids** (optional per player):
- Lobby: "Rental build" is a per-player run modifier (LeDok): a row under the lobby's run modifiers that each member
  switches only for themselves. Switching it on opens a preview of every rental kit at their level band (each kit's
  items as slots with vanilla tooltips); picking a class there confirms it ("Change" opens it again, Off goes back to
  own gear). A member's pick shows as a "Rental: <class>" badge on their member row. Shown only when a rental provider
  is registered (Eden_LD) and offers classes. The band is the highest of 5/10/15/20/25 at or below the player's level
  (`loot_stage`); below 5 the switch is off.
- Run start (the run's first stats tick): effects cleared, then the provider lends the loadout (`begin`, session
  `arenas:<instance>@<start tick>`). If it can't, the player runs with their own gear and full rewards.
- After each respawn in the run the loadout is handed out again (`reequip`). After a restart the rental is begun again
  a few ticks after the player's login (once the provider's own login check ran).
- The rental ends (`end`) within a second once the player is no longer in the running run (run over, left, removed).
- Rewards: the renter gets a per-player "Rental ×0.5" on loot, XP and currency (completion and room rewards). Reward
  commands are unchanged.
- Run records: per player `loadoutId`, `rentalClass`, `rentalBand`; `RunHistoryEntry.loadouts`; staff line
  "RENTAL rogue L20".
- API: `ArenasApi.RentalProvider` (classes, kitFor, begin, end, reequip, isRenting, preview) + `setRentalProvider` /
  `rentalProvider` (Arenas has no loadouts of its own).

## 4.25.1

Server-only.
- Respawn shield (player request): after a dungeon or raid respawn a player can't be hurt for
  `respawn_invulnerable_ticks` (new config, default 20 = 1 s; 0 = off). It ends early on their first melee swing or the
  first damage they deal (no free hits). Void and /kill damage still land.

## 4.25.0

Server-only. Data for class balance (LeDok's goal: a same-level player attacking non-stop for the whole time limit
deals 40% of the boss's HP); no gameplay change. Older run files stay readable (new fields are optional).
- Per run: `timeLimitSeconds`; `bosses` (entity id, name, max HP as spawned or the highest seen, HP left, killed)
  with the sums `bossMaxHealth` and `bossHealthLeft`.
- Per player: `bossActiveSeconds` (seconds in which they landed damage on a boss; "endless attack DPS" =
  `bossDealt / bossActiveSeconds`), `statsStart` (attributes and effects at their first boss hit, their first hit until
  then), `statsBestMinute` + `bestMinuteDealt` (the same at the first hit of their best damage minute), `skills` (every
  unlocked Pufferfish skill node, "<category>/<node>", at run start).
- Stats: attack damage and speed, max health, armor, toughness, `eden_ld:damage_reduction`,
  `spell_engine:evasion_chance`, `mrpg_lib:rage_modifier`, every `spell_power:*` and `critical_strike:*` above 0;
  effects as "id amplifier".
- Staff line adds "on boss 300s, 41/s".
- Cost: per credited hit a couple of counter updates; a stats snapshot only at a player's first (boss) hit and once
  per minute they deal damage.

## 4.24.2

Server-only.
- Fix: the player class (equipped spell book) was never found: 4.24.1 looked up `getSpellsOf` on Spell Engine's
  `SpellContainerHelper`; it is on `SpellContainerSource`. Every run fell back to the skill-tree branch.

## 4.24.1

Server-only.
- Run stats record each player's class at run start: the equipped Spell Engine spell book's item id and its spell
  pool (read by reflection), else `skills:<branch>`, the `falleneden:classes` skill-tree branch with the most
  unlocked nodes (node ids start with the branch). Shown in the staff line ("Lv 69 arcane_spell_book …"), saved in
  the run file and `RunHistoryEntry.classes` (per player; the 4.24.0 constructor stays).

## 4.24.0

Server-only (the new staff text is plain English, no client lang).

**Run levels and biggest hits in the run stats** (LeDok's balance request):
- Per player, at run start: level (`loot_stage:loot_stage`), gear power per slot (Dungeon Difficulty `dd.rsf`,
  head/chest/legs/feet/main hand/offhand, with average and max; crafted gear has none), Limit Break level per slot
  (`limit_break_level`), item ids. Per run: the difficulty's level, from its loot table (`…/level_40` → 40).
- Per player: the three biggest single hits (amount as it reached the target, target type, boss or not, time into
  the run, source, damage type) and damage per source. Source = the Spell Engine spell whose impact dealt it, else
  the weapon (main hand, an arrow's bow), else the pet/projectile type, else the damage type (poison, fire).
- Saved in the run file and the run's save; shown at the front of each player's staff line in the run details
  ("Lv 69 (run 40, +29) · gear avg 42 max 50 · LB … · top hit 6,012 spell:… on boss 1:23 · top sources …").
- `RunHistoryEntry` gains `runLevel`, `playerLevels`, `gearPower` (per player); the old constructor stays.
- Cost: one map update per credited hit (no allocation after a source's first hit), a few allocations only for a
  new top-3 hit; the gear snapshot once per player per run. Spell ids come from an optional mixin into Spell
  Engine's impact (`@Pseudo`, does nothing without Spell Engine).

## 4.23.1

- Hardcore dungeons and raids (LeDok): a player who dies (or, in a raid, disconnects) is out of the fight at once
  but no longer leaves the run. They spectate the party and never respawn; if the party wins they are revived at
  the end (prior game mode, full health) and get the rewards like everyone. The run is lost when every player in
  it is out (new dungeon outcome "the whole party fell"). Arenas' hardcore is unchanged.
- New messages need the client update (lang).

## 4.23.0

Needs the client update (new screens and the breakable-blocks client check).

**Run stats Phase B: end screen, saved history, more counters.**
- End screen: when a dungeon or raid run ends, every player of it gets the final run details (shown once the loot
  reveal is over) and a chat line with the result, time and highlights (top damage, most blocked, top healer) and a
  **[Details]** link (`/arenasld run last`).
- Saved history: one small gzip JSON file per finished run (`<world>/arenas_ld/runs/<runId>.json.gz`) plus an index,
  written once off the server thread and kept 30 days (pruned at server start).
- Staff: `/arenasld run history [player]` and `/arenasld run open <runId>`; API `ArenasApi.runHistory`,
  `openRunDetails(staff, runId)`, `openLastRunDetails(player)` (see API.md).
- New counters: damage blocked by source (shield, armor, Resistance, protection enchantments, absorption), boss
  damage, kills and boss kills, time alive, and for staff overkill, overheal and assists. Boss phases by HP
  (75/50/25%).
- Totals are saved with the run, so a restart mid-run keeps them.
- Fix: a hit soaked entirely by absorption hearts wasn't counted as blocked (Player.actuallyHurt returns early).
- Payloads to a player whose client lacks the channel are skipped instead of throwing (NeoForge threw, which
  broke the rest of a run's end).

**Breakable blocks in runs** (LeDok's design):
- Global `run_breakable_blocks` (block ids and `#tags`; first entries `bosses_of_mass_destruction:void_blossom` and
  `bosses_of_mass_destruction:vine_wall`).
- Per controller (dungeon and raid admin screens, General tab, or `/arenasld activity breakable <id> ...`, or
  `ArenasApi.setBreakableBlocks`): its own list, added to the global one or replacing it (empty = nothing).
- Per difficulty: **Block breaking** in each tier tab (`allowBlockBreaking`), **off by default for every tier**.
  Off switches both lists off.
- Only run players in Adventure (alive) can break; no drops, no XP; nothing is restored. Other blocks: an
  action-bar line "This block can't be broken here".

## 4.22.4

- Fix: the run details screen could show an old run instead of the one being played. A run's stats were closed
  only by the run's own once-a-second check seeing it over; a run its controller took away before that (abandoned,
  ended between two checks, cleaned up) stayed listed for good, and the lookup took the first (oldest) listed run of
  the player. Now a run that stops ticking is ended within 2 seconds, and the lookup takes the newest run.

## 4.22.3

- Raid respawns (LeDok's plan): downed raid players come back together at the next shared mark, on an interval set
  **per raid** in the raid controller's admin screen: its old "Respawn time" field is now "Respawn interval (s)"
  (seconds, default 60). The global `raid_respawn_wave_ticks` is only the fallback for a controller set to 0 (it
  used to override every controller).
- Migration: the interval is saved under a new key (`respawnWaveTicks`); the old per-player `respawnTimeTicks`
  (often the old 5 min default) isn't read, so every existing raid starts on 60 s. Set another interval in the
  admin screen.
- The death time penalty (time taken off the raid timer per death) is unchanged.

## 4.22.2

- Raids with `raid_respawn_together`: everyone downed now comes back TOGETHER at the next shared mark, so all
  countdowns and the party bar show the same "next wave in N s". Before, the per-death extra (`respawn_per_death_*`)
  delayed players with earlier deaths past the mark the others used, a whole interval later. New config
  `raid_per_death_extra` (default false) brings the old behavior back. Raids without the shared clock and dungeons
  keep the per-death extra.
- `resetCooldowns` (Moderation buttons, `/arenasld activity resetcooldown`) now logs refusals too ("<actor> tried to
  reset cooldowns of <id>: none on cooldown / no such activity"), so a click that changed nothing shows in the log.

## 4.22.1

- A downed player who respawns inside a dungeon or raid (respawn timer over: back at the room's respawn point or
  the entrance) loses every status effect, buffs too, as on leaving the run. The run modifiers' own effects aren't
  status effects (player speed is an attribute modifier, frozen ground the client's flag, damage multipliers are
  hooks), so they stay. Arenas' revive with the next wave is unchanged.

## 4.22.0

**Run details: live run stats (RunStats Phase A)** for dungeons and raids:
- A screen with each player's state (alive/downed/out/offline), deaths, respawn timer, HP, damage dealt and taken,
  and healing; the run's difficulty, hardcore, modifiers, room/phase line, time left/elapsed, boss HP, and the win's
  base rewards with reward modifiers. Updates about once a second while open, only when something changed.
- Opened by the **Run details** key (default `;`), `/arenasld run details`, `ArenasApi.openRunDetails(player)`, and
  for staff `ArenasApi.openRunDetails(staff, activity, instance)` (adds the HP nobody was credited for).
- Credit as the design says: hits, projectiles, pets and summons → their player; damage over time → whoever last put
  a harmful effect on the mob; no attacker → the last player who hit it; Spell Engine heals → the caster (its public
  heal event, by reflection); hunger regeneration isn't counted. Only HP really lost (no overkill).
- Cost: one field on living entities; outside runs a hit or heal costs one null check; totals only; config
  `run_stats.enabled` (default true).
- Not yet (Phase B): blocked damage by source, boss damage, kills, time alive, the end screen, saved history and
  the staff history tab. Totals aren't saved across a restart yet.

## 4.21.1

- Reward popup: items that went to the inbox (full inventory) or the ground no longer get a text tag each (with
  20 items the tags ran into one unreadable line). Such a card gets a small colored corner marker (blue inbox,
  amber ground), and one line under the cards counts them: "Sent to your inbox: 20 (inventory full)" /
  "Dropped at your feet: 3". Works with wrapped rows.
- Staff: reset instance cooldowns. `ArenasApi.resetCooldowns(server, id, instance|null, actor)` and
  `/arenasld activity resetcooldown <id> [pos [dimension]]` make an instance on cooldown (or all of an activity's)
  free at the next tick; the queue moves on as usual. Logged with who did it.

## 4.21.0

- **One lobby at a time:** creating or joining a lobby (an accepted invite or join request too) in any dungeon,
  raid or arena takes the player out of the lobby they were in, once the new lobby has accepted them (a full or
  refused lobby leaves them where they were). Ownership passes to another member, or the old lobby closes when they
  were alone; they get "You left the lobby <activity>." A run (or BusyLib busy) still blocks. Being in another
  lobby no longer refuses invites and join requests.
- **Lobby badge** on the HUD while in a lobby: "Lobby: <activity> (2/4, 1 ready)". Client config
  `config/arenas_ld-client.json`: `lobby_badge` = `top_left` (default), `top_right` (under the effect icons) or
  `hidden`. The server sends it only when it changes (checked twice a second).
- **Open your lobby from anywhere:** `/arenasld lobby open` (no arguments), clicking the badge with the chat open,
  and `ArenasApi.ownLobby` / `ArenasApi.openOwnLobby` for a hub button. The remote screen does everything the
  block's does (ready, leave, invite, run modifiers).
- `ActivityHost` gained `getLobbies`, `getMaxPartySize`, `leaveLobby(UUID)`; the unused raid-only
  `removePlayerFromOtherLobbies` is gone.

## 4.20.1

- Fix: a player sent home after a run (seen after a failed dungeon) could get no chunks until they rejoined. A
  move packet asked the chunk loader to remove them from a chunk they weren't registered in; vanilla throws there
  (`DistanceManager.removePlayer` NPE) after the player's section was already updated, so they were never
  registered again. That removal is now skipped (with a warning naming the player), so the move registers them
  and the chunks load. It covers every cause, also the one seen on live without a run.
- Going home (every way out of every mode): the old game mode is restored before the teleport, and the teleport
  holds the destination chunk loaded for the arrival (vanilla's post-teleport ticket), so a downed spectator
  arrives as a normal player.

## 4.20.0

**Hardcore is a run modifier** (LeDok): "Hardcore run" (`hardcore_run`, wither skeleton skull) sits in the lobby's
run modifier list; the separate hardcore switch is gone from the dungeon, raid and arena lobby screens.
- Gameplay unchanged: one life each, the same hardcore death/eject rules and respawn behavior.
- Rewards: loot rolls and currency more ×2 (as before); XP is now **increased +25%** (was ×2).
- New effect flag `effects.one_life`; the lobby/run is hardcore (`hardcoreEnabled()`, HUD tag, invite warning,
  stats, leaderboards) while a picked modifier has it. A `run_modifiers` entry that replaces a built-in without
  `effects` keeps the built-in's effects, so tuning `hardcore_run`'s rewards keeps the one life.
- Old saves: lobbies and runs (also runs still going across the restart) with the old hardcore flag load with
  `hardcore_run` picked, and get its rewards once. The old hardcore payloads and `Lobby.withHardcore` switch
  `hardcore_run`.
- uk/en texts for the modifier and the updated hardcore reward lines.

**Run modifier config, new modifiers, conflicts** (LeDok):
- Every built-in run modifier is written into the config's `run_modifiers` with all its values when missing
  (entries already there, e.g. the live `frozen_ground`, stay as they are). Edit the numbers there.
- Built-in Frozen ground now defaults to +15% XP, +25% currency (LeDok's live values).
- New: **XP to loot** (`xp_to_loot`, «Досвід у здобич»): no XP from the run, +2 loot rolls (flat). **Currency to
  loot** (`currency_to_loot`, «Монети у здобич»): no currency, +1 loot roll (flat).
- New `conflicts` per modifier (config-editable; either side listing the other counts). Built-in pairs:
  items_to_xp–xp_to_loot, items_to_xp–currency_to_loot, currency_to_xp–currency_to_loot, currency_to_xp–xp_to_loot.
  A conflicting row is strong red in the lobby with a dark red switch and "Conflict: …"; pressing it is refused
  with a chat line; a lobby holding a conflicting pair (config changed later) can't start, for all three modes
  (also when an arena lobby launches from the queue).
- Includes everything from 4.19.3 below (never deployed on its own).

## 4.19.3

- Creating or joining a lobby (from any tab, an accepted invite too) now opens your lobby tab in the dungeon, raid
  and arena screens instead of leaving you on the lobby list.
- The raid and arena screens' instance pills count a cooldown down every second while the screen is open, and
  turn FREE at 0 (they stayed at the number the screen opened with).
- Dungeon lobbies: pressing Create while busy (BusyLib, e.g. a tutorial) or already in a lobby now says "You are
  already in another lobby or game." like raids and arenas, instead of doing nothing.
- A `run_modifiers` entry that replaces a built-in with an empty `name`, `description` or `icon` keeps the
  built-in's (the lobby showed the raw id, e.g. `frozen_ground`).

## 4.19.2

- Leaving a raid now wipes every status effect, buffs too, like dungeons and arenas (4.19.1 cleared only the
  harmful ones). Every way out and every mode go through the same return: win, loss, timeout, staff end, /exit,
  hardcore death, disconnect expiry, and offline players on their next login.

## 4.19.1

- Leaving a raid (win, loss, timeout, staff end, /exit, hardcore death, disconnect expiry, offline players on their
  next login) now removes every harmful status effect (wither, poison, mod debuffs); beneficial and neutral ones
  stay. Dungeons and arenas already wipe all effects when a player leaves, as before.

## 4.19.0

**Lobby run modifiers** (dungeons, raids, arenas): the lobby owner switches them on under the hardcore switch;
everyone sees them; several stack. The built-in seven (config `run_modifiers` can replace or add):
| Modifier | Gameplay | Rewards |
|---|---|---|
| Frozen ground | run players slide as on ice | +25% XP, +25% currency |
| Glass cannon | run players deal and take ×4 damage | +2 loot rolls (flat) |
| Tanky mobs | run mobs ×2 health | +1 loot roll (flat) |
| Bloody mobs | run players take ×2 damage | +1 loot roll (flat) |
| Items to XP | — | no loot items; every final loot roll +10% XP (dungeons, raids) |
| Currency to XP | — | no currency; +25% XP |
| Speed run | run mobs and players ×1.5 speed | +10% XP |

- Reward model: `(base + Σ flat) × (1 + Σ increased) × Π more`, then conversions (loot/currency into increased
  XP, before XP's more factors). Flat bonuses apply to completions only, not to rooms or arena wave rows.
- Effects apply only to the run's players and mobs (minions too), and end when a player leaves or the run ends,
  also across restarts (refreshed by the run every half second).
- Damage multipliers stack between modifiers (Glass cannon + Bloody mobs = ×8 taken).
- Arena per-player wave rows roll `arena_player_row_rolls` times their rolls (config, default 1; live: 3). The old
  LuckPerms `arena_loot_rolls` is no longer read.
- Lobby data format changed again: clients need 4.19.0.

## 4.18.0

**Reward modifiers** (one formula for every payout):
- `final = base × (1 + Σ increased) × Π more` for loot rolls, currency and skill XP: dungeon completions, dungeon
  room rewards, raid wins, arena per-player wave rows and the arena summary. Hardcore is more ×2 (no per-mode
  hardcore code left). Currency and XP round half up; loot rolls are fractional (the fraction is the chance of
  one more roll).
- Dungeon and raid completions roll the tier's loot table `completion_loot_rolls` times (config, default 3)
  before modifiers.
- LuckPerms: new percent keys `arenas_ld.loot_bonus`, `xp_bonus`, `currency_bonus` (+ per-mode overrides,
  `arenas_ld.bonus_name`). The old keys are still read and converted until they are replaced.
  Prime with `loot_bonus 0.5` gets 4.5 rolls on average instead of 5.
- LuckPerms bonuses now also apply to dungeon room rewards.
- Data-driven run modifiers: `run_modifiers`, `activity_modifiers` and time-windowed `reward_events` in the config.
  New API `ArenasApi.registerRewardModifierSource`.
- Players get a per-stat breakdown in chat after a completion, a raid win and the arena summary. Lobby headers list
  the active run modifiers. The lobby data format changed, so clients need 4.18.0.

## 4.17.2

- Hardcore doubles items and skill XP too, not only currency, so it is 2× everything in every mode:
  - dungeon and raid wins: loot rolls ×2 after the LuckPerms roll clamp (3 → 6, Prime 5 → 10), skill XP ×2;
    the LuckPerms currency and XP multipliers apply on top, as before;
  - dungeon room rewards: loot rolls, currency and skill XP ×2 (effects stay single);
  - arenas already doubled wave loot, currency and XP.
- The hardcore descriptions now say "2× items, currency and XP" (en_us, uk_ua).

## 4.17.1

- Raids respawn downed players together every minute by default (`raid_respawn_wave_ticks` 1200, was 600).
  A config file that already has the key keeps its value.

## 4.17.0

**Respawn timer** (dungeons, raids, arenas):
- Downed players see a countdown on the action bar: "Respawn in 12 s · Watching Bob — sneak to switch"
  (arenas: "Respawn with the next wave"). Their party sees a red boss bar, "Downed: Bob 12 s · Alice 30 s",
  while anyone is downed. These are plain vanilla action-bar and boss-bar messages; older clients show the English fallback.
- Dungeons: a downed player waits at least `dungeon_respawn_min_ticks` (default 10 s), whatever the controller
  stores (live controllers often keep 2 s). The protect-room +50% stays on top.
- Dungeons and raids: every earlier death of the same player in the same run adds `respawn_per_death_ticks`
  (default +5 s), up to `respawn_per_death_max_ticks` (+60 s). The count is saved with the run.
- Raids: with `raid_respawn_together` (default on), downed players come back together every
  `raid_respawn_wave_ticks` (default 1 min, counted from the raid's start), once their own per-death wait is over.
  Off: each player on their own timer (controller respawn time + the per-death extra), as before.

## 4.16.2

**Fixes:**
- Crash: a room cleared while a party member was offline (inside the disconnect grace) crashed the server.
  The offline member's loot was rolled with GIFT parameters, which need a player. Offline rolls now use
  CHEST parameters, and a loot roll that fails for any reason is logged and gives nothing instead of
  throwing out of the controller tick. Arena floor loot goes through the same guarded roll.

## 4.16.1

**Fixes:**
- A player could keep a run's no-friendly-fire team after the run. If a run's end never ran for them (for
  example, the server stopped while a won raid was closing), the next run they started stored that team
  as their "previous team" and gave it back at its end, run after run. A run start now never stores
  another run's team (`ald_d_`/`ald_r_`/`ald_a_`). It keeps the real previous team if one is still
  stored, and otherwise none, and logs a warning.
- An old run ending late (for example one restored after a restart) no longer takes a player off the team
  of the run they are in now, or takes the previous team saved for it.

**New:**
- `/arenasld team release <player>` (ops): takes a player off a run team no run has them on, gives back
  their saved previous team, and deletes the team once it's empty. Refused while the player is in a run.

## 4.16.0

**Admin screens: several admins can edit at once** (issue #17):
- Saving one tab no longer resets everyone's open admin screens. A snapshot now merges field by
  field: a field nobody is editing takes the new value, and unsaved edits stay, in every tab and
  for every admin. Before, another admin saving "Easy" threw away unsaved edits on "General", and
  so did the same admin saving another tab.
- If another admin saved a field you are editing, your value stays and the footer warns about it.
  The warning names who saved and shows their value. The tab gets a yellow ⚠. Saving overwrites
  their value on purpose; **Use theirs** drops your edit instead.
- Tabs with unsaved edits show a "•". When another admin's save changes other tabs, the footer
  says who saved which tabs.
- Saving sends only the fields you changed. So a save can't revert a field another admin saved
  while you were editing a different one.
- Admin snapshots name the op who last saved through an admin screen (kept in memory only). The
  snapshot format changed, so clients and server need the same version.
- A resized dungeon admin screen kept its tab but lost unsaved edits; they now stay.

**Lobbies show the entry requirement when it is met** (issue #8):
- New API `ArenasApi.registerEntryRequirement`: a hub labels what entering needs ("Lv 25+"). Players who
  meet it see the label in green under each difficulty they may pick (dungeons, raids), and in the arena
  lobby header. A difficulty they don't meet still shows the gate's refusal, lock and all.
- Nothing shows until the hub (Eden_LD) registers the label.
- An invite to a player who doesn't meet the requirement was already refused with "<name> can't enter:
  <reason>"; that's unchanged.

## 4.15.0

**Security** (a modified client could do all of these):
- The boss mob id, attribute and equipment editors of spawners had no permission check on save, so
  any survival player could rewrite them. They now need creative or permission level 2, the same as
  opening those screens.
- Lobby and spawner-editor packets no longer load chunks at positions the client names. Spamming
  them with far-away coordinates generated chunks on the server thread.
- Client-sent list sizes are checked before anything is allocated. A forged size made the server
  try to allocate gigabytes.
- Room and spawner editor data (reward commands, loot tables, mob setups) is sent only to players
  who can open those editors, instead of to everyone online.
- Controllers no longer sync their saved state to nearby clients. That state included every run
  participant's return point (where they came from, often their base), plus lobbies, invites and
  tier configs with reward commands. Clients now get only the instance list, which is all the
  Dungeon Tool overlay uses.
- Reward commands skip a winner whose name isn't a plain Minecraft name, logging a warning. On
  offline-mode servers a player named `@a` could turn `give @dungeonplayer …` into a command for
  everyone. Floodgate's `.` prefix for Bedrock players is allowed.

**Fixes:**
- A player who left a raid (`/exit`, hardcore death, disconnect expiry) couldn't die until the raid
  ended. Raid damage scaling and item restrictions also kept applying to them anywhere.
- Raid instance cooldown used the "respawn time" setting instead of the cooldown setting.
- A death penalty larger than the time left in an arena wave switched the wave timer off, so the
  wave could no longer be lost on time. The wave now times out on the next tick.
- An arena player who came back after the disconnect grace ran out was sent home, then teleported
  back to their old entry point when the run ended.
- A dungeon with no rooms linked was won on its first tick, with full rewards. Starting one now
  fails with "this dungeon has no rooms", and if every room is unlinked mid-run it ends as a loss.
- Active runs now mark their controller's chunk for saving every tick. Before, a restart could bring
  back stale run state, such as a player who had left still listed as in the run.
- An Economy_LD build without the newer `give`/`deliverItem` API turned off all currency rewards.
  Economy_LD call failures are now logged instead of losing the reward silently.
- One failing event listener no longer skips the others. For example, an error in one activity's
  disconnect handling stopped the next activity from starting its grace timer.
- Config: a syntax error in `arenas_ld.json` crashed the game on startup. The defaults (or, on
  `/arenasld reload`, the previous settings) now stay in effect, and the file isn't overwritten.
  `/arenasld reload` reports when the file couldn't be read. `dungeon_damage_source_filter` and
  `puffish_skills_tree_id` weren't applied by a reload. Saves can no longer leave a truncated file.

**Runs survive disconnects and restarts:**
- Dungeon and arena runs were lost the moment nobody in them was online. A solo player's dropped
  connection, and every server restart, ended the run, even though disconnect grace exists for that.
  A run now ends as abandoned only once everyone still in it has stayed away past the grace.
- A dungeon run counted only players in the boss spawner's dimension as online, so a party standing
  at an entrance in another dimension was "gone".
- While everyone in an arena run is away, the run holds still: no wave timer, no wipe, no next wave.
  The first player back stands in it again, at a respawn point, instead of coming back downed. As the
  only one there, coming back downed counted as a wipe.
- Disconnects at server shutdown are now recorded (dungeon players were saved as still in the run),
  and disconnect grace carries over the restart. A player offline with no disconnect on record, after
  a crash, gets their grace from the first tick after the restart.
- The disconnect every player gets when the server stops no longer counts as a hardcore death (it
  wiped every hardcore raid and arena on restart). It also no longer costs a raid its death-time
  penalty once per player.

**Breaking a controller mid-run:** its runs are now ended as staff force-end does, and closed at
once. Before, they vanished with the block: the players stayed in the instance in Adventure or
Spectator, still marked busy and on the run's team, with the mobs alive and the chunks held until
the server stopped.

**Instances at the same coordinates in different dimensions** (copied instance dimensions):
- Raid and arena controllers tracked runs, and instances flagged for removal, by spawner position
  only. A second run at the same position in another dimension replaced the first, which then never
  ticked again, leaving its players stuck. Runs are now keyed by dimension and position. Older saves
  still load, and removal flags saved by position are matched to the running instance there.
- When a run ended on an arena instance flagged for removal, every instance at that position was
  unlinked, in all dimensions. Now only that instance is.
- Each run's no-friendly-fire team is now named from its instance's dimension and exact position.
  The old names came from the position's hash code, so two instances could share a team, and one
  run's end deleted it from under the other. A team left under the old name by a run that was going
  during the update is deleted when that run ends.

**Doors and chunk loading:**
- Doors are now always set as a whole, and the run loads a door's chunks before changing it. Before,
  at run start the run's chunks were still loading, so a door outside its Room Controller's own
  chunk could silently keep the previous run's state (the way in staying shut). A door that crossed
  an unloaded chunk border could end up half open, and one block already in the new state stopped
  the change from reaching the rest. Such doors now heal on their next change.
- Entering a room is noticed on every block of the doorway. The door list the run watches was built
  one tick after run start, while chunks were loading, so it could hold just one corner block of a
  doorway and the run sat on "Explore".
- Dungeon runs also keep their mobs' spawn positions and the rooms' respawn points loaded. Before,
  only the spawner blocks were kept loaded, and mobs could stand in other chunks.
- Arena runs now keep their battle area (the battle radius, up to 128 blocks) and entrance loaded,
  as dungeons and raids already did. Before, an arena unloaded as soon as its players left or
  disconnected, or the server restarted. Its mobs unloaded with it, counted as killed, and the wave
  was cleared and paid out with the mobs still there.
- Dungeon rooms and arena waves no longer count a mob that isn't loaded yet as dead (or a protect
  target as lost) in the first ticks after a run starts or the server restarts.
- `/exit` from a raid or arena whose spawner is in another dimension than its controller looked the
  spawner up at the same coordinates in the controller's dimension, loading a chunk there, and its
  end missed the spawner.

**Build:** VectorLib 0.7.2 (was 0.2.6). CI now builds VectorLib from its public repository first.
Every CI run since the VectorLib migration had failed on the missing dependency.

## 4.14.0

- **Downed players watch their party instead of flying free.** Downed run players (dungeon, raid,
  arena) are still spectators, but their camera is now put on the nearest standing teammate of their
  run (same dimension first), with an action-bar hint "Watching <name> — sneak to switch". Sneaking
  switches to the next teammate instead of leaving the camera. The spectator menu's teleport and
  clicking an entity only work on a standing teammate and only switch the camera; any other target
  (players outside the party, other instances, mobs) is refused. When the watched teammate goes down,
  leaves, logs out or changes dimension, another one is picked.
- **Tether.** With nobody left standing, a downed player is held near where they went down: farther
  than `downed_spectator_radius` blocks (new config key, default `16`; `0` or less pins them to the
  spot), or in another dimension, puts them back on it, checked every 5 ticks.
- The hold lasts from going down until respawn, `/exit`, hardcore removal, disconnect expiry or the
  run's finalize (so it covers the exit timer), and is applied again when a downed player reconnects
  (on the same spot). Normal spectators and admins are not affected. Server-side only: the two new
  messages have English fallbacks for clients without this version.
- Fixed: an arena player whose wave was cleared while they were offline came back as a spectator
  for the rest of the run (the wave revive had marked them standing while offline). They now come
  back downed and are revived with the next cleared wave. A participant who never left is no longer
  turned into a spectator by the join handling.

## 4.13.0

- **Run leftovers are cleaned up**, in dungeons, raids and arenas, without any setup: Arenas_LD
  follows the players rather than sweeping an area (instances have no bounds, and raid copies sit
  close together). Whatever a run player spawns during the run (Spell Engine summons, projectiles,
  pets, thrown items; a summon's projectiles count as its player's) is tagged with the run. When the
  run is over for a player (the run closes in any way, including staff force-end, or they `/exit`,
  die out in hardcore or stay away past the disconnect grace), they are sent home first, then their
  Spell Engine summons and projectiles are removed, their pets (tamed wolves, Saint's Dragons dragons,
  horses…) are teleported to them and never deleted, and items they threw (and a thrown trident) go
  back into their inventory. An offline owner's pets and items stay put and come over when they join or the next time
  they load. Leftovers in chunks that weren't loaded are handled when they load (one tick later, never
  inside the chunk load), unless their owner is in that very run again. Run mobs, minions and
  fixtures (armor stands, item frames, paintings, display entities, NPCs_LD NPCs) are never touched.
- At run start, the party's Spell Engine summons left by an earlier run within 48 blocks of where
  each player landed are removed; real pets stay.
- Each cleanup is logged with counts by entity type: `[Arenas] Run cleanup (<activity id> <instance>,
  <player>): removed {...}, returned N pet(s), returned M item stack(s)`.
- The fresh-entity check costs one map lookup per owned entity: Arenas_LD keeps an index of run
  players, updated where players enter and leave runs and rebuilt from the loaded controllers every
  5 s and after a join (a restart).

## 4.12.0

- **`/exit` works mid-run in raids and arenas**, as it already did in dungeons. It's a forfeit: the
  player goes home at once (game mode and health restored, busy cleared, off the party team), gets no
  rewards from that run, and the party is told. The run goes on for the others; if nobody is left, a
  raid is lost and an arena run ends as abandoned on the next tick. Before, `/exit` only worked once
  a raid or arena run was over.
- An arena run whose remaining players all left with `/exit` now ends as abandoned (a forfeiter who
  stays online no longer counts as still in it).
- Fixed: a raid could lose its boss when the boss's chunk unloaded ("Boss entity disappeared" with
  the boss alive and saved in its chunk), and the next party found two bosses. Raids now hold chunk
  tickets on the spawner, the entrance and the boss's chunk (following the boss, whose last position
  is saved with the run), wait for an unloaded boss to load instead of losing at once (lost only
  after 5 s with its chunk loaded and no boss, or 30 s in all; the timer pauses meanwhile), discard
  their boss whatever ends the run, and sweep the arena for stray run-spawned mobs of the boss's
  type at battle start and every 5 s while running.

## 4.11.0

- **Commands on win** for dungeon and raid tiers: each tier tab of the Dungeon and Raid Controller
  admin screens has a command list under the loot, currency and XP fields (✕ to remove, a text field
  and Add, up to 8 commands of up to 256 chars, saved with the tier's Apply). They run as the server
  after the tier's loot, currency and XP are paid, with the room reward rules: `@dungeonplayer` or
  `@s` runs once per loot-eligible winner with their name, anything else runs once. Hardcore and
  LuckPerms perks don't change them. Tiers saved before 4.11.0 load with none.
- **Offline winners get their commands on their next join**: their per-player commands are queued in
  `data/arenas_ld_pending_reward_commands.dat` and run once they are home (after any pending eject).
- The reward popup is unchanged: it shows loot, currency and XP; what a command gives is delivered by
  the command itself.
- Reward commands (rooms too) now accept `@s[...]`: it becomes `@a[name=<player>,...]` instead of a
  name with brackets, which never parsed. A command that fails is logged instead of failing silently.
  The server drops a leading `/` and blank entries from room commands as well.

## 4.10.0

- **"Scale minions" switch on every spawner** (Mob Spawner, Dungeon Boss Spawner, Raid Boss Spawner,
  Arena Spawner), on by default. Turn it off for a boss that already scales its own minions from its
  health or attack damage, so they aren't scaled twice. Its minions are still minions (its team, no
  loot or experience, gone with the boss); Arenas_LD just doesn't multiply their health and damage.
  Saved with the spawner; spawners from earlier versions count as on. Op only, like every spawner edit.

## 4.9.1

- Fix a server crash when a dungeon wave spawns: `RunMinions.recordScale` removed its scale tag
  through `getTags()`, which another mod in the pack returns as a read-only copy
  (`UnsupportedOperationException` in `ImmutableCollections.removeIf`). It goes through `removeTag` now.

## 4.9.0

Staff tools for hubs: an activity's live status, a teleport to its controller, its admin screen from
anywhere, renaming and ending runs, all by activity id, for moderation screens such as Eden_LD's.
Arenas_LD still depends on nobody.

### Admin API

- **`ArenasApi.status(server, id)`**: every instance (free, running, cooling down with the ticks
  left, waiting to be unlinked), the runs going on, open and queued lobbies and their players, and
  setup warnings:
  - a generated id, no name, no difficulty enabled (dungeons and raids), no instance linked,
    instances waiting to be unlinked;
  - the controller gone, or its chunk not loaded.

  A run shows its difficulty, players, time elapsed and left (-1 when nothing counts down, such as
  an untimed raid or an arena wave without a timer), whether it is closing, and a short phase:
  - dungeons: "Starting", "Room 3", "Room 2/5", "Entering room 2", "Exploring, 4 cleared", "Boss
    room";
  - raids: "Starting", "Boss 42%" ("Boss" while the boss isn't loaded);
  - arenas: "Prepare", "Wave 4/10", "Wave 5" (endless), "Wave 5 incoming";
  - all: "Closing (won)", "Closing (lost)", "Closing (ended by an admin)".

  It reads only the saved index and what the controller holds in memory and never loads a chunk,
  so a hub can poll it every couple of seconds for every activity.
- **`teleportToController(player, id)`** puts a player next to the controller, facing it, from any
  dimension: the closest free 2-high spot on solid ground within 3 blocks with no liquid, fire or
  other harmful block or portal, else on top of it. Refused during a run or while BusyLib marks the
  player busy (naming why), and reported when the teleport didn't happen (a refused dimension change).
- **`openAdmin(player, id)`** opens the controller's admin screen from any distance or dimension.
  Operators only; it closes if they are deopped.
- **`rename(server, id, name)`**: blank or over 48 characters is refused; hubs hear about it once.
- **`forceEnd(server, id, instance)`** ends the runs of an activity, or of one instance, as staff
  (see below). Run listeners get the new **`Outcome.FORCED`**: a `switch` over `Outcome` needs a
  case for it.
- **`forget(server, id)`** and **`location(server, id)`**.
- The activity index (`arenas_ld_activities.dat`) now records whether an id was generated. Entries
  saved before 4.9.0 count as generated only in the position form (`arenas_ld:dungeon_10_64_-3`).

### Ending runs as staff

- **`/arenasld activity stop <id>`** ends every run of the activity, and
  **`/arenasld activity stop <id> <pos> [dimension]`** only the run at that boss or arena spawner.
  Op level 2.
- A run still going ends as a loss marked as ended by staff:
  - its players get the defeat title and read "Dungeon ended by an admin." (or Raid / Arena; for
    an arena this replaces "Arena over at wave N.");
  - no rewards, except that an arena still pays for the waves reached, as on any loss;
  - the boss is removed as on a loss (a dungeon clears its boss room; the room being fought keeps
    its mobs until the players leave);
  - the usual exit timer follows, and `/exit` leaves at once.

  It is reported once, as `FORCED`, never as a win or a loss. Ordinary losses (out of time, wiped
  out, a missing boss or arena spawner) still report `LOSS`.
- A run already on its exit timer is closed on the spot: its players are returned now, it keeps its
  result, and nothing is reported or paid again. A won run is never turned into a forced one.
- A run stuck after a damaged save (a phase that can't be read) is cleaned up (its mobs removed) and
  its players are returned, without reporting anything. So is a raid run whose dimension is gone.
- A dungeon whose boss spawner is gone mid-run used to say "Dungeon ended by admin."; it now says its
  boss spawner is gone.

### Admin screens

- **Admin screens work from anywhere.** Each knows its controller's dimension and sends its edits
  to that controller, so `ArenasApi.openAdmin` can open one from any distance or dimension. The mob
  arena admin screen now gets its data from the server instead of the controller's copy on the
  client.
- **Open admin screens stay current.** They are updated when a run starts or ends, when an
  instance's cooldown runs out, and when another op edits the controller. Those run and cooldown
  updates never overwrite a field you are typing in; after Save, every field shows what the server
  accepted, so a refused or clamped value snaps back. On dungeon and raid screens, a settings change
  by another op re-reads every field (the arena screen keeps each field you are typing in).
- The arena admin screen shows an instance's cooldown in seconds and PENDING REMOVAL on a running
  instance unlinked during its run (pressing ✕ again cancels it).

### Commands

- **`/arenasld activity forget` is refused while the controller is still there.** It used to drop a
  live controller's entry too, which then vanished from hubs until the next restart. Break the block
  instead; `forget` is for entries whose block a tool removed without a block update.
- `/arenasld admin` opens through the same op check as the API; a refusal is shown as a command
  failure.

### Fixed

- **Admin data no longer goes to the wrong players.** A dungeon controller's admin data went to every
  online player, a raid controller's to every op. Now only ops with that controller's admin screen
  open get it, and it is built once, only when someone is looking.
- **Admin screens know their controller's dimension.** Two controllers at the same position in
  different dimensions could overwrite each other's open admin screen, and an admin edit went to the
  block at that position in the editor's own dimension.
- **Admin screens close when they should, and only then.** A dungeon or raid admin screen opened from
  9 or 10 blocks away (`/arenasld admin` reaches 10) closed at once; the reach is now 16 blocks, and
  there is no limit when it was opened remotely. A screen now also closes when its controller is
  broken or the player is deopped.
- **Arena admin and Arena Spawner edits are op-only**, as every other editor's are; creative mode
  alone no longer saves them. The Arena Spawner screen opens only for ops too; anyone else is told
  they lack permission.
- **A dungeon or raid run can no longer end twice.** A second win or loss on the same run (a run
  listener ending it again, say) could pay out or report again, or overwrite a win.
- **A finished dungeon run no longer pulls back players who moved on.** A player who had left a run
  and joined another dungeon run could be unregistered from the new one, lose its busy flag and team,
  or be teleported home when the old run finished.
- Renaming a dungeon now sends a block update, as raids and arenas do, and renaming any controller
  updates its open lobby and admin screens.
- **A raid instance unlinked during its run is now unlinked when that run ends.** It used to be
  marked PENDING REMOVAL forever and kept taking runs. Marks left over from earlier versions on
  instances that aren't running are dropped.
- An admin edit that arrives after its admin screen closed (its controller was broken, say) is
  ignored instead of landing on a controller at the same position in the editor's own dimension.

### Load

- The dungeon admin screen's loot table list is read once and kept until the next `/reload`, instead
  of being listed for every update.
- Apply on a raid admin screen's General tab sends it one update instead of seven.

## 4.8.0

- **Bosses that summon minions.** Mobs a run mob spawns by itself are now its minions: a vanilla
  Evoker's Vexes, a Bosses of Mass Destruction lich's phantoms, your own bosses' adds. A minion:
  - joins its summoner's team and health and damage scaling;
  - drops no loot or experience;
  - never holds up a room, wave or raid;
  - vanishes when its summoner dies or is cleaned up.

  Before, they were strangers to the run: unscaled, dropping loot, and left behind in the instance
  for the next party. A minion is recognized in these cases:
  - it is spawned while the run mob acts: its tick, vanilla's damage code, a zombie's
    reinforcements, or a projectile it shot;
  - the run mob is its owner.

  A mob owned by someone else (a player's pet or summon), or converted during the boss's turn, is
  never adopted. Minions are removed in the same tick as their summoner, so run cleanup leaves none
  behind.
- **Nothing is spawned for a dying top summoner** (a slime's split, a boss's death summons): those
  mobs would vanish with it at once. A dying minion's spawns are still minions.
- New API: `ArenasApi.spawnAsMinions(summoner, spawning)` for minions spawned from delayed tasks.

## 4.7.0

### Copying instances

- **`/arenasld instance add <activity> <pos> [dimension]`** links a pasted copy of an instance to the
  activity's controller from anywhere (what the Dungeon Tool does by clicking both blocks), then
  checks it. Copies are made with WorldEdit or Axiom: every link inside an instance is an offset
  from its own block, so a paste keeps them.
- **`/arenasld instance check <activity>`** and **`check at <pos> [dimension]`** report:
  - links that don't point at the right block;
  - Start/Final markers that aren't rooms, and a Start room with no way in;
  - an entrance that was never set;
  - entrances and respawn points inside a block;
  - an entrance in another dimension, since a copy keeps the same offset there. This is a warning
    for dungeons and an error for raids and arenas, whose fight is at the spawner.

  It also says which activity lists the instance, and lists errors first. Op level 2.

### Load

- **Raid and arena cooldowns no longer resend the controller every tick.** While an instance was
  cooling down (5 minutes by default), the whole controller (lobbies, runs, leaderboards, tier
  settings) went to every nearby player 20 times a second. Now only an instance coming free is sent;
  open arena lobby screens still count down once a second.
- **Phase Blocks no longer tick.** Every door block had a ticker on the server and the client that
  did nothing. The few legacy raid doors made by the old Linker (main blocks that close while a linked
  raid runs) keep working and are the only ones still checked.
- The dungeon controller marks itself changed once per tick during cooldowns, not once per instance.

### Chunk loading

- **Controllers come back after a clean restart.** A controller let go of its force-loaded chunk
  whenever the chunk unloaded, and a clean server stop unloads every chunk, so after a restart
  controllers (and the runs saved in them) stayed unloaded until someone came near. A player who
  reconnected inside a dungeon could be stuck there. Now only breaking the controller lets go of
  its chunk (unless another controller shares it), and every known controller is loaded at server
  start, which also repairs worlds already affected.
- **Dungeon runs hold their chunks with their own tickets** instead of force-loading them. One run
  ending no longer unloads chunks another run, a controller or an admin `/forceload` still needs.
  Editing rooms or breaking the boss spawner mid-run no longer leaves chunks force-loaded for good.
  The tickets are not saved; a run restored after a restart takes them again. A run started before
  this version lets go of its old force-loads once when it ends.
- `/arenasld activity forget` also lets go of the chunk of a controller that is gone without its
  block being broken; stale index entries found at server start are released the same way.
- Arenas_LD no longer calls `setChunkForced` when nothing would change. Such a call resets the saved
  data's dirty flag and could drop another unsaved force-load change.

## 4.6.2

- **Arena run mates are allies.** A mob arena run now puts its players on their own no-friendly-fire
  team (`ald_a_*`), like dungeon and raid runs, so lobby mates who aren't partied or guilded can't AOE
  or sweep each other where PvP is on. Mobs keep their own team.
- **Players stay off the mob teams.** A player found on `arenas_ld` or `arenas_dungeon` (which makes
  every run mob their ally) is taken off it at login, and a run never gives it back as their prior
  team. Arenas_LD itself never puts players there; this cleans up hand-made or leftover memberships.
- The three run types share one run-team helper.

## 4.6.1

- Reward loot tables (dungeon and raid completion, room rewards, arena wave rows) now roll with the
  player's luck, so luck-weighted entries and quality work. Offline winners roll without luck.

## 4.6.0

Arenas_LD is standalone again: nothing hub-specific is stored in it. Hubs keep their own per-activity
settings keyed by the activity id (Eden_LD does, in its Moderation window).

### Breaking API change

- `ArenasApi.Difficulty(String id, int requiredLevel)` is now `Difficulty(String id)`.
- `ArenasApi.Activity` lost its `requiredLevel` and `cardArt` components:
  `Activity(ResourceLocation id, ActivityType type, Component name, List<Difficulty> difficulties)`.
- The activities listener now fires on id, name or enabled-difficulty changes only.

Callers that only use `id()`, `type()`, `name()`, `difficulties()` and `Difficulty.id()` work with both
4.5.0 and 4.6.0.

### Removed

- The admin screens' **card art** field, the **required level** field on each difficulty tab and the
  arena's **required level** field. Saves from 4.5.0 still load; the old values are ignored and no
  longer written (controller data and `arenas_ld_activities.dat`).

Kept: stable ids, the arena name, `/arenasld activity …`, remote lobby screens, the entry gate with its
dimmed difficulties (the reason comes from whichever mod registered the gate), and run events.

### Fixed

- Leaving an arena now wipes status effects, as leaving a dungeon does, so skill buffs and potions no
  longer stick after a run. Players who were offline when it ended get the same on their next login.
- A copied controller (structure block, schematic) no longer drags the original's instances, lobbies
  and in-progress runs along (a copied run could tick as a second copy of the original's). The copy
  gets its own id, keeps its settings and starts empty.

## 4.5.0

### Activities API (for hub mods such as Eden_LD)

- **Stable activity ids.** Every Dungeon, Raid and Arena Controller has a unique id
  (`arenas_ld:crypt`), set on its admin screen and checked for uniqueness. Controllers from older
  saves get a generated one on their first tick, with a warning in the log.
- **Hub fields on the admin screens**: a card art id next to the id, and a required level on each
  difficulty tab (one for the whole arena). Arenas_LD stores and reports them; it never checks levels.
- **Arenas have a name** now, set on their admin screen.
- **`net.ledok.arenas_ld.api.ArenasApi`**: list the activities (id, type, name, enabled difficulties
  with required levels, card art) with change listeners; open an activity's lobby screen for a player
  from anywhere; register entry gates; listen to finished runs (activity, difficulty, outcome,
  duration, wave, players). See [API.md](API.md).
- **Entry gate everywhere a player gets in**: opening a lobby screen, creating a lobby, changing its
  difficulty, joining / requesting / accepting invites and join requests, and starting a run — where
  every online member must pass and the party is told who can't and why. Arena queue launches
  re-check the party too.
- **Lobby screens show the locks**: on the dungeon and raid lobby screens a difficulty the gate
  refuses is dimmed with the reason under it and can't be picked, and lobbies and invites at such a
  difficulty show the reason instead of Join / Request / Accept.
- **Lobby screens open from anywhere**: a hub (or `/arenasld activity open`, `/arenasld lobby open`,
  the chat **[Open]** button) opens the lobby screen at any distance and in any dimension, and it
  stays open. The arena lobby screen now gets its data from the server instead of the client-side
  block, so it works when the controller is far away.
- New op commands: `/arenasld activity list`, `/arenasld activity open <id> [players]`,
  `/arenasld activity forget <id>`. The index is saved in `<world>/data/arenas_ld_activities.dat`.
- Lobby screen updates now go only to the players who have that lobby screen open.

### Also in this release

- **NeoForge no longer needs Forgified Fabric API.** Arenas_LD talks to each loader through its own
  small platform layer. NeoForge 21.1.249 or newer, and the FFAPI-free BusyLib build, are required.
- LuckPerms reward perks are snapshotted at run start, so winners who are offline at the end still
  get their extra rolls and multipliers.
- The loot popup merges identical stacks into one card with a count and wraps onto centered rows when
  the cards don't fit the screen width.

Older versions: see the git history.
