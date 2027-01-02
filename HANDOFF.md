# Handoff for a local session

Written 19 Nov 2026 by the cloud session that built this app, for a session that picks it up on the
owner's own Linux machine. The README explains what the app does, how it is built and what has been
confirmed on the watch. This file covers what the README does not: the hazards of working on this
particular machine and watch, the agreements made with the owner, and what was learned the hard
way. It is a snapshot. When something here stops being true, change it or delete it.

## Read this before running anything

Three things can do real damage, and none of them is visible in the code.

**A Gradle build may freeze this desktop.** While the owner was building locally, the machine
locked up hard a few minutes after every `./gradlew` run and needed a power cycle. The freezes
stopped when they stopped using Gradle and adb. On 18 Nov the app was installed with `apksigner`
and `adb` alone, and no freeze was reported, which makes Gradle the stronger suspect. That is an
inference. Nothing was ever diagnosed: no journal output and no memory figures were captured. So do
not start a Gradle build as a routine step. Tell the owner first, make sure their other work is
saved, and push your commits beforehand so a freeze costs nothing. The README section "Open issue:
desktop lock-ups on the development machine" lists what to check and an untested set of
lower-memory Gradle settings. The timing fits the Gradle and Kotlin daemons, which stay resident
after a build, so `./gradlew --stop` and a look at leftover `java` processes after a build are
worth doing. If the cause turns out to be found, record it in the README; that would be the most
useful thing a local session could establish.

**The watch may currently be unable to open the ringing screen.** During a test on 18 Nov the owner
denied the app's full-screen permission. They were reminded to restore it but did not confirm that
they had. While it is denied, alarms buzz but the ringing screen does not appear. Check before
anything else:

```bash
adb shell appops get com.akvalentine.bigalarm USE_FULL_SCREEN_INTENT
```

If that reports `deny`, restore it and confirm with a test alarm:

```bash
adb shell appops set com.akvalentine.bigalarm USE_FULL_SCREEN_INTENT default
```

**The alarms exist only on the watch, and only the owner's key can update the app.** The owner's
alarms live in the app's database on the watch. The build on the watch has no export feature (it
exists in the code since then, tested on an emulator only; see the README's "Backing up and
restoring alarms"), and whether the watch's own backup covers its data has never been checked, so
treat an uninstall as deleting them. The installed copy is signed with the owner's release key, so a build signed with
anything else, including any debug build, is refused with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. The
only way past that error is an uninstall. Never uninstall, and never run `installDebug`, without
the owner agreeing to lose their alarms. For the same reason a change to the database schema needs
a Room migration: none is destructive by design, so a missing one crashes the app on start rather
than wiping data. Every schema version is checked in under `shared/schemas/`; a new version needs
its migration tested from there (`shared`'s `AlarmMigrationTest`) before it goes anywhere near
the watch.

## What this is and who it is for

Big Alarm is a standalone Wear OS alarm app for the owner's Samsung Galaxy Watch5 (SM-R910, One UI
8 Watch, Wear OS 6, API 36). The owner runs their day on many named alarms. The stock alarm app
caps them at 15 and shows names too small for them to read without glasses. Everything follows
from that: legibility first, then reliability. A missed or silent alarm is the worst failure this
app can have, so weigh any change to the scheduling or ringing path accordingly.

## Where things stand

- **Repository.** `github.com/akvalentine977/bigalarm`, default branch `main`. The project moved
  here on 17 Nov from a repository that no longer exists, and the history was rewritten on the way,
  so clones of the old one cannot pull.
- **On the watch.** A release build of commit `d830be7` (database version 3), signed with the
  owner's key, installed on 26 Dec 2026 as an in-place update and tagged `watch-ok-2026-12-26`
  after the owner's checks. On the phone: a release build of `175ab40`.
- **Confirmed.** The tag `watch-ok-2026-11-18` marks commit `3e070df`. Alarms ring and open the
  ringing screen, both physical buttons snooze, editing an inactive alarm switches it on, and names
  are readable in yellow. The README's Status section is the full record.
- **Accepted as they are.** Voice control does not work on this watch. The notification card comes
  out yellowish but its Dismiss and Snooze buttons stay gray. The owner has said to leave both.
- **Not on the watch: the split into three modules** (plan milestone 2). No build of it has been
  on the watch.
