#!/system/bin/sh

MODDIR=${0%/*}
LOG=/data/adb/ys-freeform.log

# The system_server entrypoint runs as the system user and must be able to append here.
touch "$LOG" 2>/dev/null
chown system:system "$LOG" 2>/dev/null
chmod 0666 "$LOG" 2>/dev/null

log() {
    echo "[YS-Freeform] $*" >> "$LOG"
}

if [ ! -s /data/system/ys_freeform/freeform.dex ]; then
    log "ERROR: missing system-server dex at /data/system/ys_freeform/freeform.dex"
    exit 1
fi

log "System-server dex is present; Zygisk integration will activate on system_server start"
