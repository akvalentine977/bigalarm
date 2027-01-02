# Big Alarm

A standalone alarm app for the Samsung Galaxy Watch5 (SM-R910, One UI 8 Watch / Wear OS 6) and any
other Wear OS 5+ watch. Built because the stock alarm app's names are too small to read without
glasses and it stops at 15 alarms.

## What it does

- **Big alarm names.** A text-size setting (1x to 3x, on top of the system font size) applies to the
  alarm name in the list, in the editor and on the ringing screen. The ringing screen shows the name
  in the biggest size with huge Dismiss and Snooze buttons. Names are shown in yellow on black and,
  by default, in capital letters (switchable in Settings). "Appointment" is abbreviated to "appt"
  automatically; the word list lives in `core/NameFormat.kt` (in the `shared` module).
- **The name gets the whole line.** In the list each alarm's name has the full width of its row;
  the on/off switch sits on the line below, beside the time and repeat text.
- **Unlimited alarms.** Alarms live in a local SQLite database (Room). There is no cap.
- **Custom repeat rules.** Once, once on a specific date, every day, chosen days of the week, or every
  N days counted from a start date. Rules are computed in pure Kotlin and covered by unit tests.
- **Per-alarm snooze and persistence.** Each alarm can have its own snooze length or use the app
  default, and can be set to ring until dismissed instead of timing out.
- **Buttons snooze.** While an alarm is ringing, pressing either physical button snoozes it. The Back
  button is handled as a key press. The Home button is reserved by the system and never reaches an
  app, so the ringing screen snoozes when Android reports that the user's own action is taking them
  away from it (`onUserLeaveHint`), which is what a Home press produces.
- **Editing switches an alarm back on.** Changing anything about an alarm that is switched off turns
  it on when saved. Saving it untouched leaves it off. The editor says which will happen.
- **Voice control (does not work on the Galaxy Watch5, see Status).** With the switch in Settings on
  (it asks for microphone permission), the ringing
  screen listens with the watch's own speech recogniser: say "stop" or "snooze". It only listens while
  the ringing screen is showing, so it relies on that screen opening by itself. Works best with
  vibration-only alarms; an alarm tone playing at the same time makes recognition less reliable.
  The status line under the time on the ringing screen says what the recogniser is doing, and
  Settings has a "Test voice control" screen that lists the watch's speech services and shows what
  it hears. Recognisers are tried in order: on-device, default preferring offline, default online.
- **Reliable firing.** Alarms are registered with `AlarmManager.setAlarmClock`, the highest-priority
  alarm type Android has. They are re-registered after reboot, time or time-zone changes and app
  updates, and every time the app is opened.
- **Ringing.** A foreground service vibrates in a loop, optionally plays the watch's alarm ringtone
  (or synthesised beeps if the watch has none), wakes the screen, and posts a high-priority
  notification with Dismiss and Snooze actions. Two alarms firing at the same minute queue up
  instead of overwriting each other, and every button, key and voice command names the ring it
  was meant for, so a stop for one never stops the other. After a configurable time the alarm
  gives up and posts a "Missed" notification. A ring the system delivers later than that time (the
  clock was moved forward past it, the watch was off or asleep) does not ring at all: it is shown
  as missed straight away. See "How a ring is identified" below.
- **Fast entry.** Names are typed or dictated with the watch's own input method. With "Reuse names"
  turned on in Settings (it is off unless turned on), names already used by other alarms are
  offered as one-tap choices. Any alarm can be duplicated.
- **Export and import (tried on an emulator only, not yet on the watch).** Settings, Export alarms
  writes every alarm to one JSON file on the watch; Import alarms reads it back and, after an
  on-screen confirmation, adds only the alarms that are missing. The same confirmation can be
  opened with the file handed over by adb. See "Backing up and restoring alarms" below.
- Standalone: no phone, no account, no store, no network.

## Status: builds and runs on the watch

Verified so far:

- `./gradlew :app:assembleDebug` succeeds with AGP 9.5.0, Gradle 9.6.0, the Kotlin 2.2.10 that AGP
  bundles, KSP 2.3.13 and compileSdk 37, with no Kotlin warnings. It produces
  `app/build/outputs/apk/debug/app-debug.apk`.
- 151 JVM unit tests pass via `./gradlew :shared:testDebugUnitTest`: the pure-Kotlin core (`core/`
  package: model, schedule computation, formatting, the Save-time date check, the backup format
  and the import rule), the date guard in `AlarmActions`, and what `AlarmActions` and
  `AlarmScheduler` write, cancel and register for each action, including an import, run against
  in-memory stand-ins for the database and for AlarmManager; and each alarm's identity through
  every write (see "Alarm identity" below). 12 more pass via
  `./gradlew :app:testDebugUnitTest`: the export file on disk and what an import is offered from
  the file or from an intent's extras. 96 pass via `./gradlew :phone:testDebugUnitTest`: the phone
  app's own rules (its draft and its saved form, the stale-draft check, calendar dates from the
  date picker west and east of UTC, the next-ring text of every repeat mode, the list's rows, its
  settings, and its writes through the shared `AlarmActions` against an in-memory database), and
  since part B its scheduling and ringing wired as the app wires them: one exact registration per
  alarm, cancellation on switch-off and delete, "needs permission" when exact alarms are refused
  (and nothing registered), recovery when they are allowed again, time-zone and clock changes, an
  alarm whose time passed while the phone was off, the receiver's rules, the status screen's rows,
  and a scan of the phone's sources for anything inexact, any overlay or Do Not Disturb request
  and any ringing notification that is not local-only.
- 55 instrumented tests in `phone` pass via `./gradlew :phone:connectedDebugAndroidTest` on an
  Android 17 (API 37) phone **emulator only**; see "The phone app".
- 21 instrumented tests in `shared` pass via `./gradlew :shared:connectedDebugAndroidTest` on a
  Wear OS 6 (API 36) **emulator only**: the database migrations from versions 1 and 2 to version
  3, built from the schemas in `shared/schemas/`, and the identity writes on real SQLite.
