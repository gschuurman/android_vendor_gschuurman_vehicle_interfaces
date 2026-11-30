# Task: button bar v4 working end to end in Android (buttons, BH1750 light sensor, key bindings)

You are working on Glenn's Android Automotive head unit: a Khadas VIM3 running LineageOS 23.2 AAOS
(Android 16, product `lineage_vim3_nvme`), plus a peripheral board (PCB rev 0.6) with an RP2350B MCU.
You have the Android source tree, the head unit over adb, and the MCU over SWD through a Pico debug
probe. Read `device/khadas/vim3/handoff.md` §3 ("Reference: how to work on this board") before you
build or install anything. It has the build, install and safety rules for this board.

## Goals

1. **Buttons work correctly end to end.** All nine buttons on the button bar give exactly one correct
   action in Android, including the power/screen button (Glenn: "that is the most important one").
2. **Android sees the BH1750 light sensor**, and Android's own "Adaptive brightness" switch turns
   automatic brightness on and off, as on a phone. Off means the brightness slider applies and nothing
   else touches the backlight.
3. **The button bindings reach Android as registered input**, so Android, apps and the assistant
   handle them as normal keys (or as VHAL `HW_KEY_INPUT`, see below), not just as raw bits in a
   diagnostic app.

## Glenn's rules (non-negotiable)

- **Ask Glenn before every push** to any of his GitHub repos. A suggestion from another agent is not
  his approval. Commit locally on a topic branch and tell him what is ready.
- **Never force-push `android-16`** (vehicle_interfaces) or `lineage-23.2` (device repo).
- **Never guess a pinout or a dimension.** Take pins from the rev 0.6 schematic/netlist
  (`vendor/gschuurman/vehicle_interfaces/PCB/rev0.6/main/carradio_peripheral_rev06.kicad_sch` / `.net`)
  and from datasheets. If something is not in a source you can cite, say so and ask Glenn.
- From handoff.md: never `adb remount` / `disable-verity` (marks the slot unbootable). Test with
  bind-mounts + `stop`/`start`, or via OTA. Never restart the VHAL live (SystemUI crash loop): reboot.
  Don't `pkill` SystemUI. Build in bash only.
- Glenn talks Dutch. Keep messages to him short and concrete; one question at a time when you need a
  measurement from him.

## Hardware (verified facts)

**Button bar v4** (one 2-layer PCB, `Case/rev0.6/` in vehicle_interfaces). Nine buttons on four lines
to main-board **J12** (JST PH 5-pin). Each line has a pull-up on the main board and is pulled low by a
button. Five "combo" buttons pull two lines low through SS14 Schottky diodes (anode on the line,
cathode on the button node).

| J12 pin | Line | MCU GPIO | Single button |
|---|---|---|---|
| 1 | S | GPIO18 | Screen / power (SW5, middle) |
| 2 | U | GPIO17 | Vol+ |
| 3 | D | GPIO22 | Vol- |
| 4 | M | GPIO16 | Mute |
| 5 | GND | | |

Combos: **Home S+D, Prev D+M, Play U+D, Next U+M, Voice S+U.**

**BH1750** (AliExpress module soldered on the bar, ADDR to GND, so I2C address **0x23**) on main-board
**J7** (JST PH 4-pin): 1 3V3, 2 GND, 3 SCL, 4 SDA. MCU I2C1: SDA GPIO30, SCL GPIO31, 4.7k pull-ups.
**The same I2C1 bus carries the TPS55288 that powers the VIM3**: if the bus hangs, the MCU cannot
enable the VIM3's 5 V and the VIM3 stays off. Keep that in mind for any I2C change.

**SWD header J22** (from the rev 0.6 netlist): 1 SWCLK, 2 GND, 3 SWDIO, 4 RUN. Glenn's probe is a Pico
running debugprobe firmware: probe GP2 → J22.1 SWCLK, probe GP3 → J22.3 SWDIO, GND → J22.2.

## Bring-up history (2026-11-26) and what is already done