- **Not on the watch, and not installed yet: database version 3** (plan milestone 3, both
  parts). Part A gives every alarm a uuid, revision, generation and origin and records deletions;
  part B makes every ring addressable (an occurrence key carried in the data URI of every intent of
  a ring), replaces the ringing service's queue of row ids with keyed attempts decided by one pure
  reducer whose state is in the database, and keeps what has rung apart from the user's switch.
  Version 3 is complete with part B and is meant to go on the watch as one update, after the
  owner's say-so and a fresh export. Tested on a Wear OS 6 emulator only: the migration from
  versions 1 and 2, an in-place update of the release build of `96c21f0`, and real rings of the
  release build driven from adb. Not verified anywhere: sound, vibration, the physical buttons,
  waking the screen, One UI Watch's handling of all of these, doze on the watch, a second alarm
  while the first rings on a sleeping watch. The migration runs once on the owner's alarms and a
  downgrade does not undo it; the owner's version-1 export is the way back. The schemas of versions
  1 to 3 are in `shared/schemas/`.
- **Not on the watch: export and import.** Settings can export every alarm to a JSON file and
  import it back, adding only missing alarms after an on-screen confirmation; the file can be
  read with `adb shell cat` and handed back through an extra of the launcher activity. Tested on a
  Wear OS 6 emulator only, with a debug build; whether One UI 8 Watch lets `adb shell` read the
  app's files folder the same way is not known until it is tried there.
- **Not on any phone: the phone app** (plan milestone 4, parts A and B, branch `m4-phone-ui`).
  It lists, adds, edits, duplicates and deletes alarms in its own database through the shared
  write path (part A), and since part B rings them on the phone: exact alarm clocks registered by
  the shared scheduler, the shared ringing decisions, its own receiver, foreground service,
  notification and lock-screen ringing screen, a status screen of what Android allows, and
  re-registration after reboot (after the first unlock only: the app is not direct-boot aware, so
  nothing rings between a restart and the first unlock). Tested on an Android 17 phone emulator
  only, including real rings of the release build driven from adb; nothing about sound,
  vibration, the Pixel's lock screen or battery handling, or Android 14 to 16 is verified. Sync
  is not started. The README's "The phone app" says what it does and its limits.
