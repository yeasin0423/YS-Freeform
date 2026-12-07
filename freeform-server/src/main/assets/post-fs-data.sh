#!/system/bin/sh

MODDIR=${0%/*}
LOG=/data/adb/ys-freeform.log

log() {
    echo "[YS-Freeform] $*" >> "$LOG"
}

if [ ! -s /data/system/ys_freeform/freeform.dex ]; then
    log "ERROR: missing system-server dex at /data/system/ys_freeform/freeform.dex"
    exit 1
fi

log "System-server dex is present; Zygisk integration will activate on system_server start"
