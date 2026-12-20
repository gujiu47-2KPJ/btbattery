# BtBattery — Bluetooth device battery in the Android notification shade

[**English**](README.en.md) | [中文](README.md)

A minimal Android app that puts the battery level of your Bluetooth accessories — stylus, earbuds, keyboard, mouse — into **persistent notifications**, with a per-device-type icon and the level drawn right into the icon.

Built and tested on a Lenovo Xiaoxin Pad Pro GT (TB710FU / Android 16 / ZUXOS). `minSdk 30`; should work on any Android 11+ device.

## What it looks like

```
Wireless device battery · 2
CIYINSO 100% · realme 100%
```

**The default is one combined notification** (`SINGLE_NOTIFICATION = true`): every device fits in a single
notification that takes **one** status bar slot. Expanding it lists one line per device, and the icon shows the
device type of the lowest battery.

With a single device it becomes "device name + detail" (`realme Buds T200` / `L 90% · R 90% · case 50%`).

> The Lenovo stylus is skipped by default, because the system already shows its battery (`com.lenovo.penservice`).
> See `BatteryService.SKIP_PEN`.

### When the status bar runs out of room

There are only about six icon slots and ordinary notifications push us out. Two moves, one to spend less, one to win more:

**Spend less**

- One combined notification: N devices take one slot (on by default). Set `SINGLE_NOTIFICATION = false` for one icon per device.
- Online devices whose level cannot be read (such as the single-connection keyboard) take **no slot** — they only appear
  as "not supported" lines in the expanded view.

**Win more**

- The channel uses `IMPORTANCE_HIGH`: when icons overflow, the system ranks by importance, so HIGH sits ahead of normal notifications.
- The icon carries information: it takes the shape of the **lowest** device, so the one about to die is the one you see.

## Four ways to read the level

Tried in order; the next one runs only if the previous fails.

| # | Path | Channel | Devices |
|---|---|---|---|
| 1 | Vendor SPP | RFCOMM `00001101-…` + TL protocol | realme / OPPO / OnePlus earbuds |
| 2 | Standard Battery Service | GATT `0x180F` / `0x2A19` | stylus, most BLE HID keyboards and mice |
| 3 | HID private protocol | BLE HID `0x2A4E` Feature Report | devices that need an active query (Inphic IN9) |
| 4 | **Fake HFP AG** | RFCOMM `0x111E` + Apple's private extension | **BR/EDR-only headsets (CIYINSO Mars Max)** |
| 5 | SPP channel probing | enumerate vendor RFCOMM channels | diagnostic only, off by default |

Path 5 is a **probe**: for a completely unknown device the app lists every non-standard RFCOMM channel,
tries to connect to each, and captures two seconds of raw bytes. `ProbeActivity` prints the result —
you need that data before you can write a parser.

### Protocol details

