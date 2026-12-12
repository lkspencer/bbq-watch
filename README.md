# BBQ Watch

> [!IMPORTANT]
> **This is a personal project. It is not supported, and I don't accept contributions.**
>
> I built it for my own setup: a Galaxy Watch 5 Pro, two Combustion Giant
> Grill Gauges and four Combustion probes. I've published it so other people
> can fork it and use it as a starting point for their own setups.
>
> - **No support.** I won't answer questions, look into bugs, or help anyone
>   build, install or adapt it.
> - **No contributions.** I don't accept pull requests, issues or feature
>   requests. Issues and pull requests are turned off for this repo.
> - **Fork it.** If you want something changed, fork the repo and make it
>   yours. See [Forking it for your own setup](#forking-it-for-your-own-setup).
> - **Noncommercial only.** The code is under the
>   [PolyForm Noncommercial License 1.0.0](LICENSE.md). You may use, change
>   and share it for personal and other noncommercial purposes, but not
>   commercially. See [License](#license).
>
> Not affiliated with or endorsed by Combustion Inc. or Samsung.

A Wear OS app for the Galaxy Watch 5 Pro. It shows live temperatures from
Combustion Inc **Giant Grill Gauges** and **Predictive Thermometer** probes.
Each reading has an arrow showing which way it's heading.

The app opens on **SMOKER**. Swipe left for the probes and Setup. Swipe right
once for the list of every temperature.

| Page | |
|---|---|
| **All temps** (swipe right) | Everything in one scrolling list: smoker left/right, then each probe's core/ambient, with arrows. Turn the bezel to scroll. |
| **SMOKER** (opens here) | Left gauge on the left, right gauge on the right |
| **PROBE 1–4** | Core on the left, ambient on the right |
| **Setup** | Devices, alarms, swap left/right, °F/°C, start/stop, demo data |

**Tap** the smoker page, a probe page, or a row in All temps to open its **graph**: the two gauges,
or the probe's core and ambient, over time. Tap the chart or turn the bezel to
switch between the last 30 minutes, the last 2 hours, and the whole cook.
Swipe right to go back.

There are also three **watch-face complications**: Smoker left, Smoker right,
and Both smoker gauges ("L 225°↑ R 231°↓"). You can put smoker temperatures on any
watch face that has complication slots.

## How it works

The probes broadcast all of their temperatures in BLE advertisements. Every
MeatNet node also re-broadcasts the data of the probes on its network, and the
Giant Grill Gauges are MeatNet nodes. Each gauge also broadcasts its own
reading. The watch just listens; it never connects to anything. That means:

- It runs alongside the Combustion phone app without taking any of a probe's
  three connection slots.
- The probes only need to be in range of a gauge, and the watch only needs to
  be in range of a gauge.
- Nothing needs pairing.

A foreground service keeps listening after you leave the app, so the trend
history keeps building. It shows as an ongoing activity on the watch face; tap
it to come back. It scans at full speed while the app is on screen. The rest of
the time it saves battery: it uses Bluetooth's low-power scan, and the watch's
Bluetooth chip collects readings and hands them over every 20 s, so the watch
isn't woken several times a second. Each reading keeps the time it was heard,
so the arrows and alarms still use real timing. They just lag by up to about
20 s, which doesn't matter for a smoker. The watch-face chip and complications
update once a minute. A reading counts as stale after 2 minutes with nothing
heard. The service stops by itself after 30 minutes with no Combustion devices
heard, or you can stop it from Setup.

### Momentum arrows

Readings are averaged into 5-second buckets. The arrow comes from the
least-squares slope over the last 3 minutes, so flare-ups don't make it
flicker. The rate is shown under each number.

| | Core | Smoker / ambient |
|---|---|---|
| ↑ orange | rising ≥ 0.15 °F/min | rising ≥ 0.5 °F/min |
| ↓ blue | falling ≥ 0.15 °F/min | falling ≥ 0.5 °F/min |
| → grey | steady (e.g. the stall) | steady |

Once an arrow shows, it stays until the slope falls below half the threshold.
Arrows appear after about 45 s of data, and disappear when a device hasn't been
heard for 60 s (the number then turns grey).

### Graph history

Each line saves one point per 30 seconds (the average of that window) to
`files/history.bin`. The file is rewritten every minute, kept for 24 hours, and
survives restarts. The graph only covers the time the watch has been listening.
"Cook" starts at the first reading after any silence longer than 3 hours, so
yesterday's cook doesn't appear. A signal loss longer than 2 minutes shows as a
break in the line. To wipe the history: **Setup → Devices → Clear graph history**.

### Alarms

Each gauge (left and right) and each probe's ambient sensor (probes 1–4) can
have a **high** and a **low** limit. Long-press any page, or go to Setup →
Alarms. Turn the bezel or tap −/+ to change the value (5 °F steps), then tap
Set.

An alarm only goes off when the temperature is past its limit **and still
heading that way**:

- a high alarm needs the temperature over the limit with a rising arrow;
- a low alarm needs it under the limit with a falling arrow.

So a smoker that's over its high but already coming back down stays quiet.
When an alarm goes off, the watch vibrates (its own pattern: two quick taps then two long buzzes, using alarm
vibration so it still comes through when notifications are silenced) and
shows an alert. It repeats every 30 s until you tap **OK**, which quiets it
for 10 minutes, or until the condition clears. If it's still going after the
10 minutes, it buzzes again. **Turn alarm off** clears that limit. Limits
show under each temperature ("Lo 225 · Hi 275") and turn red (high, too hot) or blue (low, too cold) while going off.
Alarms work in demo mode too, which is an easy way to try them.

Each probe also has a **done temp** for its core (hold the probe page →
Done temp; it starts at 203°, or comes from the cut you pick under Meat). It goes off when the core gets there, whichever
way the arrow points, and shows green. **OK** keeps it quiet until the core
drops 5° below, which is what happens when you move the probe into the next
brisket, so it's ready to go off again for that one.

### Cook tracking: stall and finish estimates

Big cuts don't heat along one smooth curve, so the probe page follows the
phase of the cook instead of giving one finish time from the start:

| Status line | Meaning |
| --- | --- |
| Stall zone ~2:15 PM | Heating up; when the core should reach about 149°, where big cuts usually stall. |
| In the stall zone | Past 149° and still climbing, not stalled yet: no honest finish time yet. |
| Stalled 2h 10m | Core flat (under ~6°/hour) between 140° and 180° with the smoker hot. "35m+" means the probe went into meat that was already stalling. |
| Stall breaking · 2h 40m | The **surface** sensor is climbing while the core still isn't: the bark has set (or it was wrapped). |
| 203° ~9:30 PM | Climbing again: when the core should reach the done temp. |
| Done at 8:55 PM | The core reached the done temp. |

Estimates use Newton's law of heating (the core climbs in proportion to how
far below the smoker it is, so it slows as it closes in), fitted to the last
half hour and rounded to 5 minutes. A done temp under 185° (chicken, pork
loin) is treated as a small cut: it estimates straight to done. A core that
flattens because the smoker cooled down is not called a stall. A sudden drop
in the core (the probe pulled out or moved to another piece of meat) starts a
new cook for that probe. The probe page also shows the surface temperature,
and the probe graph draws it.

**Hold a probe page** (or its row in All temps) for that probe's screen:

- **Meat**: the cut (brisket, pork butt, ribs, chicken, other) and its raw
  weight in pounds. It shows in the page title and stays on that probe until
  you change it, so moving a probe to the next brisket of about the same size
  needs nothing. Picking a different cut sets the done temp (203° brisket and
  pork butt, 198° ribs, 165° chicken); re-picking the same cut keeps a done
  temp you changed by hand.
- **Wrapped**: tap when you wrap it (tap again to undo). It counts for the
  cook on that probe right now, so the next brisket starts unwrapped. The
  status line says "Stalled 2h 10m · wrapped".
- The probe's done temp and ambient high/low alarms.

**Past cooks** (Setup → Past cooks) keeps each cook the watch saw from start
to finish: the probe went into fridge-cold meat (under 59°), cooked for an
hour or more, and got past 140°. A probe moved into meat that was already
cooking starts warm, so that cook isn't saved, and nothing from before v1.11
was installed is saved either. Each saved cook has its graph, the meat and
weight, when it was wrapped, stall length and temperature, finish time and
average smoker temperature. A cook saved without its meat set can be labelled
afterwards (Meat on its screen), and any cook can be deleted.
These are the start of the data for better estimates later ("your briskets
stall 3–5 hours at 250°").

### Which probe is "1"? Which gauge is "left"?

- **Probes**: the names you give probes in the Combustion app ("#1"…"#4")
  are stored only in that app. They aren't in the probe's broadcast or in any
  readable setting. Each probe does broadcast an ID number, and the probe pages
  use it until you say otherwise, but it often doesn't match the names. Fix it
  once in **Setup → Devices**: tap a probe, then pick **#1–#4** on the "Which
  probe is this?" screen. Match each probe using the core / ambient
  temperatures shown on its row. The watch remembers each choice by serial
  number. "Use its probe ID" goes back to the broadcast number; "Hide" keeps a
  probe off the pages.
- **Gauges**: the names you set in the Combustion app ("left ggg", "right
  ggg") are stored only in that app, so they can't be read over Bluetooth. The
  first gauge heard becomes LEFT and the second RIGHT. If they come out
  backwards, use **Setup → Swap left ⇄ right** once; the watch remembers it by
  serial number.

## Install on the watch

1. On the watch, turn on developer options: **Settings → About watch →
   Software information**, then tap **Software version** five times.
2. In **Settings → Developer options**, turn on **ADB debugging** and
   **Wireless debugging**. The watch and your PC must be on the same Wi-Fi.
3. Tap **Wireless debugging → Pair new device**, then on the PC:
   ```bash
   adb pair <ip>:<pairing-port> <code>
   adb connect <ip>:<port>       # the port shown on the Wireless debugging screen
   ```
   If the watch drops Wi-Fi, Android turns Wireless debugging off. Turn it back
   on, then `adb connect` again: the IP and port will probably have changed,
   but you don't need to pair again.
4. Build and install:
   ```bash
   BBQ_WATCH=<ip>:<port> ./build.sh install
   ```
   (`./build.sh apk` only builds, to `~/bbq-watch.apk`.)
5. Open **BBQ Watch** on the watch and allow **Nearby devices** and
   **Notifications**.
6. To add a complication: long-press the watch face → **Customize** → tap a
   complication slot → **BBQ Watch** → Smoker left gauge / Smoker right gauge / Both smoker gauges.

**Setup → Demo data** shows fake readings marked "DEMO", including a
3-hour cook already in the graphs, so you can check the screens without a fire. Your real assignments are not changed.

## Development

```bash
./build.sh test    # 40 JVM unit tests (parser, trends, assignments, history) + 14 screenshot renders
```

The screenshot tests use Robolectric to render every page at the Watch 5 Pro's
450×450 round size into `app/build/screenshots/`, with no emulator.

| Path | What |
|---|---|
| `protocol/CombustionAdvertising.kt` | Packet decoders. Probe/repeated probe: uint32 serial, 8 × 13-bit temps (×0.05 − 20 °C), virtual core/ambient. Gauge (product type 3): 10-char serial, 13-bit temp (×0.1 − 20 °C), sensor-present/low-battery flags. |
| `trend/TrendTracker.kt` | Momentum: buckets, regression, hysteresis |
| `data/HistoryLog.kt` | 30 s graph history, persistence, cook-session detection |
| `ui/Graph.kt` | Graph screen: chart drawn on a Compose Canvas, range switching |
| `data/BbqModel.kt` | Devices heard, staleness, left/right and slot assignments (plain Kotlin, no Android) |
| `data/BbqRepository.kt` | Process-wide state and preferences |
| `ble/CombustionScanner.kt` | BLE scan, filtered in hardware on vendor ID 0x09C7; live while on screen, low-power + 20 s hardware batches in the background |
| `service/MonitorService.kt` | Foreground service, ongoing activity, idle stop |
| `complication/` | Watch-face complications |
| `ui/` | Compose for Wear OS screens |

Protocol references: [combustion-documentation](https://github.com/combustion-inc/combustion-documentation)
(`probe_`, `meatnet_node_` and `gauge_ble_specification.rst`), cross-checked
against [combustion-android-ble](https://github.com/combustion-inc/combustion-android-ble).

Toolchain: JDK 17, Android SDK, AGP 8.13, Kotlin 2.2.21, Wear Compose
Material 3 1.5. `build.sh` looks for the JDK at `~/jdk/jdk-17.0.19+10` and the
SDK at `~/Android/Sdk`; set `BBQ_JDK` and `ANDROID_HOME` to point elsewhere.

## Forking it for your own setup

The code assumes my hardware. These are the main places to change for yours:

- **App ID**: `applicationId` in `app/build.gradle.kts` is
  `dev.kirk.bbqwatch`. Change it to your own before the first install. If you
  change it later, the watch treats it as a different app, and it starts
  without the old one's settings, alarms and cook history.
- **Devices**: exactly two gauges (left and right) and four probe pages
  (`PROBE_SLOTS` in `data/BbqModel.kt`).
- **Watch**: the layouts are sized and screenshot-tested for the Watch 5 Pro's
  450×450 round screen. `minSdk` is 30 (Wear OS 3).
- **Signing**: the release build is signed with the local debug key, which is
  fine for sideloading onto your own watch. Use a real keystore if you
  distribute it, and keep that keystore out of git.

## License

Copyright Kirk Spencer. Licensed under the
[PolyForm Noncommercial License 1.0.0](LICENSE.md).

- **Allowed:** using, changing and sharing the code (including forks) for
  noncommercial purposes: personal use, hobby projects, study and research,
  and use by charities, schools, and public research or government bodies.
- **Not allowed:** any commercial use, such as selling the app or anything
  built from it, or using it in a business.
- **If you share a copy or a fork**, include the license (or its URL) and the
  `Required Notice:` line at the top of [LICENSE.md](LICENSE.md).
- **No warranty.** The software comes as is.

This is a source-available license, not an OSI-approved open-source license.
