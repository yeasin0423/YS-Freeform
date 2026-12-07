# YS-Freeform

YS-Freeform is a standalone, root-based Android freeform windowing module derived from
[LMOFreeform](https://github.com/LibreMobileOS/LMOFreeform), which in turn is based on
[Mi-Freeform](https://github.com/sunshine0523/Mi-FreeForm/).

The original project is integrated into LibreMobileOS as a privileged system application.
This fork extracts the system-server integration into a Zygisk module so it can run on a
stock Android 16 GSI without a custom ROM.

> **Status: experimental.** The code is prepared for remote compilation and static review.
> It has not yet been validated on a physical device in this repository.

## Architecture

| Component | Package | Role |
| --- | --- | --- |
| Core app | `com.ys.freeform` | Receives freeform launch requests and talks to the system service. |
| Sidebar app | `com.ys.sidebar` | Sidebar UI and app picker. |
| Service library | `com.ys.freeform` (AIDL) | Shared Binder interfaces. |
| System-server module | `com.ys.freeform.server` | Runs inside `system_server` through Zygisk. |
| Hidden API stubs | `com.ys.freeform.hiddenapi` | Compile-time-only framework declarations. |

The Zygisk module injects `ZygoteMain` into `system_server`. `ZygoteMain` intercepts the
registration of the `display` service, reflectively obtains the live `DisplayManagerService`,
loads the module dex, registers `LMOFreeformDisplayAdapter`, and starts the
`lmo_freeform` Binder service. Freeform windows are real virtual displays, not overlay
windows.

The Binder service accepts calls from `system_server` and from the installed
`com.ys.freeform` / `com.ys.sidebar` packages. Display creation, resizing, and release are
restricted to `system_server`.

## Requirements

- ARM64 Android device (target: Tecno Spark 8 Pro, Android 16 GSI).
- Magisk with Zygisk enabled. KernelSU / KernelSU Next may work if Zygisk is available.
- Android 16 is the primary target. Older releases are not validated.
- No LSPosed dependency.

## Building

All builds are performed remotely through GitHub Actions. Do not build locally.

1. Push the repository to GitHub.
2. Open **Actions → Build YS-Freeform → Run workflow**.
3. Download the `ys-freeform-magisk` artifact after the run completes.

The workflow builds:

- `app` (core APK, debug-signed)
- `freeform-server` (Zygisk module ZIP)
- `sidebar` (sidebar APK, debug-signed)

It then merges the APKs and the Zygisk module into `YS-Freeform-Magisk.zip` and publishes a
SHA-256 checksum.

## Installation

1. Download `YS-Freeform-Magisk.zip`.
2. Flash it in Magisk (or KernelSU with Zygisk).
3. Reboot.
4. Open the **YS-Freeform Sidebar** app and enable the sidebar.
5. Grant the overlay permission if prompted.

The module installs the APKs under `/system/priv-app/` and copies the system-server dex to
`/data/system/ys_freeform/freeform.dex`.

## Uninstallation

Remove the module in Magisk/KernelSU and reboot. The APKs and
`/data/system/ys_freeform/` are removed with the module.

## Known limitations

- **Platform signing is not available.** The APKs are debug-signed. Signature permissions
  shared between the core and sidebar apps work because both use the same key, but
  privileged permissions that require the platform certificate are not granted.
- **`INTERACT_ACROSS_USERS` may be unavailable.** The sidebar degrades to the current user
  when the permission is not granted.
- **LibreMobileOS-specific secure-content listener.** The listener is registered
  reflectively and skipped on AOSP/GSI builds that do not expose it.
- **Android 16 reflection assumptions.** `ZygoteMain` reads `DisplayManagerService` fields
  (`mSyncRoot`, `mContext`, `mHandler`, `mDisplayDeviceRepo`, `mLogicalDisplayMapper`,
  `mUiHandler`, `mFlags`). These match AOSP Android 16 but are not guaranteed on every OEM
  build.
- **No local build validation.** The project has only been statically reviewed in this
  repository.

## Troubleshooting

- Check `/data/adb/ys-freeform.log` for module startup messages.
- Check `logcat` for `YS-Freeform/ZygoteMain` and `LMOFreeform/` tags.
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