- 44 instrumented tests pass via `./gradlew :app:connectedDebugAndroidTest` on a Wear OS 6 (API 36)
  **emulator only**: the one-off date picker keeps a past date selectable, the editor and list
  refuse a one-off whose date has passed, a list row gives the name its whole first line with
  the switch below it, the identities an update must keep (the PendingIntent each alarm is
  registered under, the database file, schema version and Room identity hash, the settings file
  and keys), export and import from Settings and through the launcher activity's extras, the
  "every N days" interval's minus and plus (1 to 90, saved as chosen, on screen at the largest
  text), the steppers of Snooze, Ring for and Text size, and rings through the real receiver and
  service, including one delivered in the instant the ringing service stops (`RingStopRaceTest`,
  also in `phone`).
  None of this has been tried by hand on the watch.
- Every library version in `gradle/libs.versions.toml` was checked against the official release
  pages on 4 Nov 2026.

**Not on the watch: the split into three modules.** The code is now split into `shared`, `app`
(the watch) and `phone` (a placeholder). The installed build predates that split, and no build
of the split has been on the watch. Its merged release manifest and Room schema were compared
with those of the installed build and came out the same, which is what an in-place update needs,
but that is a check of the build, not of the watch.

**Not on the watch, and not to be installed yet: database version 3 (alarm identity).** The
database is now at schema version 3, which gives every alarm a stable identity (see "Alarm
identity" below). Version 3 is **not final**: the second part of plan milestone 3 (occurrences
and ringing) may still add to it, and a watch whose database had been migrated to an unfinished
version 3 would not match the final one, so no build with it may go on a real device before that
part has landed. Tried on a Wear OS 6 emulator only: the release build of `96c21f0` with ten
alarms in it was updated in place by a release build of version 3; the registered alarm times were
the same before and after, without opening the app and after opening it, nothing crashed, and an
export afterwards held the same alarms, field for field, each with its own uuid.

Confirmed on the watch by the owner on 23 Dec 2026: a one-off alarm whose date and
time have passed can no longer be saved, duplicated or switched on. Save and Duplicate keep the
edit and show "Choose a future date and time" with a way to the date picker; the list's switch
stays off and that row says the date has passed. Before this, such an alarm was stored and then
silently switched off.

Verified on the watch (Galaxy Watch5, One UI 8 Watch, Wear OS 6): the alarm fires on time, the
watch vibrates, the screen wakes, the ringing screen opens by itself,
the scaled text is readable, snooze works, pressing the physical buttons snoozes a ringing alarm,
editing an inactive alarm switches it back on, and the alarm name is readable on the edit screen in
the brighter yellow. Not yet exercised: sound, the every-N-days rule
and simultaneous alarms.

Notification panel, observed on the watch on 18 Nov 2026: the ringing notification's card comes out
yellowish, so the colour request is honoured there. The Dismiss and Snooze buttons that appear
after tapping the card stay gray.

The labels and icons of those two buttons are also requested in yellow, which is the only thing an
app can ask for on them. Tried on the watch the same day: the watch ignores it and the buttons stay
gray. The owner has accepted that, since that screen is rarely seen: the ringing screen normally
opens by itself. The request stays in the code in case other watch software honours it.

To see that screen for a test, deny the full-screen request with
`adb shell appops set com.akvalentine.bigalarm USE_FULL_SCREEN_INTENT deny`, let an alarm ring,
swipe right from the watch face and tap the card. Set it back to `default` afterwards, or alarms
will stop opening the ringing screen.

No items are open as of 18 Nov 2026.

Known not to work: voice control. Neither its first version nor the reworked listener responds on
this watch. The owner has decided to leave it as it is, so it is not being fixed. It is off by
default and nothing else depends on it.

Commit `3e070df` is the code of the build installed on the watch on 18 Nov 2026, where button snooze,
switching an edited alarm back on and the editor contrast fix were confirmed. It carries the tag
`watch-ok-2026-11-18`. A later build, from commit `58b3b09`, was installed the same day. It differs
only in the colour request for the notification buttons and in wording.

A release build of commit `951e670` was installed over that one on 23 Dec 2026 as an in-place
update signed with the same key, and the owner confirmed its date check on the watch that day.

A release build of commit `89551f6` followed later on 23 Dec 2026 the same way. It added the
list-row layout (the name on its own line, the switch below). Later builds went on the same way:
`96c21f0` (23 Dec), `44afb41` (25 Dec, database version 3) and `d830be7` (26 Dec), which is the
build on the watch now; the owner confirmed each on the watch (tags `watch-ok-...`).

See also the development-machine issue near the end of this file.

This project lives at <https://github.com/akvalentine977/bigalarm>. It was moved there on 17 Nov 2026
from a `projects/bigalarm` folder in an earlier repository that no longer exists. The commit history
was carried over with the project at the repository root, so commit hashes differ from the old ones.

If your Android Studio ships a different AGP, let the **AGP Upgrade Assistant** adjust `gradle/libs.versions.toml`; keep
the `kotlin` entry equal to the Kotlin Gradle plugin version that AGP release bundles (readable from
the AGP POM on maven.google.com).

## Requirements (Linux)

- A 64-bit x86 Linux with glibc 2.31 or newer. Android Studio does not support ARM Linux.
- [Android Studio](https://developer.android.com/studio) (Rabbit 2 or newer). It bundles a JDK and
  installs the SDK platform 37 and build tools on first sync. Everything is free and the SDK and
  Jetpack libraries are Apache 2.0.
- `adb` (comes with the SDK platform-tools; Android Studio installs it under
  `~/Android/Sdk/platform-tools`).
- Disk: roughly 10 GB for Studio, SDK and Gradle caches.

Command-line only is also possible: install `cmdline-tools`, run
`sdkmanager "platforms;android-37" "build-tools;36.0.0" "platform-tools"`, export `ANDROID_HOME`,
and use `./gradlew` as below.

## Build

Open the repository folder in Android Studio and let it sync, or from a terminal in that folder:

```bash
./gradlew :app:assembleDebug
```

Run the unit tests (they live in the `shared` module, with the code they test):

```bash
./gradlew :shared:testDebugUnitTest
```

The database migration tests need an emulator or a disposable test device, never the watch:
Gradle installs its test apps on every connected device.

```bash
./gradlew :shared:connectedDebugAndroidTest
```

Their results are in `shared/build/outputs/androidTest-results/connected/debug/`.

The debug APK ends up at `app/build/outputs/apk/debug/app-debug.apk`. Debug builds are fine for a
first look but noticeably sluggish on the watch; use a release build for daily wear.

The repository has three modules:

- `app` is the watch app, the one that goes on the watch.
- `shared` is an Android library both apps use: the `core` model and rules, the Room database and
  scheduling. It has no manifest entries and no permissions of its own.
- `phone` is the phone app. It lists, adds, edits, duplicates and deletes alarms in its own
  database on the phone, through the same write path as the watch, and rings them on the phone
  through the same scheduling and ringing rules (see "The phone app" below). With "Sync with the
  watch" on (off by default) it syncs with the watch over a direct connection only (see
  "Watch-phone sync"; never tried between two real devices).
  Build it with `./gradlew :phone:assembleDebug`; the APK ends up at
  `phone/build/outputs/apk/debug/phone-debug.apk`.

