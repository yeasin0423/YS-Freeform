# Agent guidance

- `YS-Freeform/` is the only writable project. `../Mi-Freeform/` is reference-only; never change it. Stay inside the workspace and do not clone repositories, alter Git config, push, or publish releases. The user authorizes local commits of changes made here so they can review them; never push.
- Never compile or run Gradle/build commands locally (including `./gradlew`, tests, or individual module tasks). Do static inspection only; builds are intended for manually triggered GitHub Actions, and agents must not trigger them.
- Treat YS-Freeform as authoritative over Mi-Freeform. Do not transplant old reference code without first checking the newer implementation here.
- Root Gradle project includes `app`, `freeform-server`, and `service`. `sidebar/` is a separate Gradle project with its own settings and wrapper; root Gradle tasks do not include it.
- This code is ROM-integrated, not yet an established standalone root module: the main app manifest declares `android.uid.system` and a LibreMobileOS permission, and `app/src/main/Android.bp` shows AOSP packaging context. Do not assume a regular APK or a `/system/priv-app` copy alone reproduces its privileges.
- Root Gradle config currently sets compile/target SDK 34 and min SDK 27; the independent sidebar build sets SDK 34 for all three. Do not claim Android 16 support based only on the intended device/goal; inspect the actual framework integration and record unverified behavior as experimental.
- Preserve real framework freeform behavior; do not substitute overlay windows. Prefer existing app/service/server functionality and investigate privilege and hook requirements before redesigning runtime integration.
- Approved target application IDs are `com.ys.freeform` (core) and `com.ys.sidebar` (sidebar). Before changing identifiers, inspect and update all related references consistently; do not rename Android system or third-party packages.
- No GitHub Actions workflow is present in the repository currently. If adding one, it must compile/package the actual project remotely; keep builds manual and never invoke the workflow yourself.
- Always make commit of changes
