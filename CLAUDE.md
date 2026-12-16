# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A PWA for logging a dog's insulin, food, meds and walks, with optional two-way
sync to a Google Sheet backed by an Apps Script web app. No build step, no
`package.json`, no dependencies — `zuse-care-log.html` is one self-contained file,
and the tests use only Node's stdlib `assert`.

## Where it lives (2026-12-08)

The working copy is on h: `/mnt/storage/repos/zuse-care-log` (GitHub `Horila/zuse-care-log`). Build, sign and
install the Android app from h (`android/README.md`); the signing key is in `/mnt/storage/secrets/zuse-care-log/`.
Nothing needs the laptop any more. Never put secrets in this repo: it is public via GitHub Pages.

## Commands

```
node test-logic.js    # pure logic lifted out of zuse-care-log.html (316 checks)
node test-sync.js     # the Apps Script backend under stubbed Google services (250 checks)
```

There is no single-test flag. Both files are flat scripts — comment out blocks
or add a temporary `process.exit()` to narrow a run.

The working tree is LF but `core.autocrlf=true`, so anything that makes git
rewrite files (`git stash` + `pop`, a checkout) leaves them CRLF and
`test-sync.js` dies at its "paste file keeps its instruction header" check, which
looks for `' */\n\n'`. Don't stash here; if it happens, `sed -i 's/\r$//'` the
modified files back to LF.

## Editing the file is not shipping it

The user does not open this folder. They run the installed PWA, served by GitHub
Pages from `origin/master`. A change is invisible to them until it is committed
**and pushed**; a saved working tree reaches nobody. Assume this whenever they
report "I can't see the change" — check `git status` and `git log origin/master`
before looking for a bug.

Even after a push there is a second delay: `sw.js` is stale-while-revalidate, so
the first open renders the cached shell and fetches the new one behind it. The
change appears on the *next* open. Bump `CACHE` in `sw.js` when shipping anything
in the app shell, and tell the user to open it twice.

## The tests read the real source, and the formatting is load-bearing

`test-logic.js` does not import anything. It reads `zuse-care-log.html`, takes
the one `<script>` block, and pulls named functions out of it by finding
`\nfunction NAME(` and brace-matching, and consts by `^const NAME=.*$`.
Consequences when editing the app:

- Tested functions must stay at column 0 and keep their names.
- Tested consts must stay on one line with no space before `=`.
- One `<script>` block only.
- A tested function that starts referencing a new const needs that const added
  to the `code` array in `test-logic.js`, or **every** check dies with
  "X is not defined" — a harness failure, not a logic one.
- The stub `T` near the top of `test-logic.js` is not the real table. A new type
  must be added there too, or tests touching it pass vacuously.

Reformatting or prettifying the app breaks the tests with "function not found in
source", not a logic failure. The compact style is deliberate.

`test-sync.js` does the same to `zuse-sync-code.gs.txt`, evaluating it under a
frozen clock and fake `SpreadsheetApp`/`MailApp`/`CalendarApp`/`UrlFetchApp`.

## The three .gs.txt files

- `zuse-sync-code.gs.txt` — the whole backend, with `SECRET` as a placeholder.
- `zuse-sync-REPLACE-from-doPost.gs.txt` — identical from `function doPost(e) {`
  (line 35) to the end; its first 34 lines are paste instructions instead of the
  header, `SECRET` and `doGet`. It exists so the user can paste over the bottom
  of their script without touching their own secret.
- `PASTE-INTO-APPS-SCRIPT.gs.txt` — gitignored, a personalised copy with real
  credentials in it. Not source. Do not edit, diff or commit it.

**Any backend change must be applied to both committed files.** Regenerate the
REPLACE file rather than hand-editing it twice:

```
head -34 zuse-sync-REPLACE-from-doPost.gs.txt > /tmp/h
sed -n '/^function doPost(e) {/,$p' zuse-sync-code.gs.txt > /tmp/b
cat /tmp/h /tmp/b > zuse-sync-REPLACE-from-doPost.gs.txt
```

`test-sync.js` exercises `zuse-sync-code.gs.txt` for behaviour, and separately
asserts the REPLACE file is byte-identical from `function doPost(e) {` onward and
carries no `SECRET` line — so drift fails the suite rather than shipping quietly.

Note for the user when handing them a backend change: `ALERT_EMAIL` sits *below*
the cut line, so pasting the REPLACE file blanks it. `checkStock()` opens with
`if (!ALERT_EMAIL) return 0;` — they get zero alerts, silently, with no error.
This silences the vet-reorder email too, not just the self-reminder and the
calendar event — it's one on/off switch for everything `checkStock` does. Tell
them to copy the address out first and put it back before saving.

