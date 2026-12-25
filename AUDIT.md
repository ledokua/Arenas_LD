# Arenas_LD audit (2026-12-19)

Read-only audit; no source code was changed. Target: what live runs.
- **Server:** `arenas_ld-fabric-4.60.3.jar` = branch `1.21.1` @ `cfee715`.
- **Client:** the live pack ships `arenas_ld-fabric-4.58.0.jar` (the 12-05 build, sha256 24567f8c…).

Paths are relative to `common/src/main/java/net/ledok/arenas_ld/`. Line numbers are 4.60.3 unless marked (≈) from the
4.59.0 snapshot (`dc1029a`) the review started on.

## Scope

- **Platform:** Minecraft 1.21.1. Multiloader: `common/` + `fabric/` (fabric-loom, Fabric API 0.115.6) + `neoforge/`
  (ModDevGradle, 21.1.249).
- **Dependencies:**
  - Required: VectorLib ≥0.7.2 (UI) and BusyLib (busy locks).
  - Optional, via reflection or guarded compat: Economy_LD (currency, inbox), LuckPerms (perks), Puffish Skills (XP),
    Spell Engine / Expansion (stats), Eden_LD (rentals, invite filter, click prompts).
- **What the mod does:** instanced PvE built from copy-pasted structures.
  - **Dungeons:** rooms with spawners and phase-block doors, linear or branching (door graph), or JSON dungeon files.
  - **Raids:** one boss with tracking across chunk unloads and split bosses; JSON raid files are optional.
  - **Wave arenas.**
  - **Shared:** lobbies, invites, queue, start countdown, difficulty tiers, hardcore, run modifiers; completion, room
    and wave rewards; leaderboards; run stats with event logs; Dungeon Tool and builder screens; admin screens and
    commands; ArenasApi for other mods.

**Counts:** 0 Critical · 3 High · 17 Medium · 22 Low.

**Status:** H1–H3 fixed in 4.60.4; M1–M10 and M12–M17 fixed in 4.61.0 (2026-12-20); M11 fixed in 4.63.4
(5 minutes). Lows: L1–L22 fixed, partly fixed or decided (see each).

---

## Critical

None. Live runs 4.60.3, which has the 12-06 `RunRoom.getBlockPos` crash fix. Note that the pack's 4.58.0 client jar
still has that bug, but it only matters in singleplayer or LAN worlds that run dungeons on it.

## High

### H1. Arena wave rewards, heals and gear repair keep going to players who left the run
- **Where:** `arena/run/ArenaRunLifecycle.java:1311` (`onlineParticipants`), used by `distributeWaveLoot` (:658, list at
  :670) and `applyWaveCompletionBonus` (:739).
- **Problem:** it adds every online UUID in `run.participants()` with no status check. Players who `/exit`, are knocked
  out in hardcore, or reconnect after their grace expired stay in the map as REMOVED. The end-of-run payout correctly
  uses `lootEligibleUuids()`; dungeons and raids don't have this bug.
- **Impact:** a player can leave right after the start and still collect every wave's per-player loot rows
  (`arena_player_row_rolls`), the wave heal and the armor and held-item repair, from anywhere. Leaving clears their
  busy state, so they can farm another activity at the same time. Loot leaks into the economy.
- **Fix:** skip REMOVED participants in `onlineParticipants`, or use a separate reward list.

### H2. Any exception in a run's tick crashes the server, and the saved run repeats it after restart
- **Where:**
  - `dungeon/blockentity/DungeonControllerBlockEntity.java:1686` calls `DungeonRunLifecycle.tick` with no try/catch.
  - Raid and arena controller ticks are the same.
- **Problem:** vanilla turns a ticker exception into a "Ticking block entity" crash. The run tick reaches third-party
  code: loot tables, reward commands, Puffish Skills, RunEvents listeners, rentals, and the lock-in and respawn
  teleports. The run state is saved, and `grantRoomReward` runs before the room is marked cleared, so after a restart
  the same step throws again.
