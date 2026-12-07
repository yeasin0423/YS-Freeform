#!/usr/bin/env bash
# Packages the Zygisk module produced by the zygote-loader plugin together with the
# core and sidebar APKs into a single flashable Magisk/KernelSU module.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD="$ROOT/build"
OUT="$BUILD/module"
ZIP="$BUILD/YS-Freeform-Magisk.zip"

ZYGOTE_ZIP="$(find "$ROOT/freeform-server/build/outputs/magsisk" -type f -name '*.zip' | head -n 1)"
if [ -z "$ZYGOTE_ZIP" ]; then
    echo "ERROR: zygote module zip not found under freeform-server/build/outputs/magsisk" >&2
    exit 1
fi

CORE_APK="$(find "$ROOT/app/build/outputs/apk" -type f -name '*.apk' | head -n 1)"
SIDEBAR_APK="$(find "$ROOT/sidebar/app/build/outputs/apk" -type f -name '*.apk' | head -n 1)"
if [ -z "$CORE_APK" ] || [ -z "$SIDEBAR_APK" ]; then
    echo "ERROR: core or sidebar APK not found" >&2
    exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT"
unzip -q "$ZYGOTE_ZIP" -d "$OUT"

mkdir -p "$OUT/system/priv-app/YSFreeform" "$OUT/system/priv-app/YSSidebar"
cp "$CORE_APK" "$OUT/system/priv-app/YSFreeform/YSFreeform.apk"
cp "$SIDEBAR_APK" "$OUT/system/priv-app/YSSidebar/YSSidebar.apk"

mkdir -p "$OUT/system/etc/permissions"
cp "$ROOT/app/src/main/privapp_allowlist_com.ys.freeform.xml" \
    "$OUT/system/etc/permissions/privapp-permissions-ys-freeform.xml"
cp "$ROOT/sidebar/app/src/main/privapp_allowlist_com.ys.sidebar.xml" \
    "$OUT/system/etc/permissions/privapp-permissions-ys-sidebar.xml"

mkdir -p "$OUT/customize.d"
cat > "$OUT/customize.d/60-install-ysfreeform-apps.sh" <<'EOF'
ui_print "- Installing YS-Freeform apps"
set_perm_recursive "$MODPATH/system/priv-app/YSFreeform" 0 0 0755 0644
set_perm_recursive "$MODPATH/system/priv-app/YSSidebar" 0 0 0755 0644
set_perm_recursive "$MODPATH/system/etc/permissions" 0 0 0755 0644
EOF

if [ -f "$OUT/module.prop" ]; then
    sed -i 's/^description=.*/description=Standalone YS-Freeform freeform windowing for Android 16/' "$OUT/module.prop"
fi

rm -f "$ZIP"
(cd "$OUT" && zip -qr "$ZIP" .)
sha256sum "$ZIP" > "$ZIP.sha256"

echo "Built $ZIP"