## Constants that must move together

A mismatch is silent in use (the app says one thing, the morning email another), so
the last block of `test-logic.js` reads both files and fails when a pair drifts. It
lifts the real `T`, not the stub, to turn the app's type ids into display names.

| App (`zuse-care-log.html`) | Script (`zuse-sync-code.gs.txt`) | Keyed by |
|---|---|---|
| `TYPE_ALIASES` | `KNOWN_TYPES` (`dose change` also in `NOT_A_TOTAL`) | sheet type text |
| `LOW_LEFT` | `STOCK_LOW_LEFT` | display name (`Insulin`) |
| `PER_SHOT` | `STOCK_PER_ROW` | display name (`Syringes`) |
| `LOW_DAYS` | `STOCK_LOW_DAYS` | — |
| `VET_REORDER` (array of type ids) | `VET_REORDER` (object of qty/subjectLabel/phrase) | display name (`Prednisolone`, `Syringes`) |
| `FIXED_RATE` | `STOCK_FIXED_RATE` | display name (`Insulin`, `Prednisolone`, `Syringes`, `Paracetamol`, `Samylin`, `Canned Food`) |

The script side keys off the display name because that is what `pushStock` writes
into the Stock tab's ITEM column, and what `canonType_` normalises sheet rows to.

`FIXED_RATE`/`STOCK_FIXED_RATE` override the days-left calculation for six items
Zuse takes on a fixed routine (Samylin 2/day, Prednisolone 0.5/day, Insulin 17
units/day, Syringes 2/day, Paracetamol 1/day, Canned Food 4/day), on both the app
and the backend, so a missed log entry never reads as a changed burn rate. Every
other stockable item still derives its rate from real logged usage.

`LOW_DAYS_OVERRIDE` (app-only) widens the "running out" warning window per type
(Prednisolone and Syringes show at 15 days instead of 7) so it fires ahead of the
script's own `VET_REORDER_DAYS` (10) vet-reorder email — no script-side mirror
needed, since it only changes what the app displays, not what gets emailed.

## Apps Script constraints

- No `CalendarApp` call may appear on a `doPost` path. Calendar scope is granted
  by hand-running `installStockAlerts` from the editor; if it were requested on
  the sync path, an ungranted or withdrawn scope would break daily syncing.
- Editing the script requires Deploy → Manage deployments → pencil → Version:
  **New version**. "New deployment" makes a second web app on a new URL. Skipping
  the redeploy makes new actions answer `unknown action`; `syncErr` in the app
  rewrites that one error into these instructions. Only code the daily trigger
  alone runs (`checkStock`, `stockForecast_`, the email and calendar helpers)
  needs just a save — the trigger runs saved head code. Anything on a `doPost` or
  `doGet` path, including `writeStockTab_` and `readStockTab_`, runs from the
  *deployed* version and needs the redeploy even when no action is added. Skip it
  and nothing errors: the old code keeps writing the old columns, silently.
- `doPost` actions: `append`, `stock`, `skipVetOrder`, `fix`. `doGet`: `list`.
- The missed-shot trigger runs every 30 minutes (`GRACE_MIN` is 30, so a faster one
  only ever decides to do nothing). `installReminders` also deletes a leftover
  `sendMonthlyReport` trigger: the Gemini monthly report was removed on 2026-11-13,
  and an orphaned trigger would fail on the 1st of every month.
  `doGet` is a one-liner calling `handleGet_`, which lives below the REPLACE cut
  line; a script from before that needs its `doGet` swapped by hand once, or
  `list` never returns `tomb` (nothing errors, deletes just never spread).

## Sync protocol

Dedupe key is `date|time|typeName`, computed identically on both sides. The
sheet stores DD/MM/YYYY and 12-hour times; the app stores ISO dates and 24-hour
times, so `isoFromDmy`/`dmyFromIso` and `to24h`/`fmt12` sit on every boundary.

A sheet row whose type the app doesn't recognise is pulled in as a `note` with
`srcType` set to the original text — that keeps its key matching the sheet, so
it isn't re-pulled on every sync.