- **Not on the watch: late rings shown as missed** (owner's decision of 25 Dec 2026, branch
  `late-rings-missed`). A ring delivered later than the auto-silence time after its own due time
  no longer rings: it is consumed and reported missed, and the schedule moves on. Changes the
  shared ringing decisions, so both apps. Tested on the emulators only (unit and instrumented
  tests, and real time with the release builds and the emulator's clock moved forward).
- **Not on any device, not committed: database version 4 and the sync core** (plan milestone 5,
  part A, branch `m5-sync-core`). The sync tables, records, wire format, decisions, runner and
  status in `:shared` (README, "Watch-phone sync"); both apps send every edit and every Dismiss
  and Snooze through it (with part B below as its transport). Transport decision by the
  owner (26 Dec 2026): direct connection only, never Wear Data Layer items. The migration from
  version 3 adds tables only and was tested on version-3 data on the Wear emulator, and by
  release-to-release updates on both emulators (watch from `d830be7`, phone from `175ab40`).
  The watch is at version 3 now; this is its first version-4 build: a fresh export first.
- **Not on any device, not committed: the watch-phone link** (plan milestone 5, part B, branch
  `m5-sync-link`). Over the Wear OS MessageClient only, to the one node that has the app's sync
  capability and that Play services reports as nearby (`Node.isNearby`); a listener service in each
  app; resend with bounded backoff; a sync switch in each app's Settings, OFF by default and kept
  off by an update; sync state, per-alarm status and a "Sync details" diagnostics screen in both
  apps (README, "Watch-phone sync", part B, with the first-run checklist for the real pair). Tested
  on the JVM, with two complete devices joined by an in-process pipe on each emulator, and with each
  emulator's real Play services (no partner found: the phone emulator has no Wear OS app). Never
  run between two real or two paired emulators: whether `isNearby` can be true without Bluetooth
  is the first thing to measure on the real pair.
- **Open items.** None.
- **Leftover.** The branch `claude/busy-clarke-x81amk` is unused. Deleting it is the owner's call.

## What you can do that the previous session could not

The cloud session never touched the watch. It built APKs in a sandbox and the owner reported back
in a few words. That has consequences you can now undo.

- **Nobody who wrote this UI has seen it.** Every screen was written from library signatures and the
  owner's descriptions. `adb exec-out screencap -p > shot.png` would be the first real look. Expect
  problems nobody has reported, such as clipping at the largest text size or at the edges of the
  round screen.
- **You can read the logs.** The app logs under the tags `AlarmScheduler`, `AlarmReceiver`,
  `AlarmRingService`, `RingCoordinator` (every ringing decision, with the ring's key, never a
  name), `Ringer`, `AlarmRingActivity`, `VoiceCommandListener`, and for sync `SyncRunner` and
  `SyncLink` (node ids shortened, sizes, never a name).
- **You can sign, install and tag.** The cloud session could push branches but not tags, and had no
  access to the owner's key.

## Agreements with the owner

- Changes go straight to `main`. There are no review branches or pull requests.
- A build gets an annotated tag `watch-ok-YYYY-MM-DD` only after the owner says it works on the
  watch. The tag message says what was confirmed.
- Before pushing, `./gradlew :app:assembleRelease :shared:testDebugUnitTest :app:lintDebug
  :shared:lintDebug :phone:lintDebug` should pass, subject to the freeze risk above. There are 334
  unit tests in `shared` and 12 in `app` (`./gradlew :app:testDebugUnitTest`), and, on an
  emulator only, 30 instrumented tests in `shared` (`./gradlew :shared:connectedDebugAndroidTest`:
  the database migrations and the ring tables) and 69 in `app`. Lint reports no errors. The warnings of `app` are all
  about newer versions being available, which is expected, see below; `phone` adds one more: its
  target SDK is not the newest. The phone app has 101 JVM tests (`./gradlew :phone:testDebugUnitTest`)
  and 77 instrumented ones (`./gradlew :phone:connectedDebugAndroidTest`, Android 17 phone emulator
  only; its ring tests make the emulator vibrate and post notifications; `RingStopRaceTest`, in
  both apps, takes a few minutes).
- Keep the README's Status section truthful. It separates what has been confirmed on the watch from
  what has merely been built, and it is updated whenever the owner reports a result.
- Do what was asked and stop there. Features are added when the owner asks for them.
- The owner wants sources for technical claims, preferably official documentation. The README ends
  with a References section for that reason.
- When the owner has to run something, give exact commands with real paths, one command per block.
  Their clone is at `~/Projects/bigalarm`.

## Building and installing

The README has the full instructions. The short version, once building locally is judged safe:

```bash
./gradlew :app:assembleRelease
```

This signs with the owner's key only if `keystore.properties` and `bigalarm.jks` are present in the
repository root. Both are ignored by git. Without them the build silently falls back to the debug
key and the result will not install over the watch's copy, so check the signature first. The
certificate should name the owner, not "Android Debug":

```bash
$ANDROID_HOME/build-tools/36.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

```bash
adb -s IP:PORT install -r app/build/outputs/apk/release/app-release.apk
```

If building locally stays off the table, the route that has worked is: build elsewhere, re-sign
with `apksigner sign --ks bigalarm.jks --ks-key-alias bigalarm`, then `adb install -r`.

Connecting to the watch has its own quirks:

- Debugging is over Wi-Fi only. The watch has no USB data and Wear OS dropped Bluetooth debugging.
- The port changes every time wireless debugging is switched on. Read the address and port from the
  watch's Wireless debugging screen each time. Pairing normally persists, so reconnecting is enough.
- The watch goes to sleep and switches wireless debugging off. Putting it on its charger keeps it
  awake long enough.
- Stale connections leave several entries in `adb devices`, and adb then refuses to pick one. Name
  the device with `-s IP:PORT`.
- A distribution `adb` and the SDK's `adb` on the same machine kill each other's server. Keep one
  of them first on `PATH`.

## Learned the hard way

**Toolchain**

- Android Gradle Plugin 9.5.0 has built-in Kotlin. The `kotlin-android` plugin must not be applied.
- The `kotlin` version in `gradle/libs.versions.toml` is the Compose compiler plugin's version and
  must equal the Kotlin version that AGP bundles, currently 2.2.10. Lint's notice that a newer one
  exists is expected. Do not raise it on its own; raise it when AGP is raised.
- KSP is 2.3.13 because the KSP release that AGP bundles is rejected by built-in Kotlin's rules on
  source sets.
- The SDK platform package is named `platforms;android-37.0`, with the minor version.
- Overriding `dispatchKeyEvent` in an AndroidX activity fails lint. Use `onKeyDown` and `onKeyUp`.
- The `core` package is pure Kotlin so its tests run on the JVM. Keep Android types out of it.
- The code is in three modules: `app` (the watch app), `shared` (core, Room, scheduling) and
  `phone` (a placeholder). Packages were kept when classes moved to `shared`, so every class the
  watch's manifest names, the database and its schema, the settings keys and the PendingIntents
  of registered alarms are what they were. A class named in the watch manifest must stay where it
  is, or keep a class of the same name there.
- A public property of a class in another module cannot be smart-cast; copy it into a local
  `val` first.
- Compose UI tests on Android 17 (API 37) need `espresso-core` 3.7.0 or later: the 3.5.0 that
  Compose's test library pulls in, and 3.6.1, call `InputManager.getInstance()`, which API 37
  removed, and every test fails before it starts. The phone module declares 3.7.0 for its tests.
- On the phone, never `am force-stop` the app to simulate a crash: Android then cancels its
  alarms and keeps it stopped until it is opened. `am crash` is process death; the ringing service
  is sticky and comes back. Android 17's `dumpsys alarm` also lists "Snapshot:" lines of alarms
  already removed: only an `Alarm{...}` entry followed by its `tag=` line is a registration.
- The phone's test tags are resource ids (`testTagsAsResourceId`), so the release build can be
  driven with `uiautomator dump`; a dialog is a window of its own and its tags are not, so dialogs
  go by their text.
- In a Compose test, `Espresso.closeSoftKeyboard()` hung a phone emulator run (in the rotation
  test, so after an orientation change); the phone editor's name field has a Done action that
  clears focus, and tests use that instead.
- A ringing service carries out a decision's effects on its main thread and skips them all once
  it has begun to stop. A decision that leaves nothing due stops the service straight after, and
  on the phone emulator a late delivery was decided `Late` but its "Missed" notification never
  appeared in about half the runs that followed a ring (the stop got there first; the exact
  interleaving was not pinned down: it never happened with extra logging in place). A "missed"
  report needs nothing of the service, so both services now post it as the decision is handed
  over (`deliver`), with a `Missed <key>` log line.
- A ringing service must stop only for the newest start Android has issued to it. Its stop check
  resumes on the main thread as a coroutine step, and a start command already issued (a second
  alarm, a snooze's re-ring, a Dismiss in that instant) can still be queued behind it; a plain
  `stopSelf()` then left that command to an instance on its way out, which decided the ring (or
  lost it with the coroutine cancelled in `onDestroy`) and never sounded it. On the emulators,
  30 rounds of "a ring ends and B is delivered in that instant" left B unrung in 2 to 20 rounds
  per scenario before the fix (`RingStopRaceTest` in both apps). Both services now keep the
  newest start id and stop with `stopSelfResult(id)` (`RingServiceStop`, unit-tested), which
  Android refuses while a newer start is on its way; nothing is released until it agrees.
- Android drops an update of a notification when the app posts too fast (logcat: "Package enqueue
  rate is ... Shedding events"). The ringing notification replaces the placeholder posted on
  every start, so when one ring follows another its update could be dropped, leaving the
  placeholder ("Alarm") with no Dismiss or Snooze, and on the phone no full-screen request.
  Both services now check a second later that the shown notification is the ring's (an extra
  names the attempt) and post it again if not, up to five times.

**This watch**

- The ringing screen opens because One UI 8 Watch honours the notification's full-screen request,
  although Google's documentation says Wear OS does not support it. The overlay grant described in
  older notes is not needed.
- Apps targeting API 36 no longer receive the Back button as a key event. The ringing activity opts
  out of that in the manifest so that a press can snooze.
- The Home button never reaches an app. The ringing screen snoozes on `onUserLeaveHint` instead, and
  the service opens that screen with `FLAG_ACTIVITY_NO_USER_ACTION` so its own launch does not count
  as the user leaving.
- The notification panel is drawn by the watch. Custom layouts are stripped. The colour request
  tints the card and nothing else, and an app cannot change the watch's own theme colours.
- Debug builds are noticeably sluggish on the watch. Release builds are not.

## Never exercised on the watch

None of these has been reported on. Treat them as unverified, not as broken.

- Alarm sound, including the fallback tones for a watch with no alarm ringtone.
- The every-N-days rule and one-off alarms on a chosen date.
- Two alarms in the same minute, which should queue (shown on an emulator only).
- A ring resumed after the app's process died mid-ring (shown on an emulator only, with
  `am crash`), and the late ring of an alarm the watch was off for, within its auto-silence time.
- The auto-silence timeout and its "Missed" notification, and ring-until-dismissed.
- A ring delivered later than its auto-silence time shown as missed instead of ringing (shown on
  the emulators only, with their clocks moved forward).
- Re-registering alarms after a reboot or a time zone change.
- Behaviour under Do Not Disturb, bedtime mode and power saving.

## Parked, and ideas nobody has asked for

Voice control is parked by the owner's decision. If they ask to revisit it, start with the "Test
voice control" screen in the app's Settings. It lists the watch's speech services and shows what
the recogniser hears, and the owner never reported what it displayed.

These were noted along the way. None has been requested, so raise them rather than build them:

- A build in CI, so that an APK can be produced without running Gradle on this machine.
- A tile or watch-face complication showing the next alarm.
- An ongoing-activity indicator on the watch face that leads back to the ringing screen.
- A phone companion for editing alarms with a real keyboard. (Plan milestone 4: the phone app
  edits and rings its own alarms; milestone 5 syncs it with the watch when both switches are on.)