- **Impact:** a crash loop. This is exactly what happened on 12-06: the `getBlockPos` AbstractMethodError looped until
  a jar swap.
- **Fix:**
  - Wrap each run's tick in try/catch with logging.
  - After N consecutive failures, force-end the run, sending players home with refunds or standard rewards.
  - Mark a room rewarded before paying it.

### H3. Raid and arena players lose their busy mark after a server restart
- **Where:**
  - Raids: `raid/run/RaidRunLifecycle.java:1114` (`handlePlayerReconnect`).
  - Arenas: `arena/run/ArenaRunLifecycle.java:1147` (`handlePlayerReconnect`).
  - Compare: `dungeon/run/DungeonRunLifecycle.java:1902` puts the mark back.
- **Problem:** BusyLib keeps busy flags only in memory. Raids and arenas set them only at launch, so after a restart a
  player in a restored run shows as free.
- **Impact:** other busy-aware systems (Duels challenges and tournaments, lobby start checks, Eden) can pull them into
  another activity mid-fight. That breaks both activities, and rentals and return points can conflict.
- **Fix:** call `setBusy(uuid, BUSY_REASON)` in both reconnect handlers for non-REMOVED participants, as dungeons do.

## Medium

### M1. Dungeon/raid file commands can write a `.json` file outside the config folder (op level 2) — fixed in 4.61.0
- **Where:** `dungeon/file/ActivityFiles.java:165`:
  `configDir().resolve(id.getNamespace()).resolve(id.getPath() + ".json")`, reached from `dungeon new|export|edit`,
  `raid new|export|edit` and Dungeon Tool saves.
- **Problem:** ResourceLocation namespaces and paths may contain `.` and `/`, and the path is never normalized or
  checked against `configDir()`.
- **Impact:** an op-2 builder can overwrite any writable `*.json`, such as `ops.json`, `banned-players.json` or other
  mods' configs. Those then fail to load at the next start: bans are lifted or ops reset. That's an escalation from
  op-2 to op-3/4 effects.
- **Fix:**
  - Normalize the path and require `startsWith(configDir())`.
  - Reject `.` and `..` segments, or allow only `[a-z0-9_/-]`.
  - Make `new` refuse an existing file.

### M2. Dungeon invites aren't de-duplicated and accept any UUID — fixed in 4.61.0
- **Where:** `dungeon/blockentity/DungeonControllerBlockEntity.java:842` (`invitePlayer`).
- **Problem:** a repeat invite replaces the old one and returns true, which sends the invitee 2 chat lines every time.
  There is no check that the invitee is online. Raids and arenas refuse both cases.
- **Impact:** any lobby owner can flood a player's chat. Invites to random UUIDs persist for 30 s each, growing the
  saved block entity and the O(n) work per packet.
- **Fix:** require an online invitee, return false for a pending duplicate, and cap invites per lobby.

### M3. A room reset mid-run cages the party (branching dungeons) — fixed in 4.61.0
- **Where:** `dungeon/run/DungeonRunLifecycle.java:513` (ACTIVE branch).
- **Problem:** if the current room is idle (not activated and not cleared), nothing activates it again. The legacy
  path heals itself with `activateOrClearIfEmpty`. Trigger: the Room Controller Reset button during a run
  (`networking/SpawnerPacketHandlers.java:319`; live edits are allowed on purpose), or chunks saved at different
  moments before a crash.
- **Impact:** the doors stay closed until the dungeon timer runs out or staff force-end the run.
- **Fix:** in ACTIVE, call `activateOrAutoClear` when the room is idle. Re-apply door states from the run state on the
  first tick after a restore.

### M4. File dungeons identify rooms by a computed position, so a file change mid-run can break the run — fixed in 4.61.0
- **Where:** `dungeon/file/FileDungeon.java:46` (`standIn`: box middle, else first respawn/spawn/door, bumped up on
  collision), `dungeon/blockentity/DungeonBossSpawnerBlockEntity` (`fileDungeon()`), `dungeon/run/DungeonRunLifecycle.java`
  (lost-room path ≈471).
