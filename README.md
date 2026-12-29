<p align="center">
  <img src="docs/assets/logo.png" alt="YS-Freeform logo" width="144">
</p>

<h1 align="center">YS-Freeform</h1>

<p align="center">
  <strong>Real freeform windows on stock Android 16.</strong><br>
  Root-based Zygisk module · Virtual-display windowing · Magisk / KernelSU / APatch<br>
  No custom ROM. No LSPosed. No overlay-window substitution.
</p>

<p align="center">
  <a href="https://github.com/yeasin0423/YS-Freeform/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/yeasin0423/YS-Freeform/build.yml?branch=16.2&style=flat-square&label=build" alt="Build status"></a>
  <img src="https://img.shields.io/badge/version-4.6-blue?style=flat-square" alt="Version 4.6">
  <img src="https://img.shields.io/badge/Android-16-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 16">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-555555?style=flat-square" alt="ARM64">
  <img src="https://img.shields.io/badge/Root-Magisk%20%7C%20KernelSU%20%7C%20APatch-555555?style=flat-square" alt="Magisk, KernelSU and APatch">
  <img src="https://img.shields.io/badge/Injection-Zygisk-7F52FF?style=flat-square" alt="Zygisk injection">
  <img src="https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square" alt="GPL-3.0 license">
</p>

---

YS-Freeform is a standalone, root-based Android freeform windowing module. It runs on a stock
Android 16 build through Zygisk, without a custom ROM and without LSPosed.

