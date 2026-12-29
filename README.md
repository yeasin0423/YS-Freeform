<p align="center">
  <img src="docs/assets/logo.png" alt="YS-Freeform logo" width="144">
</p>

<h1 align="center">YS-Freeform</h1>

<p align="center">
  <strong>Real freeform windows on stock Android 16.</strong><br>
  Root-based Zygisk module · Magisk / KernelSU / APatch · No custom ROM or LSPosed
</p>

<p align="center">
  <a href="https://github.com/yeasin0423/YS-Freeform/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/yeasin0423/YS-Freeform/build.yml?branch=16.2&style=flat-square&label=build" alt="Build status"></a>
  <img src="https://img.shields.io/badge/version-4.6-blue?style=flat-square" alt="Version 4.6">
  <img src="https://img.shields.io/badge/Android-16%20QPR2-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 16 QPR2">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-555555?style=flat-square" alt="ARM64">
  <img src="https://img.shields.io/badge/Root-Magisk%20%7C%20KernelSU%20%7C%20APatch-555555?style=flat-square" alt="Magisk, KernelSU and APatch">
  <img src="https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square" alt="GPL-3.0 license">
</p>

---

YS-Freeform is a standalone, root-based freeform windowing module for stock Android 16 QPR2. It
injects a Zygisk system-server module and installs its UI as regular user apps — no custom ROM,
LSPosed, privileged install, or overlay-window substitution.

It is derived from [LMOFreeform](https://github.com/LibreMobileOS/LMOFreeform), which is based on
[Mi-Freeform](https://github.com/sunshine0523/Mi-FreeForm/).

## ✨ Features

- **Real freeform windows** backed by virtual displays, with floating maximize, minimize, close,
  move and back controls.
- **Three-finger swipe up** to move the current app into a floating window (configurable finger
  count, distance and timeout).
- **Live miniature minimize**: the running app shrinks into a scaled-down live window that can be
  tapped to restore or dragged anywhere.
- **Sidebar launcher** with a docked app panel, adjustable handle length/thickness, adjustable icon
  size and a settings entry from the launcher home screen.
- **Live settings** stored in `Settings.Global`, with sliders that update while dragging and save
  once on release. Defaults: window 60% × 53%, panel 60 × 150 dp, icon 32 dp.
- **Rotation aware** windows and miniature.

## 📋 Requirements

| | |
| --- | --- |
| Platform | Android 16 QPR2, ARM64 (validated on Tecno Spark 8 Pro / KG8) |
| Root manager | Magisk with Zygisk, APatch with Zygisk Next, or KernelSU with a Zygisk provider |
| Apps | `com.ys.freeform` (core) and `com.ys.sidebar` (sidebar) |
| Signing | Both release APKs must be signed with the same key |

## 📦 Installation

1. Download the `ys-freeform-magisk` artifact from **Actions → Build YS-Freeform → Run workflow**.
2. Sign both unsigned APKs inside `YS-Freeform-Magisk.zip` with the same key (see below).
3. Flash the signed zip in Magisk, APatch or KernelSU, then reboot.
4. Open **YS-Freeform Sidebar** once (or tap the module's **Action** button), enable the sidebar and
   configure it.

**Upgrading from the 3.x priv-app module:** remove the old module, reboot, uninstall the old
`com.ys.freeform` and `com.ys.sidebar` apps if still present, then flash the signed 4.6 module.

## 🛠️ Build and sign

The manual GitHub Actions workflow builds release variants of the core app, system-server module
and sidebar, then packages `build/YS-Freeform-Magisk.zip`. The zip contains two **unsigned** APKs:
`apps/core.apk` and `apps/sidebar.apk`. The system-server code ships only as dex and native library.

Sign both APKs with the same key:

```sh
keytool -genkeypair -keystore ys-freeform-release.jks -alias ysfreeform \
  -keyalg RSA -keysize 4096 -validity 10000

unzip YS-Freeform-Magisk.zip -d ys-freeform

for apk in core sidebar; do
  apksigner sign --ks ys-freeform-release.jks --ks-key-alias ysfreeform \
    --v4-signing-enabled false \
    --out "ys-freeform/apps/$apk.apk.signed" "ys-freeform/apps/$apk.apk"
  mv "ys-freeform/apps/$apk.apk.signed" "ys-freeform/apps/$apk.apk"
done

apksigner verify --print-certs ys-freeform/apps/core.apk
apksigner verify --print-certs ys-freeform/apps/sidebar.apk
```

Repack, keeping executable bits on the `*.sh` files:

```sh
cd ys-freeform
zip -r ../YS-Freeform-Magisk-signed.zip . -x '*.idsig'
```

## 🚀 What the module does at boot

- Registers the Zygisk library and loads the system-server dex into `system_server`, exposing the
  `ys_freeform` Binder service and `YSFreeformDisplayAdapter`.
- Installs or updates `core.apk` and `sidebar.apk` when missing or changed.
- Grants the overlay appop to both apps and `WRITE_SECURE_SETTINGS` / `INTERACT_ACROSS_USERS` to the
  sidebar, allows background execution, whitelists it from battery optimization and starts its
  service.

## 🩺 Status and logs

The module description shows the runtime status followed by the module description, for example:

`[✅ Zygisk injected — YS-Freeform is working] Standalone freeform windowing for Android 16 QPR2`

Other statuses are `❌ Zygisk is not enabled` and `❌ Zygisk is enabled but injection failed`. The
success marker is `/data/system/ys_freeform/zygisk-injected`.

Logs (truncated every boot):

- `/data/adb/ys-freeform.log` — module startup, APK install, permissions and service start.
- `/data/system/ys_freeform/ys-freeform.log` — system-server messages.
- `logcat` — filter by `YS-Freeform/`.

**Troubleshooting:** if the description reports Zygisk is not enabled, check your Zygisk provider
and ARM64 device. For injection or install failures, check the logs above and confirm
`com.ys.freeform` / `com.ys.sidebar` are not installed with a different signature.

## 🗑️ Uninstallation

Remove the module in your root manager and reboot. Its deferred cleanup script force-stops and
uninstalls both apps, clears their package data (including sidebar preferences and Room database),
removes battery whitelist entries, deletes all `ys_freeform_*` `Settings.Global` keys and removes
`/data/system/ys_freeform` and `/data/adb/ys-freeform.log`. Reinstalling before reboot cancels
pending cleanup.

## ⚠️ Notes

- Both APKs must be signed with the same key because the sidebar uses a signature-level permission
  from the core app.
- The apps run as normal user apps; `INTERACT_ACROSS_USERS` is optional.
- Zygisk provider detection is best-effort; unrecognized providers may report as not enabled when
  injection did not succeed.
- The module provides no package or file hiding. Use HMA or your root manager for root hiding.
- `ZygoteMain` uses Android 16 QPR2 framework internals and may not work on every OEM build.

## 💛 Credits and license

- [LMOFreeform](https://github.com/LibreMobileOS/LMOFreeform) and
  [Mi-Freeform](https://github.com/sunshine0523/Mi-FreeForm/) by sunshine0523.
- The LibreMobileOS Foundation and YS-Freeform contributors.

Licensed under **GPL-3.0**. Copyright (C) 2021–2023 sunshine0523, 2024 The LibreMobileOS
Foundation, 2026 YS-Freeform contributors.