- **Problem:** `RoomProgress` saves room positions. The pinned FileDungeon doesn't survive a restart, and the entrance
  detection cache isn't invalidated when the file is rebuilt (`/reload`, Dungeon Tool save).
- **Impact:**
  - **Restart with an edited file while the party is in a room:** the room is "lost" and auto-cleared, but no doors
    open, and the real room is never ticked. If it was the final room, the run can't be won.
  - **Reload while exploring:** the lock-in never triggers.
- **Fix:**
  - Store room keys in `RoomProgress` for file runs.
  - Pin the file for the whole run.
  - Invalidate the detection cache when the FileDungeon instance changes.
  - Open the doors in `finishRoom(room == null)`.

### M5. After a restart, mobs outside the held chunks can be counted dead (potential) — fixed in 4.61.0
- **Where:** `util/RunChunkTickets.java:84` (`entitiesLoaded` checks the held chunks only), `dungeon/room/RoomState.java`
  (≈729 `refreshAliveMobs`).
- **Problem:** a mob that isn't found counts as dead once the held chunks are loaded. Mobs standing in the unheld ring
  around them may not be loaded yet right after a restart.
- **Impact:**
  - a room clears early
  - a KILL_BOSS clear, or a WIN that pays offline players
  - a PROTECT loss
  - the lost mobs stay in the world as persistent run mobs (see L1)
- **Fix:** hold every chunk a tracked mob can be in (the room boxes), or check entities on a radius. Defer
  finalize/reset until entities are loaded.

### M6. After a crash, players who don't come back keep a raid or arena alive — fixed in 4.61.0
- **Where:**
  - Raids: `raid/run/RaidRunLifecycle.java:1198` (`tickDisconnectedPlayers` only knows players with a disconnect record).
  - Arenas: `arena/run/ArenaRunLifecycle.java` (`recordUnrecordedDisconnects` runs only when nobody is online).
- **Problem:** a crash fires no disconnect events, so absent players stay ACTIVE with no grace timer.
- **Impact:**
  - **Raids:** `anyRemaining` stays true forever. An untimed raid never ends, holding the instance, the boss and its
    chunk tickets. On a win, the absent player is paid and listed on the board.
  - **Arenas:** a party wipe isn't detected while anyone is online.
- **Fix:** each tick, or on the first tick after load, mark any non-REMOVED offline participant without a disconnect
  record as disconnected now (dungeons already do this in `anyParticipantPresent`).

### M7. Raid leaderboard times include the close timer (and, since 4.60, the wait for START) — fixed in 4.61.0
- **Where:** `raid/run/RaidRunLifecycle.java:1045`: `elapsed = (gameTime − run.startTick()) / 20`, computed at
  finalize.
- **Impact:**
  - Every time is too slow by up to `closeTimerSeconds`.
  - Parties who click Exit rank better than those who wait.
  - START raids also count the time before the press.
  - Dungeons record the time at the win.
- **Fix:** save the win tick (and the boss-spawn tick for START raids) in `handleWin` and use those.

### M8. The raid leaderboard credits players who forfeited or were removed — fixed in 4.61.0
- **Where:** `raid/run/RaidRunLifecycle.java:1044` (`names = run.participants()…`) and the placement lines that follow.
- **Impact:** players who left mid-fight get a win entry and a "#N" line, though they get no rewards. Arenas and
  dungeons filter with `isEligibleForLoot`.
- **Fix:** filter with `isEligibleForLoot()`.

### M9. Arena wave mobs that wander off count as killed, and then persist — fixed in 4.61.0
- **Where:** `arena/run/ArenaRunLifecycle.java:290` (`pruneDeadMobs`); there is no leash.
- **Problem:** a mob that leaves the held area plus its loaded ring and is unloaded with its chunk counts as dead.
  The wave clears and pays.
