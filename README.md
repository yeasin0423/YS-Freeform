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
- **Window controls.** Move, resize, minimize, restore, maximize, close, and back.
- **Rotation aware.** The virtual display and the miniature are resized when the app or the
  device changes orientation.
- **Sidebar launcher.** A sidebar with an app picker opens apps directly in freeform.
- **Standalone service.** Registers its own `ys_freeform` Binder service, so it can coexist
  with a freeform service shipped by the ROM.

### Window gestures

| Target | Action |
| --- | --- |
| Top bar / middle bar | Drag to move the window |
| Bottom-left corner | Drag to resize |
| Bottom-right corner | Drag to resize |
| Bottom-left button | Tap to close |
| Bottom-left button | Long-press to maximize on the main display |
| Bottom-right button | Tap to go back |
| Bottom-right button | Long-press to minimize into the live miniature |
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
3. Download the `ys-freeform-magisk` artifact after the run completes.

The workflow builds the core app, the Zygisk system-server module, and the sidebar, then
packages them with `scripts/package-module.sh` into `YS-Freeform-Magisk.zip` and publishes a
SHA-256 checksum.

## Installation

1. Download `YS-Freeform-Magisk.zip`.
2. Flash it in Magisk, APatch, or KernelSU.
3. Reboot.
4. Open the **YS-Freeform Sidebar** app and enable the sidebar.
5. Grant the overlay permission if prompted.

The module installs the APKs under `/system/priv-app/`, copies the system-server dex to
`/data/system/ys_freeform/freeform.dex`, and registers its Zygisk native library.

## Uninstallation

Remove the module in Magisk / APatch / KernelSU and reboot. The installed APKs and the Zygisk
library are removed with the module. If you also want to remove runtime state, delete
`/data/system/ys_freeform/` and `/data/adb/ys-freeform.log`.

## Known limitations

- **Platform signing is not available.** The APKs are debug-signed. Signature permissions
  shared between the core and sidebar apps work because both use the same key, but
  privileged permissions that require the platform certificate are not granted.
- **`INTERACT_ACROSS_USERS` may be unavailable.** The sidebar degrades to the current user
  when the permission is not granted.
- **Secure-content listener is optional.** It is registered reflectively and skipped on
  builds that do not expose `DisplaySecureContentListener`.
- **Android 16 reflection assumptions.** `ZygoteMain` reads `DisplayManagerService` fields
  (`mSyncRoot`, `mContext`, `mHandler`, `mDisplayDeviceRepo`, `mLogicalDisplayMapper`,
  `mUiHandler`, `mFlags`). These match AOSP Android 16 but are not guaranteed on every OEM
  build.

## Troubleshooting

- Check `/data/adb/ys-freeform.log` for module startup messages.
- Check `/data/system/ys_freeform/ys-freeform.log` for system-server messages. The log is
  truncated at every boot.
- Check `logcat` for the `YS-Freeform/` tag.
- If the module does not activate, confirm Zygisk is enabled and the device is ARM64.
- If the sidebar does not start, confirm the overlay permission is granted.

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
