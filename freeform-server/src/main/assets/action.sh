#!/system/bin/sh
# Magisk / KernelSU / APatch module action button: open the YS-Freeform sidebar app.

LOG=/data/adb/ys-freeform.log
SIDEBAR_PACKAGE=com.ys.sidebar
SIDEBAR_ACTIVITY=com.ys.sidebar.ui.sidebar.SidebarSettingsActivity

log() {
    echo "[YS-Freeform] action: $*" >> "$LOG" 2>/dev/null
}

if ! pm path "$SIDEBAR_PACKAGE" >/dev/null 2>&1; then
    log "$SIDEBAR_PACKAGE is not installed; install the module and reboot first"
    echo "YS-Freeform: YS-Sidebar is not installed. Flash the module and reboot first."
    exit 1
fi

echo "YS-Freeform: starting YS-Sidebar..."

# Use the same launcher intent and task flags as the app icon so an existing task is brought
# to the front instead of stacking another copy of the sidebar settings screen.
output="$(am start --user 0 \
    -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER \
    -f 0x10200000 \
    -n "$SIDEBAR_PACKAGE/$SIDEBAR_ACTIVITY" 2>&1)"
result=$?
log "am start ($result): $(printf '%s' "$output" | tr '\n' ' ')"
if [ "$result" -eq 0 ]; then
    echo "YS-Freeform: YS-Sidebar launched successfully."
else
    echo "YS-Freeform: failed to launch YS-Sidebar (exit $result)."
    printf '%s\n' "$output"
fi
exit "$result"