- **Impact:** the mob stays on disk as a scaled, persistent run mob that nothing ever cleans up.
- **Fix:** pull back or discard run mobs outside the battle radius. Alternatively treat "not found" like the raid's
  missing-boss wait, using a last known position.

### M10. Players who leave an arena run stay in its running lobby — fixed in 4.61.0
- **Where:**
  - `arena/run/ArenaRunLifecycle.java` `exitAdapter` has no `leftForGood`; the raid one is at
    `raid/run/RaidRunLifecycle.java:983`.
  - `ArenaControllerBlockEntity` launch doesn't drop members who are offline.
- **Impact:** after a forfeit, a hardcore knock-out or an expired grace, the player can't create or join any lobby
  until that (possibly endless) arena ends.
- **Fix:** mirror the raid's `dropFromRunningLobby` for arenas.

### M11. Raids waiting for START have no time limit (4.60 only) — fixed in 4.63.4 (LeDok: 5 minutes; `raid_start_wait_seconds`)
- **Where:** `raid/run/RaidRunLifecycle.java:427` (`tickBeforeBoss`): no timer runs before the press.
- **Impact:** an idle party holds the raid instance, with its tickets and return points, indefinitely. Dungeons waiting
  for START keep their dungeon timer running.
- **Fix:** add a wait limit (for example `run_start_wait_seconds`) that ends the run as abandoned, or let the tier
  timer run during the wait.

### M12. The "Leave Queue" button makes the owner leave their party — fixed in 4.61.0
- **Where:** `screen/lobby/LobbyView.java:698`: the raid and arena queue banner button calls `this::leave`, and the
  server has no dequeue action.
- **Impact:** in a party of 2 or more, the owner is removed and the rest stay queued under a new owner. The label
  promises the opposite.
- **Fix:** add a real dequeue action, or relabel the button "Leave party" with a confirmation.

### M13. Every boss bar is hidden during runs, including arena bosses and the "Downed:" party bar — fixed in 4.61.0
- **Where:** `mixin/client/BossHealthOverlayMixin.java:20-22` cancels all boss bars while `RunTimerHud.isActive()`.
- **Problem:** the run HUD shows boss HP only for raids and dungeon room bosses; arenas send `NO_BOSS_HP`. The server's
  per-second "Downed: Bob 12 s" bar (`util/DownedSpectators.java`, `updatePartyBars`) never renders.
- **Impact:** arena boss waves show no HP at all, and the server builds the downed bar for nothing.
- **Fix:** hide only bars the HUD replaces (filter by the run boss's bar UUID, or hide only when the HUD has a boss
  row). Send arena boss HP. Keep or remove the party bar on purpose.

### M14. No network protocol version check — fixed in 4.61.0
- **Where:** NeoForge `neoforge/.../NeoForgeArenasWiring.java:91` uses `versioned("1")` and is never bumped; Fabric has
  no check.
- **Impact:** a client older than a codec change logs in fine, then gets kicked with "Network Protocol Error" mid-lobby
  or mid-run, with no "update your pack" message. This is a real risk with the live pack on 4.58.0 while the server is
  on 4.60.3: no codec differs today, but the next one will.
- **Fix:** send a protocol int (bumped per codec change) in the configuration phase and refuse cleanly. Bump the
  NeoForge version with it.

### M15. With a "to XP" run modifier, an offline winner loses both the loot and the XP — fixed in 4.61.0
- **Where:** `rewards/CompletionPayout.java` (classLevel −1 for offline winners keeps conversions; the offline branch
  pays only items and currency), `rewards/RewardPayout.java` (conversion), and the same in arena and room payouts.
- **Impact:** a winner who is disconnected (still inside the grace) when the boss dies gets nothing for the converted
  stat. The same happens for everyone without Puffish Skills.
- **Fix:** drop CONVERT modifiers when the player is offline or Puffish Skills is missing.