Deletes and edits: `removeEntry`/`saveEntry` record the old key in `cfg.tomb`
(lowercased `tombKey` → entry date, pruned after 31 days) so the pull skips it,
and queue a sheet triple (`tripleOf`) in `cfg.fixQ` — `del` for a delete or a
key-changing edit, `upd` for a same-key qty/note edit. The next sync sends the
queue as `fix`; the script clears that row's TYPE/QTY/NOTES (never the row, so
carry-forward dates hold) and keeps a `tomb:` Script Property that `list`
returns as `tomb` (keyed on the lowercased type text the app sent, not
`canonType_`, so a `srcType` note still matches), which `applyTombs` uses to
drop the entry on other phones. A `srcType` note never sends `upd`: its qty sits
inside the composed note.
Re-logging a key lifts its tombstone (`revive`). An old deployment answering
`unknown action` keeps the queue. Ceiling: two same-type entries in one minute
share a key.

Who logged it: `cfg.carer` (per device, kept across a backup restore) becomes
`e.by` on new entries, and `sheetNote` appends it to the pushed NOTES as
`note · NAME` — one helper for both the `append` rows and `fixQ.upd`, so they
agree. `carerOf` reads it back for the double-dose guard.

## Quick log tiles and the chicken grams sheet

- `cfg.quick` (per dog, set from the ✎ Edit sheet by the Quick log heading) is the
  ordered list of tile ids; missing means the defaults (`QUICK`, or `REGGIE_QUICK`).
  `tileId` is the item key, plus the fixed qty for Reggie's pair tiles
  (`c_toilet:💩`). `quickTiles` (tested) drops gone, hidden and stock-only items.
  `renderAllTypes` also redraws the grid, so item edits and restores reach it.
- `chickenQty()` returns a Promise from `#gramsSheet` (empty box, focused inside the
  tap so the number keyboard comes up; Enter or "Log it"; `closeSheet` resolves
  null). Never put a `confirm()` before it on a tap path: the confirm uses up the
  tap and the keyboard stays down. `runRoutine` asks for grams first, then the
  insulin guard, and reads `routineDone` after the wait.

## The type table `T`

`T` is the single registry of everything the app knows: display name, icon, CSS
colour var, unit, default quantity. Adding a key to it surfaces that type in four
pickers at once — the routine editor, the sheet-name matcher, the log sheet's
type `<select>`, and the all-types tile grid.

Types flagged `s:1` are **stock-only**: counted, never logged. All four pickers go
through `LOGGABLE()`, which filters them out. `syringe` is the only one today.
`LOGGABLE()` also drops `h:1` (a hidden custom item); `typeKeyFromSheetType`
does not, so a hidden item's sheet rows still pull in as itself.

### Custom items

The user adds their own types (Log tab "+ New item", Setup → Your items) into
`cfg.customTypes` (`{c_<slug>:{n,i,c,u,d,stk?,h?}}`), merged into `T` by
`mergeCustomTypes()` after `load()` and after a restore. `cleanType` gates both
the form and a backup (no `<>&"|`, colour from `COLOURS`, name needs an ASCII
letter/digit or `tombKey` collapses it); `nameClash` rejects a built-in name or
a `TYPE_ALIASES` key. They sync under `T[k].n` like any type.
- The name locks once an entry uses it (a rename changes every sync key).
- Delete only when unused (it also leaves routines and `cfg.stock`); otherwise
  it can only be hidden, so no entry is orphaned.
- `adoptSrcType` rewrites matching `srcType` notes to the item's exact spelling
  on save, or a case difference re-pulls and re-pushes those rows.
- `stk` adds it to the "+ Track stock for…" list (`STOCKABLE` plus `stk` keys).
  Ceiling: the script's `canonType_` only knows `KNOWN_TYPES`, so
  `stockForecast_` counts zero use for a custom item: its emails, calendar event
  and vet reorder only see a typed per-day figure.

## The stock model

Stock is a restock baseline, not a running counter: remaining = the amount you
entered, minus everything logged on or after that date. Edits, deletions and
sheet pulls all correct themselves, and no logging path has to know stock exists.

Two wrinkles worth knowing before touching it:

- **Derived usage.** `PER_SHOT` maps a stock item to another type whose *entry
  count* spends it — a syringe goes with every insulin shot regardless of units.
  `usedSince` and `dailyUse` both branch on it; so does `stockForecast_` on the
  script side, via `STOCK_PER_ROW`.
- **Two low rules.** `isLowStock` is the one predicate the warning card, the
  countdown card and `lowStock()` all share: a fixed amount left where `LOW_LEFT`
  names one (insulin, at 400 units — one bottle), days of supply otherwise.
  Because the amount rule can fire with no recent use, a low item can have
  `days === null`; the email and calendar paths on the script side must both
  survive that.