Both apps have the application id `com.akvalentine.bigalarm` and are signed the same way (below).

## Release build (recommended for daily use)

Release builds are shrunk and optimised by R8 and carry the Compose baseline profiles, so the UI is
far smoother and the APK is about 2.5 MB instead of 45 MB. They need a signing key that stays the
same across builds, otherwise the watch refuses updates. One-time setup, in the project folder:

```bash
keytool -genkeypair -v -keystore bigalarm.jks -alias bigalarm -keyalg RSA -keysize 2048 -validity 10000
cp keystore.properties.example keystore.properties
```

Put the two passwords you chose into `keystore.properties`. Both files are git-ignored; back the
`.jks` up somewhere safe. Without `keystore.properties` the release build falls back to the debug
key, which works for a personal sideload but changes whenever the machine does.

Build, or build and install on a connected watch:

```bash
./gradlew :app:assembleRelease
./gradlew :app:installRelease
```

Switching from a build signed with a different key (for example a debug build) requires
`adb uninstall com.akvalentine.bigalarm` first, which also clears the alarms and the optional grant
described below. After that, every update is just `installRelease` and alarms are kept.

## Put it on the watch

Wear OS 3+ dropped Bluetooth debugging and the Watch5 charges wirelessly, so the route is Wi-Fi.
The watch and the Linux box must be on the same network.

1. On the watch: **Settings > About watch > Software** and tap **Software version** seven times
   to unlock Developer options.
2. **Settings > Developer options > ADB debugging** on, then **Wireless debugging** on.
3. Still under Wireless debugging, tap **Pair new device**. The watch shows a pairing code and an
   `IP:port`.
4. On the computer:

```bash
adb pair 192.168.1.50:41234
```

   Enter the code when prompted. Then connect using the second `IP:port` shown on the main
   Wireless debugging screen (a different port):

```bash
adb connect 192.168.1.50:37891
```

5. Install:

```bash
./gradlew :app:installDebug
```

   or, with an APK already built, `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

Android Studio's device drop-down also lists the watch once `adb connect` has succeeded, so you can
use the Run button instead.

On first launch the app asks for notification permission. Allow it, otherwise the ringing
notification (and its Dismiss / Snooze buttons) cannot be shown.

## Backing up and restoring alarms

**Tried on a Wear OS 6 emulator only. Not yet on the watch.**

Settings, at the end of the list, has two rows:

- **Export alarms** writes every alarm to `bigalarm-alarms.json` in the app's own files folder on
  the watch (`/sdcard/Android/data/com.akvalentine.bigalarm/files/`) and says how many it saved.
  Each export replaces the file. It needs no permission. Uninstalling the app deletes that folder
  too, so copy the file off the watch first.
- **Import alarms** reads that file and shows what it holds: how many alarms are in it, how many
  would be added and how many are already on the watch, and the names that would be added. Only
  the Import button writes anything; Cancel and Back write nothing.

An import only ever adds. An alarm is skipped when one with the same name, time, repeat, vibrate,
sound, snooze length and ring-until-dismissed setting is already stored, even if the stored one
is switched off, or when one with the same identity (uuid, see "Alarm identity") is stored, even
if it has been changed since; nothing stored is changed or deleted, so importing the same file
twice adds nothing the second time. An added alarm keeps its on/off state, except that a one-off
whose date and time have passed arrives switched off. It keeps its uuid from the file too, unless
an alarm with that uuid was deleted on the watch: then it comes back as a new alarm with a new
uuid. A file that is not a whole, valid backup is refused as a whole and nothing is written.

To copy the file off the watch (on the emulator, `adb shell` could list and read the file the
app wrote, without `run-as`: the folder belongs to the app with the group `ext_data_rw`, which the
shell user is in. That does not depend on the build being debuggable, but only a debug build was
tried, and not yet on the watch):

```bash
adb shell cat /sdcard/Android/data/com.akvalentine.bigalarm/files/bigalarm-alarms.json > bigalarm-alarms.json
```

To hand it back, for example after a reinstall: a file pushed with `adb push` into that folder
belongs to the shell user and the app cannot read it, so the file goes in through the launcher
activity instead. Start the app with the file's content, base64-encoded, in an extra:

```bash
adb shell am start -n com.akvalentine.bigalarm/.ui.MainActivity --es com.akvalentine.bigalarm.extra.IMPORT_JSON_BASE64 "$(base64 -w0 bigalarm-alarms.json)"
```

The watch then shows the same confirmation screen; tap **Import** on the watch. Nothing is
written until then. The extra `com.akvalentine.bigalarm.extra.IMPORT_JSON` takes the JSON text
itself instead. Either is limited to 200,000 characters (a few hundred alarms), and is used once:
reopening or recreating the app does not ask again.

The file is plain JSON: a `format` name (`bigalarm-alarms`), a `version` (1), `exportedAt` (epoch
milliseconds) and `alarms`, one object per line with every field of an alarm except its row id.
The repeat type is written by name. Since database version 3 each alarm also carries its `uuid`,
last on its line. The format is still version 1: a file without uuids (such as one exported by the
build on the watch) is read as before, and the builds before version 3 ignore the key, so they can
read a new file too. `core/AlarmBackup.kt` (in `shared`) reads and writes it, and
`core/ImportRule.kt` decides what an import adds.

## The phone app

**Plan milestone 4, parts A and B. Tried on an Android 17 (API 37) phone emulator only, not on any
phone.** Nothing has been installed on the owner's phone.

What it does:

- **The alarm list**: each alarm's name large and yellow on black (the same abbreviations and
  capitals as the watch, and the same text-size multiplier on top of the system font size), its
  time in the phone's 12- or 24-hour format, the day it rings next and an on/off switch. With
  "Extra info" on in Settings (it is off unless turned on) a row also has its repeat, its next
  ring as a date and time, its status on this phone (below) and, while sync is on, its sync
  status; with it off, of those only a warning is shown. In the watch's order (time, then name).
- **Add and edit**: name (with one-tap reuse of names already used, when "Reuse names" is on in
  Settings; it is off unless turned on), time, every repeat mode the
  watch has (once, once on a date, every day, chosen days of the week, every N days from a start
  date), the alarm's own snooze length or the app default, ring until dismissed, vibrate and
  sound. Duplicate, and Delete after a confirmation. Changing anything about an alarm that is off
  turns it on when saved, as on the watch.
- **The watch's rules, not copies of them**: every write goes through the shared `AlarmActions`
  (and so `SaveValidation`, the identity bookkeeping and "a save that changes nothing writes
  nothing"); the next ring is `Schedule.nextTrigger`; names are `NameFormat`. A one-off whose date
  and time have passed cannot be saved, duplicated or switched on, and the screen says why.
- **Dates are calendar dates.** The Material date picker hands back midnight UTC of the chosen day;
  the app reads it as that day in UTC, never through the phone's zone, so the day tapped is the day
  stored west and east of UTC.
- **A draft is not lost**: it survives a rotation and the system recreating the app. Saving a draft
  of an alarm that was changed since it was opened (its revision moved on) is refused with a
  choice: reload, or keep the changes and save them over it. A draft of an alarm that was deleted
  meanwhile can be saved as a new alarm or discarded. Nothing is written until the user chooses.
- **It rings (part B).** Each alarm that will ring is registered with
  `AlarmManager.setAlarmClock` under its ring's key, by the shared `AlarmScheduler`, and every
  ringing decision is the shared `RingCoordinator`'s (`core/RingReducer.kt`), on the one lock the
  watch uses, so the phone decides exactly as the watch does: two alarms in one minute ring one
  after the other, each Dismiss and Snooze names its own ring, a snooze rings once more, a ring
  nobody answers stops after the set time and posts a "Missed" notification, a ring delivered
  later than that time is shown as missed without ringing, a ring the process lost when it died
  resumes once. The phone's own parts are the Android shell around them
  (`phone/.../alarm/`): the receiver, a foreground service of type `systemExempted` that plays the
  phone's alarm sound (alarm audio usage) and vibrates as the alarm says, the notification on the
  alarm channel with Dismiss and Snooze, and the ringing screen (`ui/RingActivity.kt`): the time,
  the name large and yellow on black, and two large buttons. Registrations are reconciled when the
  app starts or comes to the front, after a reboot (after the first unlock, below), after a clock
  or time-zone change and after an update.
- **The ringing screen over the lock screen** opens through the notification's full-screen
  request, which Android allows alarm apps by default; the app never starts it from the background
  and does not ask for the overlay grant. With the phone in use the alarm shows as a heads-up
  notification with Dismiss and Snooze instead (Android's rule), and tapping it opens the screen.
- **Status the owner can see.** Each alarm in the list says "Scheduled on this phone for <date,
  time>" only when the system took its registration, "Needs permission: not scheduled" when the
  system refused exact alarms (then nothing at all is registered for it: no less exact alarm in
  its place), or that it is off with nothing registered. The list's first line says "Alarms ring on
  this phone." or what stops them, and its Status button opens a screen listing exact alarms,
  notifications, the two notification channels (a channel the owner silenced or switched off is
  reported), the full-screen permission and battery restriction, each with a button to the system
  screen that fixes it. Whether the watch has an alarm is not shown: that belongs to sync.
- **Permissions**: `USE_EXACT_ALARM` (an alarm clock app; granted at install and not revocable,
  as on the watch; `canScheduleExactAlarms` is still checked before every registration),
  `POST_NOTIFICATIONS` (asked for when the list first holds an alarm that is on, not at first
  launch), `USE_FULL_SCREEN_INTENT`, `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_SYSTEM_EXEMPTED`,
  `RECEIVE_BOOT_COMPLETED`, `VIBRATE`, `WAKE_LOCK`. Nothing else: no `SYSTEM_ALERT_WINDOW`, no Do
  Not Disturb access, no network.
- **Settings, kept on the phone only**: the text size of names, capital letters, the app-wide
  snooze length (used by every alarm without its own), how long a ring lasts before it is reported
  missed (1 to 60 minutes, 5 by default, as on the watch), and what a new alarm starts with
  (vibrate, sound, ring until dismissed). The sound is the phone's default alarm sound, as on the
  watch. Times follow the phone's own 12/24-hour setting.
- Its database is its own `alarms.db` on the phone, opened through the shared
  `AlarmDatabase.build`, so it has the watch's schema (version 3).
- Its ringing and missed notifications are local-only, so the phone does not mirror them to the
  watch as extra cards. Its channels and actions are its own (`phone_ringing`, `phone_missed`,
  `com.akvalentine.bigalarm.phone.action.*`): it shares the watch app's application id (by the
  plan, for sync) but no channel, action or PendingIntent.

Limits:

- **Nothing rings before the first unlock after a restart.** The app is not direct-boot aware, so
  Android starts it only once the phone has been unlocked after it restarted. An alarm due between
  a restart and the first unlock does not ring then; after the unlock the registrations come back,
  an alarm that fell due within its ring time (5 minutes by default) rings at once, late, and an
  older one is not replayed: a one-off is shown as off, a repeating alarm waits for its next time.
  Such an older one is not reported missed either (see "How a ring is identified").
  The status screen says this too.
- **Do Not Disturb is Android's to decide.** The ring uses the alarm category and the alarm audio
  usage, which Android's Do Not Disturb lets through unless alarms are switched off in its
  settings; the app asks for no Do Not Disturb access and promises nothing.
- If notifications are not allowed, an alarm still sounds and vibrates but shows no notification
  and cannot open its screen over the lock screen; opening the app shows "Ringing now" with the way
  to the ringing screen.
- Measured on the emulator only. Not verified anywhere: loudness and vibration on a real phone,
  the Pixel's own lock screen and battery behaviour, Android 14 to 16.
- No sync yet: the phone's alarms and the watch's are separate lists on separate devices (the
  sync core exists, the link does not; see "Watch-phone sync" below). No export or import, no
  voice control on the phone.

## Alarm identity

**Emulator only, database version 3, not on the watch.**

Every alarm has an identity besides its row id (`core/AlarmIdentity.kt`): a random UUID that is
given when the alarm is created and never changes, a revision counting the changes made to it, a
generation that starts anew with each change (every ring belongs to one generation, see below),
the origin of the last change, and, for an undated one-off that is switched on, the day it is for.
Nothing matches alarms by name, row id or time; two alarms that look the same have two uuids, and
a duplicate gets a new one. Saving, duplicating, the list's switch and deleting maintain it
(`alarm/AlarmActions.kt`); a delete leaves a record of the deleted uuid in the table
`deleted_alarms`, written in the same transaction. Ringing, snoozing and the expiry of a one-off
whose time has passed are bookkeeping and leave it alone. A Save that changes nothing writes
nothing.

The origin is a random id for this install of the app (`data/DeviceOrigin.kt`), kept in a file in
the app's no-backup folder: it survives an update but is not carried over by a backup or a
device-to-device transfer, so a restored install makes its own.

## How a ring is identified

**Emulator only, database version 3, not on the watch.** Sound, vibration, the physical buttons,
waking the screen and what One UI Watch does with all of this are not verified by any of it.

Each time an alarm is due is an occurrence, named by its key: the alarm's uuid, its generation and
the instant it was registered for (`core/Ringing.kt`). A snooze keeps the key of the occurrence it
belongs to and adds a round (the first snooze is round 1), so every ring attempt has a key of its
own. The key is worked out when the attempt is registered with AlarmManager and travels in the
data URI of every intent of that ring, `bigalarm://ring/<uuid>/<generation>/<instant>/<round>`:
the registration (an explicit broadcast to `AlarmReceiver` with the action
`com.akvalentine.bigalarm.action.FIRE`, as before), the ringing service, the notification's
Dismiss and Snooze buttons and the ringing screen. It is never made from the time a ring arrives.
Each registration is therefore a PendingIntent of its own: two alarms in the same minute are two
registrations, and cancelling one cancels its PendingIntent too. The releases before database
version 3 registered one PendingIntent per row id instead; the first reschedule after the update
cancels those, for every alarm, before it registers the new ones.

