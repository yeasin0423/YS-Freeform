# Agent guidance

- `YS-Freeform/` is the only writable project. `../Mi-Freeform/` is reference-only; never change it. Stay inside the workspace and do not clone repositories, alter Git config, push, or publish releases. The user authorizes local commits of changes made here so they can review them; never push.
- Never compile or run Gradle/build commands locally (including `./gradlew`, tests, or individual module tasks). Do static inspection only; builds are intended for manually triggered GitHub Actions, and agents must not trigger them.
- Treat YS-Freeform as authoritative over Mi-Freeform. Do not transplant old reference code without first checking the newer implementation here.
- Root Gradle project includes `app`, `freeform-server`, `service`, and `hidden-api`. `sidebar/` is a separate Gradle project with its own settings and wrapper; it includes `hidden-api` via `../hidden-api`. Root Gradle tasks do not include `sidebar/`.
- `hidden-api/` contains compile-time-only framework stubs. Do not package it into APKs or treat its `RuntimeException("Stub!")` bodies as runtime implementations.
- This code originated as ROM integration: `app/src/main/Android.bp` requests platform signing, privileged installation, and platform APIs, while `freeform-server` depends on framework internals. Standalone root packaging and equivalent privileges are not yet validated; do not assume copying APKs into `/system/priv-app` is sufficient.
- Root Gradle config currently sets compile/target SDK 34 and min SDK 27; the independent sidebar build sets SDK 34 for all three. Do not claim Android 16 support based only on the intended device/goal; inspect the actual framework integration and record unverified behavior as experimental.
- Preserve real framework freeform behavior; do not substitute overlay windows. Prefer existing app/service/server functionality and investigate privilege and hook requirements before redesigning runtime integration.
- Approved target application IDs are `com.ys.freeform` (core) and `com.ys.sidebar` (sidebar). Before changing identifiers, inspect and update all related references consistently; do not rename Android system or third-party packages.
- `.github/workflows/build.yml` is the manual remote build. It builds the core app, the Zygisk system-server module, and the sidebar, then packages `YS-Freeform-Magisk.zip` with `scripts/package-module.sh`. Keep builds manual and never invoke the workflow yourself.
- Commit changes locally for user review when asked; never push. Never change Git identity/config to work around commit issues.