- **Stopping an item** (the ✕ on a Stock card) sets `cfg.stockOff[t]` to the day
  and syncs. The pull pulls the Stock tab *before* `pushStock` writes it, so without
  this the sheet's row recreated the item on every sync (Synulox, 2026-12-03).
  `stockStopped` skips a sheet row counting from that day or earlier; a newer restock
  elsewhere brings it back, and "+ Track stock for…" clears the stop. Ceiling: the
  stop is per phone. Another phone still tracking the item pushes the row back
  (and the script emails again) until it is stopped there too. Per-day 0 cannot
  silence an item: 0 means automatic, and `isLowStock` says out at `left<=0` anyway.
- **A third, separate email.** Prednisolone and Syringes also trigger a vet
  reorder email at `VET_REORDER_DAYS` (10) days of supply, entirely apart from
  `isLowStock`/`STOCK_LOW_DAYS` (7) — a `stock:` key gates the self-reminder,
  a `vetorder:` key gates the vet email, and cancelling one (`skipVetOrder`)
  never touches the other. `LOW_DAYS_OVERRIDE` just widens when the app's own
  "running out" UI calls these two items low (15 days), so the warning shows
  up before the vet email fires, not after.
- **The per-day box.** Each Stock card has a "units/day" box that stores
  `cfg.stock[t].perDay`. It beats `FIXED_RATE` and real usage in `stockLeft`
  (order: box, fixed routine, logged use); empty or non-positive means automatic.
  It is mirrored to the Stock tab's sixth column, `PER DAY` (blank = automatic),
  and `stockForecast_` reads it first, so the morning email, calendar event and
  vet reorder agree with the app. `readStockTab_` reads a missing or blank cell as
  0, because the daily trigger may meet a five-column tab from before the column
  existed. Shipping it needs the Apps Script redeploy (see above), or `PER DAY`
  never reaches the sheet and the app and the emails silently disagree.
  - Sync: an edit sets `pdDirty` and runs `syncNow()`, not a bare `pushStock` —
    a bare push would write this device's baseline over a newer restock made
    elsewhere, and the daily check could then email the vet on stale data.
    `mergeStockRow` lets a dirty local figure beat the sheet, so a failed push or
    a sync already in flight cannot revert it; `pushStock` clears the flag once
    the sheet acknowledges the same figure. Otherwise a non-blank sheet value
    wins and a blank one keeps the local value.
  - Ceiling: a blank cell cannot be told from an older app that never sent the
    column, so a *clear* does not spread. Another device still holding a figure
    pushes it back and the clear is undone; clear it on each device.
  - A restock keeps both `perDay` and `pdDirty` (the in-hand box's `onchange`
    copies them across).

Rates divide by a fixed window, never by "days that happen to have an entry" —
the latter reads a twice-weekly tablet as a daily one and halves the estimate.

## The Android app bridge (`window.ZuseNative`)

A native Android build (`android/`, written separately) injects `ZuseNative`;
`const NAT` is it or null, and every use is a no-op without it, so the PWA and
the TWA are unchanged. Contract: `version`, `setPlan(json)`, `notify(id,title,body)`,
`notifPermission`/`requestNotifPermission`, `exactAlarms`/`openExactAlarmSettings`,
`saveFile(name,mime,text)` (returns "" or an error), `share(text)`, `openExternal(url)`,
`startWalk(json)`/`stopWalk()`/`takeEntries()`/`walkTrack()` (APK 3.3+), `takeFor(pet)`/`setPlanFor(pet,json)`
(per dog, APK 3.4+; see "Second dog: Reggie"), `setSyncEvery(min)` (Setup box,
`cfg.bgSync`, 0 = off, floor 15) and `syncing(on)` (APK 3.0+, so feature-test them).
- `syncNow` wraps each sync in `syncing(true/false)`, which holds a short `dataSync`
  foreground service (`SyncKeep`) so closing the app mid-sync doesn't freeze it.
- Walks: `armWalkAutoEnd` hands the walk to `WalkService`, a location foreground
  service with an End walk button that auto-ends at home with the app closed (same
  rule as `shouldAutoEnd`, constants passed in). Finished walks queue natively;
  `takeNative()` drains them on load, on becoming visible, and when the service
  pokes a still-loaded page. Ceiling: with the app fully closed the walk reaches
  the log and the sheet only on the next open, with its true start and end.