### M16. Economy_LD item delivery can destroy items silently — fixed in 4.61.0
- **Where:** `util/EconomyCompat.java:76` (`isAvailable` checks only the currency methods), `:202` (`deliverItem`
  returns silently when the method or instance is missing; returned futures aren't watched); `util/RunPlayerSafety`
  (≈61, zeroes the stack first); `util/RewardDelivery` (offline loot).
- **Impact:** with an Economy_LD build that lacks `deliverItem`, or a failing database, inbox-bound items and loot are
  gone. The player is still told "sent to inbox". 4.60.3 watches only the new logged give.
- **Fix:** check `DELIVER_ITEM` and the instance, make `deliverItem` return a success flag, drop the stack at the
  player's feet on failure, and watch every returned future.

### M17. The run-record cache holds full event logs for 64 runs — fixed in 4.61.0
- **Where:** `stats/RunRecords.java:52` (`RECENT_MAX = 64`), `RECENT.put` in `finish`; each record carries every
  player's event list (cap 5000 per player).
- **Cost:** about 40 MB on a normal mix, up to about 0.2–0.4 GB worst case, held for good. That goes against the
  lightweight-RAM rule.
- **Fix:** cap the cache by total events, or keep events only for the last few records; read older ones from disk
  (`open()` already does).

## Low

**Dungeons**
- **L1. Run mobs that lose tracking persist forever.** — fixed in 4.62.0 (stray sweep of earlier runs' mobs in the held chunks; runs without stats put no key on mobs, so those aren't swept) Dungeons have no stray sweep, unlike raids. Sources: M5, a room
  unlinked or a spawner broken mid-run, a dropped file-room key. Fix: at run start, sweep the instance's chunks for
  unowned run-tagged mobs.
- **L2. A lost current room cages the party.** — fixed in 4.61.0 (M4: remembered doors open); runs saved before 4.61.0 have no remembered doors (logged) `finishRoom` with `room == null` opens no doors, though the comment
  promises the party isn't caged. Fix: open the doors from the door graph.
- **L3. A legacy run with a missing current room stalls.** — fixed in 4.62.0 (counts as cleared without room reward; LeDok 2026-12-24: a lost *last* room stays a win, with an error in the log since 4.63.4) `if (room == null) return;` also skips downed respawns and
  disconnect expiry until the timer ends.
- **L4. Dungeon START button leftovers (4.59+):** — fixed in 4.62.0 (dungeon + raid: chat-sent per run, prompt hidden on run end, /exit and grace expiry, `pressStart` checks the phase)
  - `START_CHAT_SENT` (`dungeon/run/DungeonRunLifecycle.java:538`) is only cleared on a press: a later run on the same
    instance gets no chat line.
  - The prompt isn't hidden when the run ends, or on `/exit` or disconnect while waiting.
  - `pressStart` doesn't check the run phase. The raid twin has the same map.
- **L5. A door-registration glow sticks after a disconnect.** — fixed in 4.62.0 The glow (infinite duration) set while waiting at a door
  is cleared while the player is offline, which does nothing, and is never cleared after reconnect.
- **L6. A run can flip between linear and branching mid-run.** — fixed in 4.62.0 (mode saved at start) The mode is re-read every tick from the live start and
  final markers. Fix: snapshot the mode at run start.
- **L7. Players can still be downed after a loss.** — fixed in 4.62.0 (current room's mobs removed on a loss; a lethal hit on an ended run heals instead of downing) The current room's mobs keep fighting during the close timer, and
  players can be downed then.
- **L8. Start ordering and save gaps:** — start ordering and `ownerName` fixed in 4.62.0 (dungeons); all-or-nothing State decoding not worth fixing (`BrokenSave` keeps the tag by design; lists stay strict so nothing is silently lost)
  - Participants are registered and marked busy before `controller.startRun`, so a throw in between orphans them.
  - The controller State decodes all-or-nothing.
  - `ownerName` isn't saved.

**Raids and arenas**
- **L9. A raid spawner broken mid-run leaves free spectators.** — fixed in 4.62.0 (the raid ends as LOSS_FORCED) Downed players are cleared but never respawned, so they
  stay free spectators. Fix: end the raid as arenas do.
- **L10. Arena discards of dying split slimes leave parts behind.** — fixed in 4.62.0 Dying split slimes are discarded without an
  `isAlive` check, so their parts spawn and stay as untracked persistent run mobs. The raid checks it.
- **L11. Players can be downed during CLOSING.** — fixed in 4.62.0 (raid + arena: stood up at the respawn point with full health, not downed) A lethal hit or a reconnect in CLOSING makes a player a downed
  spectator with a countdown that never runs.
- **L12. The shared raid respawn wave can be missed.** — fixed in 4.62.0 (fires when a respawn time passed since the last check) It fires on an exact tick, and `tickRunning` returns early
  during a split boss's death and after a part takes over. Downed players then wait one more full wave.
- **L13. A split boss whose new current part is gone can count as a loss.** — second half fixed in 4.62.0 (dying parts discarded without a split at raid end); first half not worth fixing (telling "gone" from "unloaded" needs per-part positions + chunk tickets saved with the run; rare, and the failure is a loss, never extra rewards) When the taking-over part isn't loaded
  and is really gone, the run can decide LOSS after 100 ticks although every real part is dead. A part that is dying
  when the raid ends splits afterwards with no owner.
- **L14. An instance stuck RUNNING with no run is never freed.** — fixed in 4.62.0 (raid + arena reconcile once a second) Only an exception between reserving the instance and
  storing the run causes it. Fix: reconcile each tick.
- **L15. The arena end payout counts the failed wave.** — fixed in 4.62.0 (wipe/timeout pays cleared waves; LeDok 2026-12-24: no, a staff end or missing spawner mid-wave keeps paying the wave reached) It uses `currentWave()`, so a wipe on wave N pays N waves.

**Rewards and economy**
- **L16. Room-clear XP skips the XP level window.** — fixed in 4.62.0 `grantRoomReward` (`dungeon/run/DungeonRunLifecycle.java:1533`)
  doesn't apply the window or the conversion rule that completions use.
- **L17. A crash after a payout can pay twice.** — partly fixed in 4.62.0 (controller chunk + players saved at run end, pending commands saved at once); room-clear/wave rewards still reach disk within ~10 s, and PlayerStatsStore isn't force-saved Economy_LD writes at once; the run is saved only at the next chunk
  save. `PendingRewardCommandsStore.take()` isn't saved at once either. Fix: save before paying, or pay from a saved
  to-pay list.
- **L18. Loot rolls use the player's live luck.** — no change (LeDok 2026-12-24: luck counts, as passed on purpose in 4.6.1) `util/RewardDelivery.java:80` uses `withLuck(player.getLuck())`, so
  Luck potions and gear count. Fix: roll with luck 0, or blacklist `minecraft:luck`.
- **L19. Wither and Ender Dragon can break the "unbreakable" blocks.** — fixed in 4.62.0 (`#wither_immune`/`#dragon_immune`; currency and XP capped at 1,000,000,000 per payout; LuckPerms bonuses clamped to −100%…+1000%) They aren't in `#wither_immune` or
  `#dragon_immune`, so a broken room controller auto-clears the room or wins the run. Extreme multipliers can also
  overflow XP (int) or saturate currency, and the LuckPerms `*_bonus` values aren't clamped.

**Client and UX (4.58.0 pack client)**
- **L20. Raw text keys.** — fixed in 4.62.0 (missing keys added, uk title translated; START texts sent with server-side fallbacks)
  - Missing from both lang files: `message.arenas_ld.cannot_leave_running`,
    `message.arenas_ld.invite_expired_or_not_found`, `gui.arenas_ld.boss_spawner`.
  - Untranslated in `uk_ua`: `container.arenas_ld.raid_controller` (the raid lobby title).
  - Keys added in 4.59/4.60 without a fallback show raw on the pack's 4.58.0 client: the START texts
    (`prompt.arenas_ld.start.*`, `hud.arenas_ld.dungeon.press_start`, `message.arenas_ld.*.start_*`). This only
    matters where a file dungeon or raid uses the START button.
- **L21. Client polish.** — fixed in 4.62.0 except: the end screen is not a bug (dead path since 4.36.1); the Rewards tab items and the per-frame HUD work are not worth fixing (record format + payload change and more RAM; microseconds)
  - The dungeon lobby sends every viewer the full tier configs, reward commands included.
  - Shift-scroll with the Dungeon Tool changes its mode even with a screen open (`mixin/client/MouseHandlerMixin`).
  - The loot popup drops entries past 32 with no "+N" marker.
  - The run-details end screen opens late or over a live view.
  - The kick ✕ has no confirmation.
  - The Rewards tab shows base items only, without names or enchantments.
  - A little per-frame work in the HUDs.
  - The dungeon/raid file view isn't cleared on disconnect, and decoding desyncs past 512 rooms.
  - Spawn telegraphs aren't keyed by dimension.

**Performance and lifecycle**
- **L22. Small leaks and costs:** — fixed in 4.62.0 except the heal-label stack walk (not worth fixing: bounded at 24 frames, run players only); refused lobby actions still re-broadcast but are rate-limited (burst 20, then 10/s)
  - Controllers with a run are marked dirty every tick, so their chunk is serialized about every 10 s, including the
    event JSON (3–10 MB of garbage per active run).
  - Lobby packets always re-sync and re-broadcast, even when refused, and aren't rate-limited.
  - Dungeon Tool mode packets don't check builder rights (a forged tool would get the layout).
  - `stats/RunStats.java:57` `PENDING` holds entities and isn't cleared on server stop, and neither are `FightStats`'
    holder map or the `RaidLegacyDoors` scan. These matter in singleplayer only.
  - Spell Engine Expansion events reflect before the run check.
  - Heal labeling walks the stack for spell heals.
  - An off-thread `RunIndex` read can drop entries (only if an API caller breaks the server-thread rule).
  - A null `rental_*` config value breaks the startup config check.
  - `deliverCurrencyByName` is dead code with a blocking profile lookup.

---

## Design notes (not counted as findings)

- **AFK and alt members get full rewards.** AFK or alt party members get the full completion reward, and alts count
  toward the party-size factor. Only table pools can require contribution. Consider an optional minimum contribution
  for base rewards.
- **The LC cap applies per payout.** It caps each payout, so a dungeon with N room rewards can pay up to N × cap plus
  the completion. The live config sets the cap to 0, per MCP eden's 12-12 folder.

## Coverage and limitations

**Reviewed:**
- `networking/`, `packet/` (both directions), screen handlers, Dungeon Tool, admin screens and commands, `BuilderAccess`
- `rewards/`, the reward and economy utilities, all payout call sites
- the dungeon, raid and arena lifecycles and controllers (run, lobby, queue, instance, save and load parts), dungeon
  and raid files
- `util/`, `stats/`, `activity/`, all 31 mixins, platform and loader glue, config
- the client HUDs, lobby, run-details and admin flows, and lang parity (2132 keys each)

**How:**
- 6 independent read-only reviews on the 4.59.0 snapshot.
- The 4.59→4.60.3 diff (raid START, raid file team, LC cap and payout log, getBlockPos fix) was reviewed separately.
- Every Critical/High finding and most Medium ones were re-checked against 4.60.3 by hand: H1–H3, M1–M3, M7, M8,
  M11, M12.
- Vanilla behavior was checked against the 1.21.1 bytecode where it matters (chunk save cooldown, off-thread
  `getBlockEntity`, `Slime.remove`).

**Not covered:**
- The per-screen layout code of the admin screens; `BulkEdit`/`SetupPaste` internals.
- Eden's invite filter and rental guards (only checked where findings depend on them); Economy_LD internals beyond
  `give`, `deliverItem` and the mail batcher.

**Not done:**
- No game tests or in-game runs; findings come from reading code.
- Findings marked potential depend on runtime timing (chunk and entity load order) and weren't reproduced.