It is derived from [LMOFreeform](https://github.com/LibreMobileOS/LMOFreeform), which in turn is
based on [Mi-Freeform](https://github.com/sunshine0523/Mi-FreeForm/). The original project was
integrated into a ROM as a privileged system application; this fork extracts the system-server
integration into a flashable Magisk / KernelSU / APatch module.

## ✨ Highlights

| | |
| --- | --- |
| **🪟 Real freeform windows** | Each window is backed by a real virtual display and rendered by the app itself. No overlay-window substitution is used. |
| **👌 Three-finger swipe up** | Swipe up with three fingers while using any app to move it into a floating window. Finger count, distance and time are configurable. |
| **🗕️ Live miniature minimize** | Minimizing shrinks the running app into a live, scaled-down copy of the same window. Tap the miniature to restore it, or drag it anywhere on screen. |
| **🎛️ Window controls** | Fixed-size windows with floating maximize, minimize and close buttons above the window, plus a move handle and a back button below it. |
| **🔄 Rotation aware** | The virtual display and the miniature are resized when the app or the device changes orientation. |
| **📱 Sidebar launcher** | A sidebar with an app picker opens apps directly in freeform. Its edge handle length and thickness are adjustable. |
| **🧩 Standalone service** | Registers its own `ys_freeform` Binder service, so it can coexist with a freeform service shipped by the ROM. |
| **📦 Normal user-app install** | The core and sidebar APKs are installed from the module as regular user apps, with no `system/` overlay mount. |

## 📋 At a glance

| | |
| --- | --- |
| **Platform** | Android 16, ARM64 |
| **Validated device** | Tecno Spark 8 Pro (KG8) on Android 16 QPR2 |
| **Root managers** | Magisk with Zygisk, APatch with Zygisk Next, or KernelSU with a Zygisk provider |
| **Injection** | Zygisk module loaded into `system_server` |
| **Module version** | 4.6 (versionCode 46) |
| **Apps** | `com.ys.freeform` (core), `com.ys.sidebar` (sidebar) |
| **Artifact** | `build/YS-Freeform-Magisk.zip` with unsigned release APKs |
| **Signing** | Both APKs must be signed with your own release key |
| **License** | GPL-3.0 |

## 🪟 Controls, gestures and sidebar

### Window controls

| Target | Action |
| --- | --- |
| Top-right buttons | Maximize, minimize, close (left to right) |
| Move handle, below the window in the middle | Drag to move the window |
| Back button, below the window on the right | Tap to go back |
| Miniature | Tap to restore, drag to move |

### Three-finger swipe up

While an app is open, swipe up with three fingers to pull it into a freeform window. The gesture is
enabled by default and can be tuned or turned off from the sidebar settings:

- **Fingers:** 2–4 (default 3)
- **Minimum swipe distance:** 40–300 dp (default 120 dp)
- **Maximum swipe time:** 200–2000 ms (default 700 ms)

### Sidebar launcher

The sidebar runs as a persistent handle attached to the screen edge. Tap the handle or swipe
inward from it to open the app picker, which docks flush against that edge and closes
immediately when you touch outside it. The panel's app icons have their own configurable size
and are capped to fit when the panel is narrow. Hold and drag the handle to reposition it. The handle's
touch window stays close to the drawn pill so taps on controls near the screen edge still reach
the app underneath. Inward swipes in the system back-gesture band beside the handle are caught by
the input filter and open the sidebar instead of navigating back. While a runtime permission
prompt is showing, the handle hides automatically so the prompt's Allow/Deny buttons stay
clickable, and it returns as soon as the prompt closes. The launcher's home screen has a gear that
opens its settings page.

From the sidebar settings page you can enable the sidebar, pin apps, and adjust the floating window
size, sidebar panel size, panel icon size, sidebar handle size and three-finger swipe gesture.
Sliders move in single-unit steps, update the displayed value while you drag, and save once the
drag ends; the `-` and `+` buttons next to a value adjust it by one unit.

## ⚙️ Configuration

Window size, sidebar handle size and gesture tuning are stored in Android's **`Settings.Global`**
provider, not in app-private data. The sidebar writes them with its `WRITE_SECURE_SETTINGS`
permission (granted at boot by `service.sh`), so code running inside `system_server` can read them
directly without a persistent Binder link.

| Setting | `Settings.Global` key | Default | Range |
| --- | --- | --- | --- |
| Floating window width | `ys_freeform_window_width_percent` | `60` (%) | 30–100% |
| Floating window height | `ys_freeform_window_height_percent` | `53` (%) | 20–95% |
| Sidebar panel width | `ys_freeform_panel_width_dp` | `60` dp | 50–120 dp |
| Sidebar panel height | `ys_freeform_panel_height_dp` | `150` dp | 120–500 dp |
| Sidebar panel icon size | `ys_freeform_panel_icon_size_dp` | `32` dp | 24–64 dp |
| Sidebar handle length | `ys_freeform_pill_height_dp` | `80` dp | 40–200 dp |
| Sidebar handle thickness | `ys_freeform_pill_thickness_dp` | `5` dp | 3–16 dp |
| Gesture launch toggle | `ys_freeform_gesture_enabled` | `1` (on) | `0` or `1` |
| Gesture finger count | `ys_freeform_gesture_pointers` | `3` | 2–4 |
| Gesture minimum distance | `ys_freeform_gesture_distance_dp` | `120` dp | 40–300 dp |
| Gesture maximum time | `ys_freeform_gesture_duration_ms` | `700` ms | 200–2000 ms |

Because these values live in the system settings provider, they survive app updates and reinstalls
until changed. Removing the module clears every `Settings.Global` key beginning with
`ys_freeform_` after Android has booted, so a reinstall starts from the built-in defaults.

The sidebar's own state lives in its app data: sidebar enabled and handle position are stored in
the `config` `SharedPreferences` file, and pinned apps are stored in the sidebar Room database
(`database.db`). Uninstalling the module clears both through `pm clear` and explicit removal of
the package data directories, so a reinstall starts without old sidebar state.

Inspect or reset the shared settings from a root shell:

```sh
settings list global | grep ys_freeform_

# Delete one setting; the server and sidebar fall back to the default.
settings delete global ys_freeform_window_width_percent

# Delete every YS-Freeform setting.
settings list global | while IFS='=' read -r key value; do
  case "$key" in
    ys_freeform_*) settings delete global "$key" ;;
  esac
done
```

You can also use **Settings → Reset to defaults** in the sidebar.

## 🧭 Architecture

| Component | Package | Role |
| --- | --- | --- |
| Core app | `com.ys.freeform` | Receives freeform launch requests and talks to the system service. Hosts the freeform window layout. |
| Sidebar app | `com.ys.sidebar` | Sidebar UI and app picker. |
| Service library | `com.ys.freeform` (AIDL) | Shared Binder interfaces. |
| System-server module | `com.ys.freeform.server` | Runs inside `system_server` through Zygisk. |
| Hidden API stubs | compile-time stubs | Framework declarations used only while compiling. |

The Zygisk module injects `ZygoteMain` into `system_server`. `ZygoteMain` intercepts the
registration of the `display` service, reflectively obtains the live `DisplayManagerService`,
loads the module dex, registers `YSFreeformDisplayAdapter`, and starts the `ys_freeform` Binder
service. Freeform windows are real virtual displays driven by `IYSFreeformUIService`.

## 📦 Installation

### Fresh install

1. Download and sign `YS-Freeform-Magisk.zip` as described in **Building and signing** below.
2. Flash it in Magisk, APatch, or KernelSU.
3. Reboot.
4. Open the **YS-Freeform Sidebar** app once, enable the sidebar, and configure it. You can also
   tap the module's **Action** button in your root manager to open the sidebar app.

### Migrating from the 3.x priv-app module

The frontend apps moved from privileged system apps to normal user apps, and the signing key
changes from the debug key to your release key, so old app data cannot be carried over.

1. Remove the old YS-Freeform module in Magisk / APatch / KernelSU.
2. Reboot.
3. Uninstall the old `com.ys.freeform` and `com.ys.sidebar` apps if they are still listed.
4. Flash the signed new module and reboot.
5. Open the sidebar app and configure it again.

### What the module does at boot

- Copies the system-server dex to `/data/system/ys_freeform/freeform.dex` and registers the
  Zygisk native library.
- Installs or updates `com.ys.freeform` from `apps/core.apk` and `com.ys.sidebar` from
  `apps/sidebar.apk` when missing or when the bundled APK differs from the installed one.
- Grants the `SYSTEM_ALERT_WINDOW` appop to both apps, and grants `WRITE_SECURE_SETTINGS` and
  `INTERACT_ACROSS_USERS` to the sidebar.
- Allows background execution and activity for the sidebar and adds it to the battery
  optimization whitelist (unrestricted battery usage).
- Starts the sidebar service as user 0. The `BOOT_COMPLETED` receiver remains as a secondary
  trigger, and the service is sticky.
- Prepends the current Zygisk injection status to the module description.

## 🛠️ Building and signing

### CI build

Builds are performed through GitHub Actions; no local Android SDK setup is required.

1. Push the repository to GitHub.
2. Open **Actions → Build YS-Freeform → Run workflow**.
3. Download the `ys-freeform-magisk` artifact after the run completes. It contains the single
   flashable file `YS-Freeform-Magisk.zip`; the workflow log prints its SHA-256 checksum.

The workflow builds release variants of the core app, the Zygisk system-server module, and the
sidebar, then packages them with `scripts/package-module.sh`. Only `YS-Freeform-Magisk.zip` is
published; no standalone APK artifact is uploaded.

The module contains two **unsigned release APKs**:

- `apps/core.apk`
- `apps/sidebar.apk`

The system-server APK is never shipped as an APK; only its dex, Zygisk native library, and
installer assets are packaged.

### Signing the APKs

Both APKs must be signed before flashing. Sign them with the **same key**, because the sidebar
uses the signature-level `com.ys.permission.START_FREEFORM` permission defined by the core app.
Keep the keystore safe: future updates must be signed with the same key to update in place.

Generate a release key once if you do not already have one:

```sh
keytool -genkeypair -keystore ys-freeform-release.jks -alias ysfreeform \
  -keyalg RSA -keysize 4096 -validity 10000
```

Unpack the module and sign both APKs:

```sh
unzip YS-Freeform-Magisk.zip -d ys-freeform

apksigner sign --ks ys-freeform-release.jks --ks-key-alias ysfreeform \
  --v4-signing-enabled false \
  --out ys-freeform/apps/core.apk.signed ys-freeform/apps/core.apk
mv ys-freeform/apps/core.apk.signed ys-freeform/apps/core.apk

apksigner sign --ks ys-freeform-release.jks --ks-key-alias ysfreeform \
  --v4-signing-enabled false \
  --out ys-freeform/apps/sidebar.apk.signed ys-freeform/apps/sidebar.apk
mv ys-freeform/apps/sidebar.apk.signed ys-freeform/apps/sidebar.apk
```

Verify that both APKs report the same certificate SHA-256 digest:

```sh
apksigner verify --print-certs ys-freeform/apps/core.apk
apksigner verify --print-certs ys-freeform/apps/sidebar.apk
```

Repack the module, keeping the `apps/` paths and executable bits on `*.sh` files:

```sh
cd ys-freeform
zip -r ../YS-Freeform-Magisk-signed.zip . -x '*.idsig'
```

The resulting zip can be renamed to `YS-Freeform-Magisk.zip` and flashed. If you repack on a
system that does not preserve Unix permissions (for example some Windows tools), make sure all
`*.sh` files remain executable.

## 🩺 Module status and logs

`module.prop` is reset to its clean description during early boot and then updated by `service.sh`
after boot. Like HMA-OSS, the runtime status is prepended in brackets so the short module
description stays visible, for example
`[✅ Zygisk injected — YS-Freeform is working] Standalone YS-Freeform freeform windowing for Android 16`:

- `✅ Zygisk injected — YS-Freeform is working` — the system-server adapter and Binder service
  initialized successfully.
- `❌ Zygisk is not enabled` — no enabled Zygisk provider was detected.
- `❌ Zygisk is enabled but injection failed` — an enabled Zygisk provider was detected, but the
  success marker was not written.

The success marker is `/data/system/ys_freeform/zygisk-injected`, written only after the
system-server integration has fully initialized. Provider detection is best-effort and recognizes
Magisk's built-in Zygisk plus enabled Zygisk Next, ReZygisk, and NeoZygisk modules.

### Logs

- `/data/adb/ys-freeform.log` — module startup, APK install, permission and auto-start messages.
  Restricted to root (`0600`) and truncated every boot.
- `/data/system/ys_freeform/ys-freeform.log` — system-server messages. Restricted to `system`
  (`0600`) and truncated at every boot.
- `logcat` — filter by the `YS-Freeform/` tag.

## 🧯 Troubleshooting

- If the module description says Zygisk is not enabled, confirm your Zygisk provider is enabled and
  the device is ARM64.
- If the module description says injection failed, check the system-server log and `logcat` for
  `ZygoteMain` errors and confirm Zygisk is injecting into `system_server`.
- If the APKs do not install, check `/data/adb/ys-freeform.log` for a `pm install` error such as a
  signature mismatch, then uninstall the old `com.ys.freeform` and `com.ys.sidebar` apps and reboot.
- If the sidebar does not start, confirm it is not battery-restricted, the overlay appop is
  granted, and check `/data/adb/ys-freeform.log` for `am start-service` output.

## 🗑️ Uninstallation

Remove the module in Magisk / APatch / KernelSU and reboot. When the root manager runs the module's
`uninstall.sh`, it installs a deferred cleanup script at
`/data/adb/service.d/ys-freeform-cleanup.sh`. The root manager runs that script later in the same
boot after Android has started, so the package service is ready before the script:

- force-stops and uninstalls `com.ys.sidebar` and `com.ys.freeform`,
- clears both packages with `pm clear` and removes their `/data/data`, `/data/user/0` and
  `/data/user_de/0` directories, including the sidebar `config` preferences and Room database,
- removes both apps from the battery whitelist,
- deletes every `Settings.Global` key beginning with `ys_freeform_`,
- deletes `/data/system/ys_freeform` and `/data/adb/ys-freeform.log`.

The cleanup script and its temporary `/data/adb/ys-freeform-uninstall.log` are removed once both
packages are gone; if a package could not be removed, the script stays in `service.d` and retries on
the next boot. Installing the module again cancels any pending cleanup script, so it cannot remove
a fresh install on boot.

Some root managers do not run `uninstall.sh`. In that case, clean up manually from a root shell and
reboot:

```sh
pm uninstall --user 0 com.ys.sidebar
pm uninstall --user 0 com.ys.freeform
pm clear --user 0 com.ys.sidebar 2>/dev/null || true
pm clear --user 0 com.ys.freeform 2>/dev/null || true
rm -rf /data/data/com.ys.sidebar /data/data/com.ys.freeform \
  /data/user/0/com.ys.sidebar /data/user/0/com.ys.freeform \
  /data/user_de/0/com.ys.sidebar /data/user_de/0/com.ys.freeform
dumpsys deviceidle whitelist -com.ys.sidebar >/dev/null 2>&1 || true
dumpsys deviceidle whitelist -com.ys.freeform >/dev/null 2>&1 || true

settings list global | while IFS='=' read -r key value; do
  case "$key" in
    ys_freeform_*) settings delete global "$key" ;;
  esac
done

rm -rf /data/system/ys_freeform /data/adb/ys-freeform.log
rm -f /data/adb/service.d/ys-freeform-cleanup.sh /data/adb/ys-freeform-uninstall.log
```

## ⚠️ Known limitations

- **User signing is required.** The APKs inside the module are unsigned release builds. Both must
  be signed with the same key, and the module cannot install them until that is done.
- **The apps are not privileged.** They run as normal user apps. `INTERACT_ACROSS_USERS_FULL` is
  not requested; the sidebar degrades to the current user when `INTERACT_ACROSS_USERS` is
  unavailable.
- **Module status is best-effort.** Unrecognized Zygisk providers are reported as not enabled when
  injection did not succeed; the success marker is authoritative for a working install.
- **Root hiding is outside the module.** YS-Freeform ships no `system/` overlay, which removes its
  module mount traces. Remaining root, APatch, Zygisk, or mount traces from other components are not
  hidden by this module; use HMA or your root manager's own features for package hiding. The module
  does not add package-hiding or native file-hiding hooks.
- **Secure-content listener is optional.** It is registered reflectively and skipped on builds that
  do not expose `DisplaySecureContentListener`.
- **Android 16 reflection assumptions.** `ZygoteMain` reads `DisplayManagerService` fields
  (`mSyncRoot`, `mContext`, `mHandler`, `mDisplayDeviceRepo`, `mLogicalDisplayMapper`, `mUiHandler`,
  `mFlags`). These match AOSP Android 16 but are not guaranteed on every OEM build.

## 🗂️ Project layout

```text
app/                       core app (com.ys.freeform)
sidebar/                   sidebar launcher app (com.ys.sidebar)
freeform-server/           system_server Zygisk module, window UI and module assets
service/                   shared AIDL interfaces
hidden-api/                compile-time framework stubs
scripts/package-module.sh  builds the flashable module zip
docs/assets/               README artwork
.github/workflows/         manual GitHub Actions build
```

## 💛 Credits

- [LMOFreeform](https://github.com/LibreMobileOS/LMOFreeform) — the upstream project this fork
  extracts from.
- [Mi-Freeform](https://github.com/sunshine0523/Mi-FreeForm/) by sunshine0523 — the original
  project LMOFreeform is based on.
- The LibreMobileOS Foundation and YS-Freeform contributors.

## 📄 License

```
Copyright (C) 2021-2023  sunshine0523
Copyright (C) 2024 The LibreMobileOS Foundation
Copyright (C) 2026 YS-Freeform contributors

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.
```