- Walk routes (APK 3.3+): `startWalk` JSON carries `every` (seconds, `cfg.trackEvery`,
  default 10, 0 = off; Setup box shown only when `NAT.walkTrack` exists). `WalkService`
  keeps `{start,pts:[[lat,lon,ms],...]}` in prefs key `track`, reset only when `start`
  changes (every app open re-arms the walk), drops fixes worse than 35m (`TRACK_ACC`).
  `walkTrack()` returns the points; `endWalk` reads it **before** `stopWalk`, which
  clears it. A natively ended walk carries `track` in its queue entry. The page stores
  2+ points as a JSON Blob in `Media` under `trk_<uid>` and sets `e.trackId`;
  `sweepMedia`, `exportJSON` and restore all include it. Routes never go to the sheet,
  so other phones don't see them. The map (`openMap`/`drawRoute`) injects Leaflet 1.9.4
  from unpkg with SRI on first open and uses Esri satellite + label tiles; `sw.js`
  skips cross-origin requests, so none of it is cached and it needs a connection.
- Walk link (APK 3.6+): `zusecare://walk?pet=zuse|reggie` (VIEW, BROWSABLE) opens that dog's page and,
  once `window.zuseReady` and `PET` match, runs the page's own `startWalk('walk')` (or toasts "Walk already
  running"), polling every 500 ms for up to ~45 s (`walkLink`/`walkWhenReady` in `MainActivity`). Hearth's Walk
  button sends it (Hearth app 0.1.3+, package visibility via `<queries>`). Not run again on an activity
  recreated from saved state. Page globals it relies on: `zuseReady`, `PET`, `walkState`, `startWalk`,
  `kindName`, `toast`; keep them top-level.
- Night walk (APK 3.6+, Zuse only, Setup "Start the night walk by itself", `cfg.eveWalk`, default on): when the
  night round is logged on THIS phone (`runRoutine('pm')`, or `add()` of a `cfg.pm` item that completes the round),
  `maybeArmEve` calls `NAT.armEveWalk({lat,lon,leave:EVE_LEAVE_M,until:+EVE_WAIT_MS,walk:{...}})` once per night
  (`cfg.eveArmed` = the pm window start) and only in the pm window. `WalkService` then runs in wait mode (same
  location foreground service, started from the visible page, notification with "Not tonight", fixes every 15 s);
  a fix with accuracy <= 35 m that is more than 40 m past the pin turns it into a normal walk started on the
  minute, with `auto:true` (adds a "Not a walk" button; `begin` keeps `auto` across app-open re-arms). It queues
  `{t:'walkstart'}` (page adopts it as `walkState`) and, on Not a walk, `{t:'walkcancel'}` (page drops it). The
  wait ends at `until`, on Not tonight, on a hand-started walk (`begin` clears EVE) or on `stopWalk`. Not sticky:
  if Android kills the process while waiting, the wait is gone. Rows logged in Hearth or on another phone don't arm it.
- Hearth walk reports (2026-12-12, cache v34): `tellHearth(ended)` posts `{pet, walking, start, kind, ended}` as
  text/plain (no preflight) to `<hearthAddr()>/api/walks/report` on walk start, adopted night walk, end, Not a walk,
  page load and becoming visible. `hearthAddr()` = localStorage `zuse_hearth` (Setup "Hearth address"), else the
  camera address's `*.ts.net` host on port 18795. Hearth uses it to turn every light off while both dogs are out and
  both phones are away (Hearth `server/walks.py`). Never ship the tailnet host name in this public repo.
- Widget: `QuickWidget` (Wee Wee / Poop) queues `{t,at}` through `QuickLog` into
  the same native queue as walks; `takeNative` logs it with the tap time and syncs.
  The tap also schedules a one-off `SyncJob`, which waits for `window.zuseReady`
  (set right after `load()`) before passing the queue in as `takeNative(qs)`:
  draining earlier would log into an empty `entries` and save it over the log.
- Background sync: `SyncJob` (JobScheduler, every `cfg.bgSync` min, network required) loads
  the page in a hidden WebView with no bridge, lets its init `autoSync` run, polls
  `syncBusy`, then evaluates `notifPlan` and hands it to `Reminders.setPlan`. So
  `autoSync`, `syncBusy`, `notifPlan` and `cfg` must stay top-level globals. With
  the app in memory it just calls `autoSync()` on the live page.
