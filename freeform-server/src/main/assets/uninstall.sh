#!/system/bin/sh
# Best-effort cleanup when the module is removed. Some root managers do not run
# this script, so the README also documents manual cleanup.

dumpsys deviceidle whitelist -com.ys.sidebar >/dev/null 2>&1 || true
pm uninstall --user 0 com.ys.sidebar >/dev/null 2>&1 || true
pm uninstall --user 0 com.ys.freeform >/dev/null 2>&1 || true
rm -rf /data/system/ys_freeform /data/adb/ys-freeform.log