Every decision about ringing is made in one place, `core/RingReducer.kt` (pure Kotlin, tested on
the JVM), one event at a time (`alarm/RingCoordinator.kt` holds one lock for the decision, its
database writes and the reschedule that follows), and its result is in the database before
anything is played. A ring attempt is, in turn:

- **not due yet**: registered with AlarmManager (the table `ring_registrations` records which
  attempt each alarm is registered for), or a pending snooze;
- **ringing**: output on, notification shown, screen opened, the auto-silence timer running;
- **queued** behind the one that rings, with nothing of its own on yet;
- **over**: dismissed, snoozed (its next round is then the pending snooze), timed out (reported
  missed; a timeout is not a dismiss), delivered too late (reported missed without ringing, see
  below), or withdrawn because the user switched the alarm off, deleted or changed it.

When a ring is due its occurrence is recorded as consumed at once (columns `consumedGeneration` and
`consumedThrough`), the attempt is stored as ringing or queued (table `ring_attempts`), and the
alarm's next attempt is registered. A delivery of an attempt that is already ringing, queued or
consumed, of an older generation, or of a deleted or switched-off alarm rings nothing. Dismiss
ends that occurrence, including its pending snooze; Snooze acts on exactly the attempt it names.
An action for an attempt that is not ringing (a late tap on an old notification, a key press as
the next alarm takes over) does nothing to the one that is. The ringing service, the receiver and
the screen only carry out what was decided.

Consumption is kept apart from the switch: the switch is the user's own. A one-off that has rung,
or whose date has passed, is shown and exported as switched off, as before, but its switch,
revision and generation are left as the user set them; switching it on again or editing it starts
a new generation, which has rung nothing yet. A one-off that has rung can show as off and still
have a pending snooze ("· snoozed" in its row).