- Reminders ring on the `alarms` channel (alarm stream, so silent/vibrate mode
  doesn't mute them; alarm volume does).
- `notifPlan(now)` (pure, tested) returns `[{id,at,title,body}]` for 14 days:
  feeding reminders at `cfg.feedAm`/`feedPm` (skipped when that round is done),
  missed-shot alerts at shot + 30 min (`notifMiss`, via `routineWin`), and the
  10:00 alert on the day a tracked item crosses its `isLowStock` line
  (`notifStock`). Ids are stable; the native side replaces its whole plan.
- `pushNotifPlan()` (1s debounce) runs at the end of `renderAll`, on settings
  changes and on becoming visible; `notifOn:false` sends an empty plan.
  `notifyLow()` notifies an already-low item once per restock (`stock[t].notified`).
- With `NAT`: `dl` saves through `saveFile` and toasts itself (pass the success
  text as its 4th arg), `shareVetSummary` uses `share`, `target=_blank` links go
  to `openExternal`, and the "Install on your phone" section is hidden.

## Second dog: Reggie (`?pet=reggie`)

`zuse-care-log.html?pet=reggie` is Reggie's log in the same app (🐶 in the
header switches). `const PET` is `'reggie'` there and `''` for Zuse.
- Storage: `Store` suffixes every key with `@reggie`, and photos/routes use the
  DB `zuse-audio-reggie`. Zuse's keys and DB are untouched. Keep the DBs apart:
  `sweepMedia` deletes every blob the current log doesn't reference.
- First open: no seed. `carer`/`theme`/home location are copied from Zuse's cfg.
  His items live in ONE object, `REGGIE_ITEMS` (name, icon, colour, unit,
  default amount, `stk`), and the names are exactly his sheet's TYPE spellings
  (Food, Wet + Dry Food, Chicken 🍗, Medicine, Toilet 🚻, Accident, Work 🚚,
  Play time 🥎, Sick 🤮, ...), so rows pull in as the item and push back
  unchanged; change an icon there. `reggieUpgrade()` fills a first open and is
  the one-time upgrade for an older phone (`cfg.rv!==2`): it adds missing items,
  refreshes the icon (never the name) of the ones he has, hides the old
  `c_van_trip`, and swaps the routines only if they are still an earlier default.
  Zuse's medicines, Canned Food, Treat, Poop, Wee Wee, Bath, Sick and the
  stock-only Syringes get `h:1` (Walk, Weight and Wormer / Flea stay), and the
  stock picker lists only his `stk` items. Routine: am Food, Chicken (asks
  grams), Medicine 2; pm Food; at 11:30/23:30, reminders 11:25/23:25 (Zuse's are
  11:20/23:20, so two alarms never share a minute), `notifOn` and `notifStock`
  on, `notifMiss` off. Quick tiles are `REGGIE_QUICK`, a list of
  `[key, fixed qty, label, icon]`; `tileGrid` also takes those, and swaps
  Toilet and Accident for `REGGIE_PAIRS` (Poo 💩 / Wee 💧, Accident 💩 / 💦).
- Text quantities: Toilet and Accident keep `'💦'`/`'💩'` as the qty (`textQty()`),
  pushed and pulled as the raw sheet QTY (an old Accident "1" still pulls as a
  number). The sheet key is date|time|type, so `add()` moves a second entry of
  the same type one minute on if the minute is taken. The widget's Wee Wee and
  Poop taps become Toilet 💦/💩 in `takeNative`. Minutes items pull "6 HR 15min"
  and "1 HR" as minutes (`extractQty`); Work pushes 60+ minutes as "X HR Ymin"
  and Chicken as "<n>g" (`formatQtySheet`, Reggie only).
- Same code, other words: `renderRing()` keeps the hero for Reggie, with `KEY` =
  his meal types (Zuse: insulin) restarting the hourglass and the wording
  ("Last meal", "until next meal", "Next meal ... N of 2 meals today"). The
  vet summary (`vetSummary`) lists meals, chicken, medicine, toilet counts,
  accidents, walks, van trips, play/training, weight and vet visits for Reggie;
  At a glance shows meals, toilet (💦/💩), walked and weight. `notifPlan` prefixes
  Reggie's titles with "Reggie:" and never makes missed-shot items for him
  (`||PET`). Setup rows that are insulin's (dose, hours between shots, missed-shot
  alert, vet-sheet glucose, the script-email note) carry class `zonly`, hidden
  by `html[data-pet] .zonly`. `test-logic.js` declares `const PET=''`.
- Van trip = a walk with `walkState.kind==='van'`: same stopwatch, bar
  ("🚐 Van trip"), map and auto-end; started from the Van trip tile (Reggie only),
  logged as `c_work` ("Work 🚚" on his sheet; the older `c_van_trip` stays, hidden). `startWalk` JSON carries `pet` and `kind`; a natively
  ended walk's queue entry carries them back (`t` stays `'walk'`). Only one walk
  or van trip runs at a time across both dogs: `startWalk` reads the other dog's
  raw `zuse_walk`/`zuse_walk@reggie` key and refuses with a toast.