**realme TL protocol** (`RealmeBuds.java`, based on [realme-buds-control](https://github.com/madesh-ops/realme-buds-control), MIT)

```
frame:   AA <varint len> 00 00 <packet>      len = packet length + 2
packet:  <cmd u16LE> <seq u8> <len u16LE> <payload>
battery: cmd 0x0106 -> <count> (<type> <level|charging<<7>)…   type 1 left, 2 right, 3 case
reply:   cmd has bit 15 set; payload[0] is a status code (0 = success)
```

**Inphic IN9** (`HidVendor.java`, based on [InphicBatteryTray-IN9](https://github.com/MRXie-zf/InphicBatteryTray-IN9), MIT)

```
channel: Feature Report, report ID 0x0C, 33-byte frame
hello:   0C 01 F0 00 <seq> 01 01 FF     (write only)
query:   0C 01 20 00 <seq> 00 00        (write -> wait 10ms -> read back 33 bytes)
reply:   buf[2]==0x20 echo, buf[6]!=0 means valid
         buf[0x12]=level%  buf[0x13]=1 discharging / 2 charging  buf[0x15]=online
```

**AULA keyboards**: the official app reads the level from the system's standard Bluetooth battery service, so there is no private protocol — path 2 covers it.

**Fake HFP AG (Apple's private extension)** — `HfpAg.java`

BR/EDR-only headsets have neither LE nor GATT. Windows can show their battery because its Bluetooth stack
gets the level over HFP. You can walk that path yourself: connect to the headset's HFP AG channel, answer the
AT commands by the book, and let it believe the other side is an iPhone:

```
HF (headset) -> AG (us):  AT+XAPL=ABCD-1234-0100,10      (declare an Apple accessory)
AG (us)      -> HF:       +XAPL=iPhone,7                 (pretend to be an iPhone)
HF (headset) -> AG (us):  AT+IPHONEACCEV=1,1,9           (level bucket 9 = 100%)
```

The level is a 0..9 bucket, mapped to `(n+1)*10` percent. Measured on a CIYINSO Mars Max: `9 -> 100%`,
identical to what BatteryHub shows on Windows. This connection is separate from the system's own HFP link,
so audio playback is not disturbed.

> Why BLE HID can carry a Feature Report: the Report characteristic `0x2A4E` inside the HID service `0x1812` is the BLE equivalent of Windows' `HidD_SetFeature` / `HidD_GetFeature`, so frames reverse-engineered on Windows can be reused as-is.

## Build

No Gradle. `build.sh` drives the SDK tools directly (aapt2 → javac → d8 → zipalign → apksigner).

Requirements:

- JDK 17
- Android SDK: `build-tools;34.0.0` + `platforms;android-34`

Edit the three paths at the top of `build.sh`, then:

```bash
bash build.sh
# output: build/btbattery.apk
```

## Install

```bash
adb install -r build/btbattery.apk
adb shell pm grant com.gujiu.btbattery android.permission.BLUETOOTH_CONNECT
adb shell pm grant com.gujiu.btbattery android.permission.POST_NOTIFICATIONS
adb shell am start -n com.gujiu.btbattery/.MainActivity
```

The first launch asks for notification and Bluetooth permissions, then starts scanning paired devices. A foreground service stays resident, and it restarts itself on `BOOT_COMPLETED`.

**Boot auto-start is verified** (Lenovo ZUXOS / Android 16): after a reboot the service comes up by itself and the battery shows up in the shade, with no UI. `BootReceiver` only starts the service, and `MainActivity` sets `excludeFromRecents`, so it never appears in the recents list.

### Capsule text (pill) — 0.8.3

The floating pill at the top of the screen (see the Chinese README for details) can be restyled from the
"胶囊文字" card:

- **Font** (9 chips, two rows 5+4): default / bold / round / serif / mono / italic / **casual** / **narrow** / **custom** — pick a `.ttf / .otf / .ttc` file;
  it is copied into the app's private storage and restored after restarts (missing glyphs fall back per character).
- **Size = horizontal stretch only** (`scaleX = size / 11sp`): the glyph height and pill height stay unchanged,
  so the rounded capsule never grows taller.
- **Pill width follows the text**: while it fits (window ≤ 40% of screen width) the pill widens to fit with
  left/right padding and centers — text never gets clipped at the edges.
- **Over the cap it steps**: once the text is wider than the cap (about 2/5 of the screen, so the pill never
  covers the whole top bar) the window stops growing and the text pauses at the start → glides to the end →
  pauses → returns, looping back and forth.
- The long-press panel has two rows (opacity + size), kept in sync with the card.

### Main screen redesign — 0.8.4

`MainActivity` was rebuilt around the usual UI / interaction principles (Material 3 type hierarchy, NN/G 48dp
touch targets, Gestalt proximity, Fitts' law, Don't Make Me Think visual hierarchy):

- **Type roles**: Headline 26 / Title 17 / Body 14 / Label 12; spacing tokens 4/8/12/16/20/28; every touch target ≥ 48dp;
  the primary colour `#2E8B3D` is reserved for "selected / main action" only.
- **Cards**: 24dp radius, no stroke, elevation 1; device cards lay out in a responsive grid on wide screens (full width for a single device).
- **Unified UI font**: explicitly loads the system Noto Sans CJK SC so a tablet theme font (e.g. handwriting) or
  the system `font_scale` cannot hijack or enlarge the typography.
- **Capsule text card**: preview capsule on top (same width / scroll rule as the real pill), full-row size slider,
  9 font chips in two rows 5+4, opacity slider and the custom-font file name.
- **Low-battery thresholds**: 5% / 10% / 15% / 20% chips; the "headset-only threshold" row is collapsed by default and expands on tap —
  tapping the active headset chip again clears it back to "follow above".
- **Dark mode** follows the system automatically (cards, chart and buttons all switch).

### Diagnostics

```bash
# dump every GATT service / characteristic / readable value of a device
adb shell am start -n com.gujiu.btbattery/.ProbeActivity --es name realme --ei timeout 40
adb logcat -s BTPROBE

# other modes: --ei sdp 1 | --ei exp 1 | --ei at 1 | --ei auto 1 | --ei transport 1
```

### How scanning works

The early version walked every paired device and tried four paths sequentially. Half of the eight paired devices
were switched off, so each cost a six-second timeout and one round took about 50 seconds. It now does three things
(the idea comes from BatteryHub's `poll_collections`, which only touches devices with a live interface):

1. **Probe only what is online.** `BluetoothManager.getConnectedDevices()` plus HEADSET/A2DP profile proxies give
   the set of devices that are actually connected; offline ones are skipped instead of waited on.
2. **Probe in parallel.** One thread per device (fixed pool of six), so the round takes as long as the slowest device.
3. **Remember the working path.** The path that last succeeded for a device (TL / BAS / HID / HFP) is stored and tried
   first next time, so dead ends are not retried over and over.

Result: **50 s → 2.4 s** (eight paired devices, two online). Each round logs one line,
`scan 2384ms, online=3, shown=2`.

> `getConnectedDevices(HEADSET/A2DP)` returns nothing until the profile proxy is ready, and the proxy is async.
> Before it is ready, audio devices are probed anyway — otherwise a classic-only headset would be mistaken for offline.

### Device discovery

BatteryHub enumerates from the Windows device tree (it merges the classic and LE nodes of one device by container,
and still creates an entry with an unknown level for devices it has no driver for). Two things carry over here:

- **Deduplicate by MAC**: the classic and LE links of one device count as one device (realme is dual-mode, with A2DP
  and LE online at the same time).
- **List what cannot be read**: online devices without a level go into `UNREADABLE` and show "not supported" in the
  expanded view — no icon slot used, but you can still confirm the device was seen.

## Known limitations

- **Android 16 bundles multiple notifications from one app** into a single card (`AUTOGROUP`), so the status bar shows one icon. That is system behaviour and cannot be disabled by an app.
- Some ROMs hide notification icons in the status bar by default; enable them in the system settings.
- **A realme earbud accepts only one control connection at a time** — close realme Link on your phone, or the read fails.
- realme earbuds refuse a generic LE GATT connection, so the standard battery service is a dead end for them; only SPP works.
- Inphic protocols differ between generations (IN9 is an active Feature Report query, IN10 pushes Input Reports). Only IN9 is implemented.

### Devices that could not be read (so you don't repeat the work)

| Device | Symptom | Why |
|---|---|---|
| Cheap BLE membrane keyboard | has `0x180F/0x2A19`, but a third-party app cannot connect (`status=147` / no callback); the one successful attempt got `status=10` reading `0x2A19` | firmware allows a single GATT client and the system's HID host already holds the link |

Unless you root the device and capture HCI (`btsnoop_hci.log`), these levels are out of reach.

> The CIYINSO Mars Max was originally in this list too — no LE, GATT over BR/EDR returned 133, its vendor SPP
> channel was an echo, and the vendor AT broadcast stayed silent for 45s. It turned out to report over Apple's
> private HFP extension, which the "fake AG" path above now covers.

### Pitfall: `getBondedDevices()` returns empty

Seen on ZUXOS: the permission reports `granted=true` but `getBondedDevices()` returns zero devices, because the **UID-level AppOps is set to `ignore`** and overrides the package-level grant:

```bash
adb shell cmd appops get --uid <uid> BLUETOOTH_CONNECT     # Uid mode: ignore
adb shell cmd appops set --uid <uid> BLUETOOTH_CONNECT allow
```

Package-level `cmd appops set <pkg> ...` does not change the UID mode — you must pass `--uid`.

### Pitfall: clone space breaks launching

If the device has an app-clone / second user (e.g. user 900), `adb install` installs into both, the launcher shows a user picker, and `am start` reports `delivered to currently running top-most instance` while no process starts:

```bash
adb shell pm uninstall --user 900 <package>
adb shell am start --user 0 -n <package>/.MainActivity
```

## Privacy

- No network access, no data leaves the device.
- It only reads the battery level of already-paired devices; it never writes to them or changes settings.

## License

MIT. Protocol knowledge comes from the MIT projects listed above; the code here is a rewrite.