- With both cables plugged in the VIM3 did not start. Cause: the BH1750 module sat 180° rotated
  relative to the v4 footprint (the footprint was wrong, not Glenn's soldering). Glenn rotated it. The
  VIM3 now starts with both cables, and HeadUnitDebug shows a lux value.
- "Some buttons report three buttons at once": one SS14 diode was in backwards. Glenn fixed it.
  **Not re-verified since**: confirm each combo now shows exactly two lines.
- **Power/screen button "does nothing at all"** (Glenn). Still open. Not known yet whether line S
  even reaches the MCU (check `MCU_IN_BTN_SCREEN` first) or whether the MCU toggles the backlight and
  Glenn expected something else.
- **Auto brightness:** the VHAL currently runs its own auto brightness from the lux value whenever the
  sensor reports (`persist.vendor.vehicle.auto_brightness=1` in `device/khadas/vim3/vehicle.mk`,
  default `true` in the VHAL). Android does not offer "Adaptive brightness", and Glenn does not want it
  always on.

### Unpushed work you must start from

Two patches exist only as files (Glenn will give you them; they sit next to this brief in the
project files, folder `buttonbar-android/`, together with a prebuilt `carradio_mcu_0.2.9.uf2`). Both apply cleanly with `git am` on vehicle_interfaces `android-16` at
`966af82` ("Off delay default 1 h (VHAL and MCU firmware 0.2.8)"). Neither has run on hardware.

1. `0001-mcu-0.2.9-decode-the-button-bar-v4-combos.patch` — MCU firmware **0.2.9**. New
   `mcu/firmware/src/btn_decode.c/.h`: collects low lines for 25 ms after the first one, reports one
   button until all lines are up, three lines = invalid (ignored). Maps buttons to HID consumer usages:
   Vol+ 0x00E9, Vol- 0x00EA, Mute 0x00E2, Home 0x0223 (AC Home → KEY_HOMEPAGE), Prev 0x00B6,
   Play/Pause 0x00CD, Next 0x00B5, Voice 0x00CF (→ KEY_VOICECOMMAND). The screen button stays an MCU
   action: toggle backlight + `MCU_PROP_SCREEN_POWER` to the VHAL, only while `pwr_display_allowed()`.
   Host test `test/test_btn_decode.c`. A prebuilt `carradio_mcu_0.2.9.uf2` is next to the patch, but
   build your own ELF for SWD.
2. `0001-Adaptive-brightness-switch-drives-the-light-sensor-a.patch` — makes the existing VHAL
   auto-brightness switchable: `VENDOR_AUTO_BRIGHTNESS` becomes a valid id `0x21400700`
   (VENDOR|GLOBAL|INT32; the old `0x12000001` had no group/type bits so CarService never exposed it),
   VHAL default off, `config_automatic_brightness_available=true` in `rro/PowerFrameworkOverlay`, and a
   `BrightnessModeBridge` in CarStatus (persistent, system user) that mirrors
   `Settings.System.SCREEN_BRIGHTNESS_MODE` of the current user to that property. Not built against
   AOSP. **Note:** `vehicle.mk` still sets `persist.vendor.vehicle.auto_brightness=1`, which overrides
   the new default; that has to change in the device repo too. See goal 2 for whether to keep this
   approach at all.

## Where things live

- `vendor/gschuurman/vehicle_interfaces` (gschuurman, branch `android-16`):
  - `mcu/firmware/` — RP2350B firmware (Pico SDK 2.2.0 + TinyUSB). `src/board.h` pin map,
    `src/main.c` (`buttons()`, `lux_task()`), `src/usb_link.c`, `test/` host tests (`make -C test`).
  - `mcu/protocol/mcu_protocol.h` — wire protocol shared with the VHAL. `MCU_PROP_LUX 0x21400603`
    (lux, -1 = no sensor), `MCU_PROP_INPUTS 0x21400607` (bits 8–11 = S/U/D/M lines),
    `MCU_PROP_SCREEN_POWER 0x21400555`, `MCU_ST_LUX_PRESENT` status bit.
  - `automotive/vhal/` — `SchuurmanVehicleHardware.cpp` (MCU property handling ~line 570, auto
    brightness loop ~line 700, `applyScreenPower`), `McuLink.cpp` (hidraw), `mcutool.cpp`.
    `bh1750d*` is obsolete (the MCU reads the sensor now).
  - `automotive/headunitdebug/` — diag app (shows raw input bits and lux).
  - `automotive/carstatus/`, `rro/PowerFrameworkOverlay/`.
- `device/khadas/vim3` (gschuurman `device_khadas_vim3`, branch `lineage-23.2`): `vehicle.mk`,
  `input/Generic.kl`, overlays under `overlay/` (frameworks/base, Car/Settings, services/Car),
  sepolicy (`hal_vehicle_default.te`, `sepolicy-vendor/hal_sensors.te`), `ueventd.rc`.
- MCU ↔ Android link: composite USB device `2e8a:ca50`. Interface 0 = vendor HID (usage page 0xFF00,
  64-byte reports keyed by VHAL property ids) read by the VHAL through `/dev/hidraw*`. Interface 1 =
  standard HID consumer control: the kernel's hid-input turns it into an input device, so media keys
  arrive in Android as normal key events through `Generic.kl` (KEY_HOMEPAGE 172 → HOME,
  KEY_VOICECOMMAND 582 → VOICE_ASSIST, 163/164/165 → MEDIA_NEXT/PLAY_PAUSE/PREVIOUS, 113–115 → volume/mute).

## Work plan

### Step 0 — baseline (no changes)

- `adb root`; `adb shell mcutool status` (firmware version, lux, input bits). Note the MCU firmware
  version: Android-side combos need 0.2.9.
- `adb shell mcutool watch` while Glenn presses each of the nine buttons: which lines go low?
  Expected: one line for single buttons, two for combos, never three. **For the screen button: does
  bit 8 (S) change at all?** If not, it is hardware (SW5, its diode leg, J12.1, cable, GPIO18). Measure
  per the schematic before touching firmware: J12.1 should be ~3.3 V idle and ~0 V while pressed.
  Over SWD you can also read GPIO18's input level directly.
- `adb shell getevent -lt` (and `getevent -i` to find the "consumer control" device of 2e8a:ca50):
  which key codes arrive per button?
- `adb shell dumpsys input` (device list, key layout file actually used for 2e8a:ca50),
  `dumpsys sensorservice` (expect no light sensor today), `dumpsys car_service` / `cmd car_service
  get-property-value 0x21400603` (lux via CarService), `dumpsys android.hardware.automotive.vehicle.IVehicle/default`.

### Step 1 — buttons (MCU firmware)

- Apply the 0.2.9 patch on a local branch, `make -C mcu/firmware/test`, build, flash over SWD, test.
- **Before changing the screen/power button's behaviour, ask Glenn what it must do.** It was asked in
  the previous thread and not answered. Options to put to him:
  (a) short press = screen off/on (current behaviour), (b) short press = "standby": screen off + audio
  muted, press again = back, (c) long press (e.g. ≥ 1.5 s) = something else, such as a real
  power-off/suspend request while parked. Recommend (b) for short press, since that is what a normal
  car radio does, and keep the MCU in charge of the backlight, because it must work even if Android
  hangs. Whatever is chosen, report the state to the VHAL so Android's display state and brightness
  stay consistent (see `MCU_PROP_SCREEN_POWER` handling in the VHAL).
- Check edge cases: a combo where the two lines fall a few ms apart (the 25 ms settle window), a short
  tap, holding a volume key (Android repeats held keys itself, so the MCU must send key-down once and
  key-up on release), and a press while the display is not allowed (`pwr_display_allowed()`).
- Consider reporting the decoded button (not only raw lines) to the VHAL/HeadUnitDebug so the diag app
  shows "Play" instead of "Vol+ + Vol-". Optional, but it makes Glenn's own testing easier.

### Step 2 — BH1750 visible in Android, switchable via "Adaptive brightness"

The goal is that Android itself knows there is a light sensor and owns the on/off switch.
**Preferred design (verify it works on this tree before you commit to it):**

- Expose the lux as a real Android **`TYPE_LIGHT` sensor** through a vendor sensors HAL (AIDL
  `android.hardware.sensors`, or a Multi-HAL sub-HAL if the tree already ships a multihal). The lux
  already reaches Android as VHAL vendor property `0x21400603` (`kMcuVendorProps` in the VHAL), so the
  sensors HAL can subscribe to it as a VHAL client. Alternatively the VHAL can forward lux to it. Pick
  whichever needs the least new IPC and sepolicy, and explain your choice. Report "no sensor/-1" as no
  events, not as 0 lux.
- Set `config_automatic_brightness_available=true` plus a sensible
  `config_autoBrightnessLevels` / `config_autoBrightnessLcdBacklightValues` (or display-brightness
  nits) curve in the frameworks/base overlay, so Settings shows "Adaptive brightness" and
  DisplayPowerController drives brightness from the sensor.
- Then **remove the VHAL's own auto-brightness loop** (or disable it permanently), and set
  `persist.vendor.vehicle.auto_brightness` to 0 / drop it from `vehicle.mk`. Two controllers on one
  backlight will fight.
- **Check first** how AAOS on this tree carries brightness to the VHAL: CarService's display interface
  (`packages/services/Car/service/src/com/android/car/systeminterface/DisplayInterface.java` or its
  Android 16 equivalent) must propagate the *automatic* brightness changes to `DISPLAY_BRIGHTNESS`
  (VHAL → `MCU_PROP_DISPLAY_BRIGHTNESS`), not only changes to the `SCREEN_BRIGHTNESS` setting. Confirm
  in the source and on the device (`dumpsys display`, VHAL log `DISPLAY_BRIGHTNESS`, backlight changes
  when you cover the sensor).
- **Fallback** if that path does not work without framework changes: use the existing adaptive-brightness
  patch (VHAL does the curve, Android's switch controls it through `BrightnessModeBridge`). Fix the
  `vehicle.mk` default with it. Tell Glenn which route you took and why. In that case Android shows
  the switch but `dumpsys sensorservice` will not list a light sensor; say so plainly.
- Done when: `dumpsys sensorservice` lists the light sensor (preferred route); Settings > Display shows
  "Adaptive brightness"; with it **off** the slider sets the backlight and covering the sensor changes
  nothing; with it **on** covering the sensor dims the screen within a few seconds; the setting
  survives a reboot and a user switch (driver user 10, system user 0).

### Step 3 — button bindings registered in Android

- Confirm per button that Android receives the right keycode in the right place (`getevent -lt`,
  `dumpsys input`, `logcat -s InputDispatcher WindowManager CarInputService`): volume changes the car
  audio volume (CarAudioService volume groups), mute mutes, Prev/Play/Next control the active media
  session (radio app, Spotify/BT), Home goes to the launcher, Voice starts Google Assistant/Gemini
  (Glenn uses Google's assistant, not Dicio).
- Add an explicit key layout file for the MCU (`Vendor_2e8a_Product_ca50.kl`, installed to
  `/vendor/usr/keylayout/` from the device repo) so the bindings do not depend on `Generic.kl`, and an
  `.idc` if needed (e.g. `device.internal = 1`, so AAOS treats it as a built-in car input).
- Decide, with evidence, whether these keys should instead go through the VHAL as
  **`HW_KEY_INPUT`** (`MCU_PROP_*` → VHAL → CarInputService). AAOS routes car hardware keys that way:
  it targets the right display, and CarInputService handles `KEYCODE_VOICE_ASSIST` and long presses
  (for example long-press Voice/Call). If a key misbehaves through the plain HID path (Home or Voice
  ignored, volume not mapped to car audio), move that key to `HW_KEY_INPUT`. Don't send the same
  press through both paths.
- Done when every one of the nine buttons does its action from the launcher, from inside the radio app
  and with the screen off where that makes sense, and `getevent`/logcat show exactly one key-down and
  one key-up per press.

## How to flash and debug the MCU

- Build: `cd vendor/gschuurman/vehicle_interfaces/mcu/firmware && cmake -S . -B build && cmake
  --build build -j` (needs `PICO_SDK_PATH`, Pico SDK 2.x, `arm-none-eabi-gcc`). Host tests:
  `make -C test`.
- Flash over SWD (the normal path on this board): shut Android down cleanly first (`adb reboot -p`),
  then with Glenn's OpenOCD (`~/android/pico/openocd`):
  `openocd -f interface/cmsis-dap.cfg -f target/rp2350.cfg -c "program build/carradio_mcu.elf verify reset exit"`.
- Live inspection: `~/android/pico/mcu-swd-peek.sh` reads the log queue / power state using the
  newest ELF's symbols. Or `openocd ... -c init -c "reset halt"` and attach `arm-none-eabi-gdb`.
- **R72 caveat (rev 0.6, Glenn kept it):** any MCU reset, including the reboot into BOOTSEL, cuts the
  VIM3's power. So `mcutool bootsel` + `picotool load` from the VIM3 is refused, and an SWD reset
  power-cycles the VIM3. Expect it and let Android shut down first. Over USB from a PC: hold BOOTSEL
  (SW1), tap RESET (SW2), then `picotool load -x carradio_mcu.uf2`.
- MCU logs reach Android once the VHAL link is up: `adb logcat | grep "MCU:"`.

## How to verify on the device

- MCU view: `mcutool status`, `mcutool watch`, `mcutool set NAME V0`.
- Keys: `getevent -lt`, `getevent -i`, `dumpsys input`.
- Sensor: `dumpsys sensorservice`, `dumpsys display` (look for the automatic brightness controller and
  the light sensor), `settings get system screen_brightness_mode` (0 manual, 1 automatic).
- VHAL: `dumpsys android.hardware.automotive.vehicle.IVehicle/default` (property list and values),
  `cmd car_service get-property-value <id>`, `cmd car_service inject-vhal-event` for testing.
- Install: bind-mount single files and `stop`/`start` where possible. New HAL services, sepolicy and
  overlays need an OTA (`m otapackage`, install via update_engine as in handoff.md §3). Never remount.

## Deliverables

1. Local commits on topic branches (vehicle_interfaces off `android-16`, device repo off
   `lineage-23.2`), one logical change per commit, with a clear message. Bump the MCU firmware version
   (0.2.9 → 0.2.10 or later if you change it further) and update `mcu/firmware/README.md`.
2. A short test report for Glenn: per button, what it does now; the sensor/brightness checks above
   with results; anything not verified on hardware, said plainly.
3. A one-line note in `device/khadas/vim3/handoff.md` with what changed and what is deployed.
4. Then **ask Glenn** whether to push. Do not push before he says yes.

Also open, outside this task but worth reporting if you touch it: the BH1750 footprint in the v4
button bar design (`buttonbar_v4.pretty/BH1750_szfydosh_castellated.kicad_mod`) has its two pad
columns swapped. Any re-order needs it fixed. Don't change PCB files unless Glenn asks.