- Android: `NAT` on Reggie's page is the bridge only if the APK has `takeFor` and
  `setPlanFor` (APK 3.4+), else null as before. `takeNative` uses `takeFor(PET)`
  (older APK: `takeEntries`, Zuse only); `pushNotifPlan` sends Reggie's plan with
  `setPlanFor('reggie', ...)` only, Zuse's with `setPlanFor('', ...)` or the old
  `setPlan`. Reggie never calls `setPlan` or `setSyncEvery` (his background-sync
  row stays hidden). The background `SyncJob` loads the bare URL (Zuse), then
  `?pet=reggie`. In the APK, Reggie's page goes back to Zuse's after 3 minutes
  hidden, because a live page is what the app refreshes Zuse's insulin reminders
  from; the timer waits while a walk or van trip runs here and re-checks.
- Setup link: `#sync=<urlencoded Web App URL>|<urlencoded key>` on either page
  (`applySyncLink()` at boot) fills in the sync URL and key, strips itself from the
  address bar (`?pet=` kept), toasts and syncs. Only an `https://script.google.com/macros/s/<id>/exec`
  URL is accepted.
- Backups carry `pet:'reggie'`, and a restore refuses the other dog's file.
- `sw.js` caches the page under the bare URL, so both dogs share one fresh copy.
- Sync: Reggie's sheet ("Reggie's Diary", tab "Reginald
  Schedule") has the same layout as Zuse's. It uses its own bound copy of
  `zuse-sync-code.gs.txt` with only `SHEET_NAME` and `SECRET` changed. Leave its
  `ALERT_EMAIL` and `VET_EMAIL` blank and never run `installStockAlerts` there,
  or it sends Zuse's insulin and vet emails. The URL and secret are typed into
  Reggie's Setup on each phone, never committed (this repo is public).
- Ceiling: Reggie's "Dry Food" rows pull in as notes, since `dry food` is a
  `TYPE_ALIASES` key with no `T.dry`. His Setup still shows the "Open Google Sheet"
  link, which points at Zuse's sheet.

## Health checks (`renderHealth`)

Cards under the hero on Today, each one a tested predicate over the log. The rule
for all of them: never suggest a dose, never block one (a `confirm` nudge is the
most any of them does). Zuse only; Reggie's page hides the `hypo` type.

- **Nothing medical or personal is shipped in the code.** The two vet phone
  numbers (`cfg.vetDay`, `cfg.vetNight`), the rescue steps (`cfg.rescue`) and the
  weight figure (`cfg.weightDrop`, kg, blank = off) are typed into Setup →
  Emergency vet on each phone. The repo is public; `test-logic.js` fails if a
  phone number is written into the app.
- **Low sugar** (`hypo`, sheet type "Low sugar"). The tile opens `hypoSheet`: the
  rescue steps, the call buttons, and four signs (`HYPO_SIGNS`). The entry takes
  the time the card was opened, and every sign tapped while it is open joins that
  one entry's note (`hypoNote`), because two entries in one minute would share a
  sync key.
- **Emergency vet** (`vetButtons`): `tel:` links at the bottom of Today and on the
  rescue card. The Android app's `shouldOverrideUrlLoading` hands them to the
  dialler; the cached shell means they work offline.
- **Weight** (`weightTrend`): the weigh-in card shows the change across the
  weigh-ins of the last 90 days; the warning compares the latest with the highest
  in that window, never the all-time high (that would warn for ever).
- **Did he eat** (`ateOf`, `ateNote`, `setAte`): the answer is a note prefix on the
  food entry, `ate: all|half|none`, because only the note reaches the sheet. `qty`
  stays cans put down; stock depends on it. A sync never re-pulls a row it already
  has, so `adoptAte` copies the answer from the sheet row into the local entry,
  unless this phone's own edit of that row is still in `fixQ.upd`.
  Ceiling: that is the only field that spreads this way. Any other same-key edit
  made on one phone (a note, a quantity, later signs on a `hypo` entry) reaches
  the sheet but not a phone that already holds the row.
- **Ketone test** (`ketoneNudge`): two of `sick`/`diarrhea` inside 24 hours with no
  urine test since the first. `urineVals` reads Ketone and Glucose back out of a
  urine entry's note for the Trends list; entries from before the labelled form
  show their note as written.
