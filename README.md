# YS-Freeform

YS-Freeform is a standalone, root-based Android freeform windowing module. It runs on a stock
Android 16 build through Zygisk, without a custom ROM and without LSPosed.

It is derived from [LMOFreeform](https://github.com/LibreMobileOS/LMOFreeform), which in turn
is based on [Mi-Freeform](https://github.com/sunshine0523/Mi-FreeForm/). The original project
was integrated into a ROM as a privileged system application; this fork extracts the
system-server integration into a flashable Magisk / KernelSU / APatch module.

## Features

- **Real freeform windows.** Each window is backed by a real virtual display and is rendered
  by the app itself. No overlay-window substitution is used.
- **Live miniature minimize.** Minimizing shrinks the running app into a live, scaled-down
  copy of the same window. Tap the miniature to restore it, or drag it anywhere on screen.
- **Window controls.** Fixed-size windows with floating maximize, minimize and close buttons
  above the window, plus a move handle and a back button below it.
- **Rotation aware.** The virtual display and the miniature are resized when the app or the
  device changes orientation.
- **Sidebar launcher.** A sidebar with an app picker opens apps directly in freeform.
- **Standalone service.** Registers its own `ys_freeform` Binder service, so it can coexist
  with a freeform service shipped by the ROM.
- **Normal user-app install.** The core and sidebar APKs are installed from the module as
  regular user apps, with no `system/` overlay mount.

### Window gestures

| Target | Action |
| --- | --- |
| Top-right buttons | Maximize, minimize, close (left to right) |
| Move handle, below the window in the middle | Drag to move the window |
| Back button, below the window on the right | Tap to go back |
| Miniature | Tap to restore, drag to move |

## Architecture

| Component | Package | Role |
| --- | --- | --- |
| Core app | `com.ys.freeform` | Receives freeform launch requests and talks to the system service. Hosts the freeform window layout. |
| Sidebar app | `com.ys.sidebar` | Sidebar UI and app picker. |
| Service library | `com.ys.freeform` (AIDL) | Shared Binder interfaces. |
| System-server module | `com.ys.freeform.server` | Runs inside `system_server` through Zygisk. |
| Hidden API stubs | compile-time stubs | Framework declarations used only while compiling. |

The Zygisk module injects `ZygoteMain` into `system_server`. `ZygoteMain` intercepts the
registration of the `display` service, reflectively obtains the live `DisplayManagerService`,
loads the module dex, registers `YSFreeformDisplayAdapter`, and starts the `ys_freeform`
Binder service. Freeform windows are real virtual displays driven by
`IYSFreeformUIService`.

## Requirements

- ARM64 Android device. Validated on a Tecno Spark 8 Pro (KG8) running Android 16 QPR2.
- Magisk with Zygisk enabled, APatch with Zygisk Next, or KernelSU with a Zygisk provider.
- Android 16 is the primary target. Older releases are not validated.
- No LSPosed dependency.

## Building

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

## Installation

### Fresh install

1. Download and sign `YS-Freeform-Magisk.zip` as described above.
2. Flash it in Magisk, APatch, or KernelSU.
3. Reboot.
4. Open the **YS-Freeform Sidebar** app once, enable the sidebar, and configure it.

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
- Updates the module description with the current Zygisk injection status.

## Module status

`module.prop` is reset to its clean description during early boot and then updated by
`service.sh` after boot with one of these values:

- `✅ Zygisk injected — YS-Freeform is working` — the system-server adapter and Binder service
  initialized successfully.
- `❌ Zygisk is not enabled` — no enabled Zygisk provider was detected.
- `❌ Zygisk is enabled but injection failed` — an enabled Zygisk provider was detected, but the
  success marker was not written.

The success marker is `/data/system/ys_freeform/zygisk-injected`, written only after the
system-server integration has fully initialized. Provider detection is best-effort and
recognizes Magisk's built-in Zygisk plus enabled Zygisk Next, ReZygisk, and NeoZygisk modules.

## Uninstallation

Remove the module in Magisk / APatch / KernelSU and reboot. When the root manager runs the
module's `uninstall.sh`, it installs a deferred cleanup script at
`/data/adb/service.d/ys-freeform-cleanup.sh`. The root manager runs that script later in the
same boot after Android has started, so the package service is ready before the script
uninstalls `com.ys.sidebar` and `com.ys.freeform`, removes the sidebar from the battery
whitelist, and deletes `/data/system/ys_freeform` and `/data/adb/ys-freeform.log`. The cleanup
script and its temporary `/data/adb/ys-freeform-uninstall.log` are removed once both packages
are gone; if a package could not be removed, the script stays in `service.d` and retries on the
next boot.

Some root managers do not run `uninstall.sh`. In that case, clean up manually from a root shell
and reboot:

```sh
pm uninstall --user 0 com.ys.sidebar
pm uninstall --user 0 com.ys.freeform
rm -rf /data/system/ys_freeform /data/adb/ys-freeform.log
rm -f /data/adb/service.d/ys-freeform-cleanup.sh /data/adb/ys-freeform-uninstall.log
```

## Known limitations

- **User signing is required.** The APKs inside the module are unsigned release builds. Both
  must be signed with the same key, and the module cannot install them until that is done.
- **The apps are not privileged.** They run as normal user apps. `INTERACT_ACROSS_USERS_FULL`
  is not requested; the sidebar degrades to the current user when `INTERACT_ACROSS_USERS` is
  unavailable.
- **Module status is best-effort.** Unrecognized Zygisk providers are reported as not enabled
  when injection did not succeed; the success marker is authoritative for a working install.
- **Root hiding is outside the module.** YS-Freeform no longer ships a `system/` overlay, which
  removes its module mount traces. Remaining root, APatch, Zygisk, or mount traces from other
  components are not hidden by this module; use HMA or your root manager's own features for
  package hiding. The module does not add package-hiding or native file-hiding hooks.
- **Secure-content listener is optional.** It is registered reflectively and skipped on
  builds that do not expose `DisplaySecureContentListener`.
- **Android 16 reflection assumptions.** `ZygoteMain` reads `DisplayManagerService` fields
  (`mSyncRoot`, `mContext`, `mHandler`, `mDisplayDeviceRepo`, `mLogicalDisplayMapper`,
  `mUiHandler`, `mFlags`). These match AOSP Android 16 but are not guaranteed on every OEM
  build.

## Troubleshooting

- Check `/data/adb/ys-freeform.log` for module startup, APK install, permission, and
  auto-start messages. It is restricted to root (`0600`) and truncated every boot.
- Check `/data/system/ys_freeform/ys-freeform.log` for system-server messages. It is restricted
  to `system` (`0600`) and truncated at every boot.
- Check `logcat` for the `YS-Freeform/` tag.
- If the module description says Zygisk is not enabled, confirm your Zygisk provider is
  enabled and the device is ARM64.
- If the module description says injection failed, check the system-server log and `logcat` for
  `ZygoteMain` errors and confirm Zygisk is injecting into `system_server`.
- If the APKs do not install, check `/data/adb/ys-freeform.log` for a `pm install` error such
  as a signature mismatch, then uninstall the old `com.ys.freeform` and `com.ys.sidebar` apps
  and reboot.
- If the sidebar does not start, confirm it is not battery-restricted, the overlay appop is
  granted, and check `/data/adb/ys-freeform.log` for `am start-service` output.

## License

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
