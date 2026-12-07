#!/system/bin/sh

MODDIR=${0%/*}
LOG=/data/adb/ys-freeform.log
SERVER_LOG=/data/system/ys_freeform/ys-freeform.log

# The system_server entrypoint runs as the system user and must be able to append here.
mkdir -p /data/system/ys_freeform 2>/dev/null
touch "$LOG" 2>/dev/null
chown system:system "$LOG" 2>/dev/null
chmod 0666 "$LOG" 2>/dev/null
touch "$SERVER_LOG" 2>/dev/null
chown system:system "$SERVER_LOG" 2>/dev/null
chmod 0666 "$SERVER_LOG" 2>/dev/null

log() {
    echo "[YS-Freeform] $*" >> "$LOG"
}

if [ -f "$MODDIR/zygisk/arm64-v8a.so" ]; then
    log "Zygisk library present"
else
    log "ERROR: Zygisk library missing at $MODDIR/zygisk/arm64-v8a.so"
fi

if [ -f "$MODDIR/classes.dex" ]; then
    log "Module classes.dex present"
else
    log "ERROR: Module classes.dex missing"
fi

if [ ! -s /data/system/ys_freeform/freeform.dex ]; then
    log "ERROR: missing system-server dex at /data/system/ys_freeform/freeform.dex"
    exit 1
fi

log "System-server dex is present; Zygisk integration will activate on system_server start"
