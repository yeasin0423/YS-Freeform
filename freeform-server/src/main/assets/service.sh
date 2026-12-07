#!/system/bin/sh
# Runs after boot. Grants the overlay appop so the sidebar can add its window without
# requiring the user to visit Settings manually.

MODDIR=${0%/*}
LOG=/data/adb/ys-freeform.log

log() {
    echo "[YS-Freeform] $*" >> "$LOG"
}

until [ "$(getprop sys.boot_completed)" = "1" ]; do
    sleep 1
done

log "Boot completed; granting overlay appop"
appops set com.ys.sidebar SYSTEM_ALERT_WINDOW allow 2>/dev/null && log "Granted overlay appop to com.ys.sidebar"
appops set com.ys.freeform SYSTEM_ALERT_WINDOW allow 2>/dev/null && log "Granted overlay appop to com.ys.freeform"

pm grant com.ys.sidebar android.permission.INTERACT_ACROSS_USERS_FULL 2>/dev/null && log "Granted cross-user permission to com.ys.sidebar"