- **Dose follows the vet** (`doseOffer`, `useDose`): the newest `dose` entry whose
  qty differs from `cfg.insulin` is offered as a card; "Use" sets `cfg.insulin` and
  the routine rows without logging a second `dose` entry, "Keep" records the
  entry's key in `cfg.doseSeen`. Never applied silently.
- **Old data** (`staleNote`): the too-soon insulin question adds how long ago this
  phone last synced, from 30 minutes up. It is not asked on every shot: the
  open-time sync is usually still in flight when the routine is tapped, and a
  question that is nearly always a false alarm stops being read.

## Pet cam (`renderCam`)

Camera labels match Petcam’s `live.html` `CAM_LABELS` exactly (Landing, PC Cam,
Imou wide lens, Imou moving lens, Bedroom);
its status API `name` is the camera id, so `camName` maps ids with a fallback for unknown cameras.

A Today card showing the home cameras (petcam on the home server) and the
current dog's bowl visits today. Display only: visits never become entries or
reach the sheet, because petcam's dog naming has known misses.
- Reads `<address>/api/petcam/{status,image,live}`, where the address is Neon's
  https relay. The page is https, so petcam's own http port would be blocked as
  mixed content. Images and the MJPEG stream are `<img>` (no CORS needed); the
  `status` fetch needs Neon's `Access-Control-Allow-Origin: https://horila.github.io`
  (`PETCAM_CORS` in Neon's `server.py`). Moving the app to another origin breaks it.
- The address is typed into Setup -> Pet camera and kept in the raw
  localStorage key `zuse_petcam` (not `cfg`, so both dogs' pages share it, and not
  in backups). Never commit it: the repo is public, and `test-logic.js` fails if a
  tailnet name appears in the app. `camBase` accepts https only, no quotes.
- Still picture (`latest-<cam>.jpg`) by default; the live stream starts only on
  a tap and stops when the page is hidden or another tab is opened, because each
  open stream keeps petcam's full-rate decoder running. Refreshes every 60 s while
  Today is visible. Ceiling: each refresh pulls the whole visit list (up to 1000).
- Pan, listen, talk and snapshots are not rebuilt here: `openCamFull` frames petcam's
  own page (`<origin>/petcam/`, trailing slash, it uses relative URLs) in `camSheet`
  with `allow="microphone; autoplay"`. `closeSheet` removes the iframe (stops stream
  and mic), and hiding the page closes the sheet. Talk in the Android app needs APK
  3.5+: `onPermissionRequest` grants only the microphone, only to https `*.ts.net`.

## Storage

`Store` falls back through `window.storage` → `localStorage` → an in-memory
object, so the app also works pasted into a sandboxed viewer. Photos go in
IndexedDB under the database name `zuse-audio` — a legacy name kept on purpose so
recordings from the removed vet-audio feature stay readable.

## Layout of zuse-care-log.html

One ~3075-line file: styles 13–240, markup 242–691, script 692–3073.

## Other files at the root

- `index.html` — a one-line meta-refresh to `zuse-care-log.html`, so GitHub
  Pages' default document (the bare repo URL) still opens the app.
- `manifest.json` — PWA metadata (name, icons, display mode) for "Add to
  Home Screen"; not something behaviour changes touch.
- `.well-known/assetlinks.json`, `.nojekyll` — see "The Android app" below.

## The Android app

The user also has this site packaged as an Android app: a Trusted Web
Activity built with PWABuilder (`io.github.horila.twa`). It wraps this same
site. A change here reaches the Android app too, on the same push-then-cache
delay as the PWA. A native WebView build is being added in `android/`; see "The
Android app bridge" above.

This repo (`zuse-care-log`) is a GitHub Pages project page. It serves under
`https://horila.github.io/zuse-care-log/`, not the domain root. Android
checks Digital Asset Links (the file that lets the app run without a
browser bar) at the domain root. The copy that matters for verification
lives in a separate repo, `horila.github.io`, which serves
`https://horila.github.io/.well-known/assetlinks.json`.

This repo also carries its own copy at `.well-known/assetlinks.json`. It
serves at `https://horila.github.io/zuse-care-log/.well-known/assetlinks.json`.
Keep both copies in sync if the fingerprint or package name ever changes.
`.nojekyll` exists in both repos because GitHub Pages' default Jekyll build
skips dot-folders like `.well-known` otherwise.

The signing keystore and the Play Store package stay in the user's local
Downloads folder, gitignored, in neither repo.
