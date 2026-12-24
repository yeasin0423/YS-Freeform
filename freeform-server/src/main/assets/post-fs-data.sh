#!/system/bin/sh

MODDIR=${0%/*}
LOG=/data/adb/ys-freeform.log
STATE_DIR=/data/system/ys_freeform
SERVER_LOG=$STATE_DIR/ys-freeform.log
MARKER=$STATE_DIR/zygisk-injected

log() {
    echo "[YS-Freeform] $*" >> "$LOG"
}

restore_module_prop() {
    [ -f "$MODDIR/module.prop.bak" ] || return 1
    if cp -f "$MODDIR/module.prop.bak" "$MODDIR/module.prop.tmp" 2>/dev/null; then
        chmod 0644 "$MODDIR/module.prop.tmp" 2>/dev/null
        mv -f "$MODDIR/module.prop.tmp" "$MODDIR/module.prop" 2>/dev/null
    fi
}

# Show the clean description while booting; service.sh writes the runtime status after boot.
restore_module_prop

mkdir -p "$STATE_DIR" 2>/dev/null
chown system:system "$STATE_DIR" 2>/dev/null
chmod 0700 "$STATE_DIR" 2>/dev/null

if [ -f "$STATE_DIR/freeform.dex" ]; then
    chown system:system "$STATE_DIR/freeform.dex" 2>/dev/null
    chmod 0600 "$STATE_DIR/freeform.dex" 2>/dev/null
fi

# The system_server entrypoint runs as the system user and must be able to append here.
: > "$LOG" 2>/dev/null
chown root:root "$LOG" 2>/dev/null
chmod 0600 "$LOG" 2>/dev/null

: > "$SERVER_LOG" 2>/dev/null
chown system:system "$SERVER_LOG" 2>/dev/null
chmod 0600 "$SERVER_LOG" 2>/dev/null

# Only ZygoteMain writes this marker, after the system-server service is fully initialized.
rm -f "$MARKER" 2>/dev/null

log "Module boot setup started"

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

if [ ! -s "$STATE_DIR/freeform.dex" ]; then
    log "ERROR: missing system-server dex at $STATE_DIR/freeform.dex"
    exit 1
fi

log "System-server dex is present; Zygisk integration will activate on system_server start"