A ring that is due but not yet delivered stays registered until its auto-silence time has passed,
so a reschedule at that moment (opening the app, a time change) cannot skip it; after that it is
over and is not replayed. The same time limits a delivery: Android can deliver a registration long
after its time (after the clock is moved forward past it, or when a device that was off or dozing
catches up). One delivered within the auto-silence time of its own due time (a snooze's from the
snooze's time) rings, late. One delivered later does not ring: it ends as a ring nobody answered
ends, with nothing of it started. Its occurrence is consumed, a "Missed" notification is posted
once, a repeating alarm stays on and is registered for its next time, and a one-off shows as
finished; whatever else rings or waits is left alone. The decision logs it as `Late`, apart from a
timeout's `Expired`. The limit is one number, the scheduler's (`AlarmScheduler.lateWindowMillis`,
which both apps set to the auto-silence time), read by the ringing decisions too and compared at
one boundary (`RingPlan.inLateWindow`), so a registration the scheduler keeps is always one that
rings when it arrives. An alarm set to ring until dismissed has the same limit. An occurrence the
scheduler moves past without the system ever delivering it (the device was off for longer than
that) is skipped without a "Missed" notification, as before; a dated one-off it expires that way
stays without one even if its delivery still arrives afterwards. If the process dies while an alarm rings, the system restarts the
service and the ring continues for the rest of its time, or, if that has passed, is reported
missed; a ring that was decided but never started is played then. Every start of the process, a
reboot, an app update, a clock or time-zone change and opening the app reconcile the
registrations with the database.

## Watch-phone sync (milestone 5: the core, and the direct link)

**Emulators and JVM tests only, database version 4, not on the watch or any phone. Never tried
between two real devices or two paired emulators. Sync is off until the owner turns it on in each
app; while it is off both apps behave as before.**

The aim is one set of alarms on two devices: an edit on either appears on the other, Dismiss or
Snooze on one silences both, and the app never says "synced" when it does not know. The owner's
decision (26 Dec 2026): **direct connection only.** Alarm names and times are never stored as Wear
Data Layer items (those are relayed through Google's servers); records will travel only to a
directly connected peer, and each device's own database is the durable store. The two devices are
apart for hours at a time; each keeps ringing on its own and takes edits, Dismiss and Snooze while
apart, and they agree again when they meet, whatever the order of delivery, with lost and repeated
messages.

What part A adds, all in `:shared`:

- **Storage (schema version 4, `data/SyncEntities.kt`).** The alarms, tombstones and ring tables
  of version 3 are reused as they are: an alarm's `revision` and `origin` and a tombstone's are the
  version the sync compares. New tables: `sync_state` (the logical counter, the peer's identity, a
  newcomer waiting for confirmation, the inventory being received), `sync_outbox` (what the peer
  has not yet acknowledged), `sync_actions` (Dismiss and Snooze, by event id, with whether each
  was applied, is waiting for its definition, or is obsolete), `sync_peer_views` (what the peer
  last said it holds of each alarm and how it scheduled it) and `sync_staged` (the peer's alarms
  held aside during a first meeting). The migration from 3 adds these tables and nothing else;
  its counter starts at the highest revision stored.
- **Records and the wire format (`core/SyncRecords.kt`, `core/SyncCodec.kt`).** A definition (the
  whole alarm, or a tombstone), an action (Dismiss or Snooze with the absolute snooze-until time,
  the ring's key, an event id that never changes, and the revision it was taken under), a receipt
  (what the receiver now holds and how it scheduled it, or that it could not), and a hello (an
  inventory of every uuid with its version). UTF-8 JSON read with the export file's strict reader:
  every member present, nothing unknown, every number range-checked, or the whole message is
  refused. One record per message, at most 96,000 bytes (under the Wear OS message limit of about
  100 KB); an inventory is split into parts of at most 400 alarms. Logs show ids, never names.
- **The decisions (`core/SyncEngine.kt`)**, a pure function like the ringing decisions: versions
  compare by (counter, origin), never by clock; a delete wins and stays; what is received is kept
  with its own version and never sent on as a new edit; a repeated record is acknowledged again
  and never applied again; an action applies only to the version it was taken under (it waits if
  that version has not arrived, and is obsolete once a newer one has); a Dismiss closes the whole
  occurrence, snoozes included; competing snoozes have a fixed winner; a snooze already over does
  not start a ring; a first meeting takes the union of both lists and arms nothing until it has
  all of it; another device in the peer's place stops sync until the user confirms it.
- **The runner (`alarm/SyncRunner.kt`).** Every edit both apps make, and every Dismiss and Snooze,
  goes through it; it writes the change, its revision, the outbox and the action log in one
  transaction with the decision itself (a received Dismiss ends the local ring through the
  ringing coordinator, in the same transaction). The transport is an interface
  (`SyncTransport`); the apps use the link of part B (below).
- **Status (`core/SyncStatus.kt`).** "Only on this device", "waiting for the other device", "on
  both devices (as of the last contact)", or "the other device could not schedule it: reason". On
  both is shown only when the peer's receipt names this exact version and reports its own
  scheduling of it; sending never counts. The screens of part B show exactly this.

With no peer (sync off, or never met): each change only gets its revision; nothing is queued (the
first meeting's inventory carries everything); each Dismiss and Snooze is logged and forgotten two
days later.

### Part B: the direct link, its service and screens

- **The link (`alarm/SyncLink.kt`, `alarm/GmsWearApi.kt`).** The sync's transport over the Wear OS
  `MessageClient`, and nothing else of the Wearable API: no `DataClient`, no `ChannelClient`, no
  data items, no cloud, no account. The other app is found by its capability `bigalarm_sync_v1`
  (a name only, no personal data), added with `addLocalCapability` when sync is turned on and
  removed when it is turned off (a capability in `res/values/wear.xml` could not be withdrawn, so
  there is none). Every record goes on the one path `/bigalarm/v1/sync`, one record per message.
- **The one send rule (`SendRule.target`).** A record goes only to a node that has the capability
  **and** for which Play services' `Node.isNearby()` is true, and only when exactly one such node
  exists; the rule is asked again at the moment each message is sent. With no such node nothing is
  sent and the outbox waits. Whether `isNearby` is ever true over Wi-Fi or the cloud rather than
  Bluetooth is not known: the diagnostics screen shows it so it can be measured on the real pair.
- **Sending never blocks and never counts as delivery.** `send` puts the bytes on a queue of at most
  512 messages and returns; one sender sends them one by one, at least 50 ms apart, each with a
  15 s limit. A send Play services accepted is not an acknowledgement: only part A's receipts are,
  and the outbox keeps every change until one names it.
- **Resend and recovery.** The link looks for the peer when sync is turned on, when the process
  starts, when the app comes to the front, when Play services reports a capability change (the
  other app appearing or leaving, or its device coming into range), when a message arrives, and
  after a local change made with no peer connected. Each connection starts with part A's hello and
  inventory, then the outbox. A failed send tells the sync the peer is gone and tries again after
  5 s, doubling up to 15 minutes, at most 10 times until something else happens; while changes
  still wait after a connection, again from 1 minute. No WorkManager: when nothing at all happens,
  nothing is due (the other device is not in reach), and its coming into reach is a capability
  change, which Play services delivers to the listener service and which starts the process.
  Nothing in the link touches ring timing.
- **The listener (`sync/SyncListenerService.kt` in each app).** A `WearableListenerService`,
  exported because Play services binds to it from its own process (the library refuses any other
  caller), with intent filters for exactly the message path and the capability above. It hands the
  bytes to the link and returns; it starts no activity and no foreground service. Bytes are taken
  only from a node that has the capability; the sync then takes records only from its peer's
  origin. A node id is Play services' id of a device; the origin id is this app's id of an install
  (`DeviceOrigin`); the two are not tied to each other.
- **The switch, off by default.** "Sync with the phone" (watch Settings) and "Sync with the watch"
  (phone Settings). Off: nothing is sent, received messages are ignored, the capability is removed,
  and the lists look as before. Turning it on starts the search; the first meeting merges the two
  lists (part A's union). Turning it off stops everything and keeps every alarm. An update keeps it
  off.
- **Screens.** Settings in each app (and the phone's status screen) say one of: off; looking for
  the other device; connected to it directly; not in range, with the changes waiting and the last
  contact; a new device needs confirming (Confirm, Not now); Google Play services missing or too
  old, or no Wear OS link on this device; the other app missing or of another version. Each alarm
  carries its status from `SyncStatus` only: one short word after the time on the watch ("on
  both", "waiting", "local", "problem", "paused"), a line on the phone ("On both (as of 10:15
  AM)", "Waiting for the watch", "The watch could not schedule it: reason"). "Sync details" (from
  Settings) shows Play services' version, this device's origin id (shortened), each connected
  node's id (shortened), name, whether it is nearby and has the capability, the last message sent
  and received (time and size), the changes waiting and the last error. No alarm names.
- **Logs** (tags `SyncLink`, `SyncRunner`): node ids shortened, sizes and times; never an alarm's
  name.
- **Dependency.** `com.google.android.gms:play-services-wearable` 20.0.1 (April 2026, the newest);
  it declares no permission. It brings in an old `androidx.fragment` (1.1.0) through
  play-services-base, which lint rejects for the activity-result API both apps use; `fragment`
  1.9.2 is declared to lift it. No new permission in either app.

### First run on the real pair

1. Export the watch's alarms first (Settings, Export alarms) and keep the file.
2. Install both builds. Both say "Off" under the sync switch; nothing has changed on either list.
3. Watch: Settings, "Sync with the phone" on. It says "Looking for the phone".
4. Phone: Settings, "Sync with the watch" on. Within a minute both should say "Connected to the
   watch directly" / "Connected to the phone directly". If either says "A new phone needs
   confirming" or "A new watch needs confirming" on this first meeting, stop and report it (the
   first meeting needs no confirmation). "Big Alarm on the phone is missing, of another version, or
   its sync is off" means the other side's switch is still off or the builds do not match.
5. The phone's test alarms and the watch's real ones are now merged on both (the union): nothing
   should be lost or doubled. Each alarm should go from "waiting" to "on both" within seconds.
6. Edit an alarm on each side; Dismiss a ring on one and check the other stops.
7. Measure the Bluetooth question: open "Sync details" on both and read the node line (name,
   "nearby: yes/no"). Then turn Bluetooth off on the phone with Wi-Fi on, wait two minutes and
   read it again on both. If it still says "nearby: yes" with Bluetooth off, sync is running over a
   path other than Bluetooth: report it before using sync any further.
8. Must NOT happen: an alarm appearing or vanishing while either switch is off; "On both" for an
   alarm the other device does not show; a ring that does not stop on one device when it is
   dismissed on the other while both say "Connected"; an alarm name in `adb logcat -s SyncLink
   SyncRunner`.

## The ringing screen opening by itself

On the Galaxy Watch5 with One UI 8 Watch the big-text ringing screen opens by itself when an alarm
fires. Nothing has to be set up for that on this watch.

It gets there through the ringing notification's full-screen request. Google's docs state that
full-screen-intent notifications are not supported on Wear OS, but Samsung's watch software honours
them, as a developer report had suggested. The service also starts the ringing screen directly,
which Android only permits from the background with the "draw over other apps" grant.

Established on the watch on 18 Nov 2026:

- With that grant withdrawn (`adb shell appops get com.akvalentine.bigalarm SYSTEM_ALERT_WINDOW`
  printed `default`), the screen still opened by itself.
- With the full-screen request denied as well
  (`adb shell appops set com.akvalentine.bigalarm USE_FULL_SCREEN_INTENT deny`), it no longer did.
  Setting that back to `default` restores the pop-up.

Earlier notes in this project assumed the grant was required. It is not, on this watch.

If the ringing screen ever does not open by itself, on this or another watch, the watch still
buzzes, wakes and shows a notification with Dismiss and Snooze, and tapping it opens the ringing
screen. In that case the grant is worth trying. Wear OS has no settings page for it, but it can be
given once over adb:

```bash
adb shell appops set com.akvalentine.bigalarm SYSTEM_ALERT_WINDOW allow
```

The Settings screen in the app shows whether the grant is on. Withdraw it with `default` in place
of `allow`.

## How it works

```
AlarmManager.setAlarmClock ──► AlarmReceiver ──► AlarmRingService (foreground, type systemExempted)
   (one PendingIntent per ring attempt,               │ every event ▲ effects, in order
    its key in the data URI)                          ▼             │
                                              RingCoordinator ── RingReducer (pure: state + event
                                                     │                ──► state + effects)
                                                     ├─ Ringer: vibration loop, ringtone or tones
                                                     ├─ wake lock, screen on
                                                     ├─ notification: Dismiss / Snooze for one key
                                                     └─ RingingState ──► AlarmRingActivity (big text)
Room (alarms.db) ◄──► AlarmRepository ◄──► AlarmActions ──► AlarmScheduler.rescheduleAll()
```

Between the alarm's broadcast and the service's first line nothing of the system's keeps the
device awake (AlarmManager holds it only while the receiver runs), and a watch goes back to sleep
there. `RingHandoff` (in `shared`) covers that gap in both apps: the receiver takes a timed wake
lock (60 seconds at most) before asking for the service, and the service lets it go once it rings
under its own lock, or once it has stopped with nothing to ring.

The packages below are spread over the modules: `core/`, Room and scheduling are in `shared`, the
rest in `app`.

- `core/` is pure Kotlin: `Alarm`, `Repeat`, `Schedule.nextTrigger()`, `Format`, `NameFormat`
  (abbreviations and capitals), `VoiceCommands` (what counts as "stop" or "snooze"), `Edits` (an
  edited inactive alarm becomes active), `AlarmBackup` (the export file's format), `ImportRule`
  (what an import adds), and the keys of rings, which attempt each alarm is registered for
  (`Ringing.kt`) and every ringing decision (`RingReducer.kt`). Unit-tested.
- Build: AGP 9 built-in Kotlin (no `kotlin-android` plugin), Compose compiler plugin matched to the
  bundled Kotlin version, KSP 2.3.x for Room (older KSP releases are incompatible with built-in
  Kotlin's source-set rules).
- `data/` is Room (in `shared`) plus a SharedPreferences-backed `Settings` (in `app`: its values
  are the watch's own).
- `alarm/` is scheduling and ringing. Every write goes through `AlarmActions`, which re-registers
  all system alarms afterwards, so the database and AlarmManager never drift apart, and tells the
  ringing decisions (`RingCoordinator`) about a switch-off, a delete or a change. `AlarmActions`,
  `AlarmScheduler` and `RingCoordinator` are in `shared`; the receiver, the ringing service and
  everything that makes a sound or a screen are in `app`, which also supplies the PendingIntents
  the scheduler registers (`WatchAlarmIntents`).
- `ui/` is Compose for Wear OS Material 3 with swipe-to-dismiss navigation. Editing happens on an
  in-memory draft (`EditDraft`) and is written only on Save.

Permissions: `USE_EXACT_ALARM` (granted automatically to alarm-clock apps on API 33+),
`POST_NOTIFICATIONS`, `VIBRATE`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, foreground-service
permissions, the optional `SYSTEM_ALERT_WINDOW`, and `RECORD_AUDIO` only if voice control is turned
on. No network permission. Speech recognition runs on the watch's own recogniser; the app itself
sends nothing anywhere.

Database schema changes are handled by Room migrations in `data/AlarmDatabase.kt` (in `shared`),
so updates keep existing alarms. There is no destructive fallback: a database the app cannot
migrate stops it from opening rather than being emptied. The schema of every version is checked in
under `shared/schemas/` (version 1 generated by Room from the entity of the app's first commit,
versions 2 and 3 from the code of their time), and the migration tests build the old versions from
there. The current version is 3; see "Alarm identity" and "How a ring is identified".

## How changes land

- Changes are committed straight to `main`. This is a single-developer project with no review step.
- Everything pushed to `main` has been built, unit-tested and linted, but not necessarily tried on
  a watch.
- A build that has been confirmed working on the watch gets a tag on its commit, named
  `watch-ok-YYYY-MM-DD`. To rebuild a version known to work, check out the newest such tag.
- Tags are created and pushed from the owner's machine. The assistant sessions that work on this
  repository have been able to push branches but not tags.
- A session that picks this project up on the owner's machine should read `HANDOFF.md` first. It
  covers the hazards of that machine and watch, and the agreements made with the owner.

## Open issue: desktop lock-ups on the development machine

Observed on the Linux development desktop (not on the watch): a few minutes after each
`./gradlew` build, the machine locked up hard and needed a power cycle. Since Gradle and adb
stopped being used on that machine there have been no further crashes (noted 10 Nov 2026).

That is a correlation, not a diagnosis. The cause was never identified: no journal output or memory
figures were captured, and it is not known whether Gradle, adb, or the two together trigger it.
Before building on that machine again:

- Read the previous boot's log after a lock-up: `journalctl -b -1 -p warning --no-pager | tail -n 80`.
  Out-of-memory kills point at the build's memory use; GPU resets, machine-check or thermal messages
  point at a driver or hardware fault that the build load merely triggers.
- Check memory and swap with `free -h` and `swapon --show`.
- Untested mitigation, in `~/.gradle/gradle.properties`: `org.gradle.daemon=false`,
  `org.gradle.jvmargs=-Xmx1536m`, `org.gradle.workers.max=2`, `kotlin.daemon.jvmargs=-Xmx1g`. This
  stops the Gradle and Kotlin daemons from staying resident after a build.
- To separate the two suspects, build with `./gradlew :app:assembleRelease` (no adb involved) and
  install the APK in a separate step with `adb install -r`.

The app on the watch is unaffected; it keeps running the last installed build.

## Known limitations and ideas

- The ringing screen opens by itself through a full-screen notification request, which Google
  documents as unsupported on Wear OS. One UI 8 Watch honours it; other watches may not.
- Sync between the phone app and the watch is built (Wear OS MessageClient, direct connection
  only, never Data Layer items) but off by default and never tried between two real devices; see
  "Watch-phone sync".
- No tile or watch-face complication yet. A tile showing the next alarm would be a natural addition.
- The notification text uses the system font size. Only the app's own screens get the big text.
- The notification panel (swipe right from the watch face) is drawn by the watch, and Wear OS does
  not allow custom notification layouts. The app asks for its yellow there with `setColor` and
  `setColorized`, and for yellow labels and icons on the Dismiss and Snooze buttons. What the watch
  does with those requests is up to One UI Watch; see Status for what has been observed. The
  colours of the watch's own buttons belong to the watch's theme, which no app can change. Wear OS 6
  can take its system colours from the watch face, and a pre-release look at One UI 8 Watch showed a
  colour theme under Settings, Display. Whether the shipped software on the Galaxy Watch5 offers
  either has not been checked.
- Voice control cannot be reached through Bixby or Google Assistant; third-party watch apps have no
  hook into either. The in-app listener is the practical alternative.
- Button snooze only works while the ringing screen is showing. If that screen has not opened, tap
  the notification first. Anything else that takes the user away from the ringing
  screen by their own action, such as a long-press that opens an assistant, also snoozes.

## References

- Wear OS: create your first app, run on a physical watch:
  <https://developer.android.com/training/wearables/get-started/creating>
- Debug Wear OS over Wi-Fi:
  <https://developer.android.com/training/wearables/get-started/debug-wifi>
- Alarms, exact alarms and the `USE_EXACT_ALARM` permission:
  <https://developer.android.com/develop/background-work/services/alarms/schedule>
- Foreground service types (`systemExempted` allowed for exact-alarm apps):
  <https://developer.android.com/develop/background-work/services/fg-service-types>
- Background activity launch restrictions and exemptions:
  <https://developer.android.com/guide/components/activities/background-starts>
- Notifications on Wear OS (full-screen intents unsupported):
  <https://developer.android.com/training/wearables/notifications/creating>
- Developer report that Samsung watch builds honour full-screen notifications (forum thread):
  <https://slack-chats.kotlinlang.org/t/13254400/hi-i-want-to-be-able-to-display-fullscreen-notification-to-d>
- Compose for Wear OS releases: <https://developer.android.com/jetpack/androidx/releases/wear-compose>
- Android Gradle plugin 9 built-in Kotlin: <https://developer.android.com/build/migrate-to-built-in-kotlin>
- Text input on Wear OS, `RemoteInputIntentHelper`:
  <https://developer.android.com/reference/androidx/wear/input/RemoteInputIntentHelper>
