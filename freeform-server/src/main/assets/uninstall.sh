#!/system/bin/sh
# Cleanup when the module is removed. Magisk, KernelSU and APatch can run this
# script early in boot, before the package service exists, so the package
# uninstall is deferred to a persistent service.d script. service.d runs later
# in the same boot once the module manager is up; if the root manager removed
# the module while Android was already running, try the cleanup immediately.

CLEANUP_DIR=/data/adb/service.d
CLEANUP_SCRIPT="$CLEANUP_DIR/ys-freeform-cleanup.sh"

mkdir -p "$CLEANUP_DIR" 2>/dev/null

cat > "$CLEANUP_SCRIPT" <<'EOF'
#!/system/bin/sh
# Deferred cleanup installed by YS-Freeform's uninstall.sh. Waits until
# Android is booted, uninstalls the two normal user apps, clears all of their
# app data and the ys_freeform_* Settings.Global entries, removes runtime files,
# and removes itself and its log once both packages are gone.

SELF=/data/adb/service.d/ys-freeform-cleanup.sh
LOG=/data/adb/ys-freeform-uninstall.log
CORE_PACKAGE=com.ys.freeform
SIDEBAR_PACKAGE=com.ys.sidebar

log() {
    echo "[YS-Freeform] cleanup: $*" >> "$LOG" 2>/dev/null
}

pm_ready() {
    pm path android >/dev/null 2>&1
}

package_installed() {
    pm list packages 2>/dev/null | grep -Fxq "package:$1"
}

package_installed_for_user() {
    pm list packages --user 0 2>/dev/null | grep -Fxq "package:$1"
}

remove_path() {
    path="$1"
    if [ -e "$path" ] || [ -L "$path" ]; then
        if rm -rf "$path" 2>/dev/null; then
            log "removed $path"
        else
            log "could not remove $path"
        fi
    fi
}

uninstall_package() {
    package_name="$1"
    if ! package_installed "$package_name"; then
        log "$package_name is not installed"
        return 0
    fi
    if command -v am >/dev/null 2>&1; then
        output="$(am force-stop --user 0 "$package_name" 2>&1)"
        result=$?
        log "am force-stop $package_name ($result): $(printf '%s' "$output" | tr '\n' ' ')"
    fi
    if package_installed_for_user "$package_name"; then
        output="$(pm uninstall --user 0 "$package_name" 2>&1)"
        result=$?
        log "pm uninstall --user 0 $package_name ($result): $(printf '%s' "$output" | tr '\n' ' ')"
    fi
    if package_installed "$package_name"; then
        output="$(pm uninstall "$package_name" 2>&1)"
        result=$?
        log "pm uninstall $package_name ($result): $(printf '%s' "$output" | tr '\n' ' ')"
    fi
    if package_installed "$package_name"; then
        log "$package_name is still installed"
        return 1
    fi
    return 0
}

# Clear both the Android-managed package data (SharedPreferences and the
# sidebar Room database) and any directories left behind by an earlier
# uninstall or a user-scoped removal.
clear_package_data() {
    package_name="$1"
    output="$(pm clear --user 0 "$package_name" 2>&1)"
    result=$?
    log "pm clear --user 0 $package_name ($result): $(printf '%s' "$output" | tr '\n' ' ')"
    remove_path "/data/data/$package_name"
    remove_path "/data/user/0/$package_name"
    remove_path "/data/user_de/0/$package_name"
}

clear_settings() {
    settings list global 2>/dev/null | while IFS='=' read -r key value; do
        case "$key" in
            ys_freeform_*)
                if settings delete global "$key" >/dev/null 2>&1; then
                    log "deleted global setting $key"
                else
                    log "could not delete global setting $key"
                fi
                ;;
        esac
    done
}

if [ "$1" = "--now" ]; then
    if [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] || ! pm_ready; then
        exit 0
    fi
else
    waited=0
    while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "$waited" -lt 180 ]; do
        sleep 1
        waited=$((waited + 1))
    done
    waited=0
    while ! pm_ready && [ "$waited" -lt 60 ]; do
        sleep 1
        waited=$((waited + 1))
    done
    if [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] || ! pm_ready; then
        log "timed out waiting for Android; will retry next boot"
        exit 1
    fi
fi

log "starting cleanup"

remaining=0
uninstall_package "$SIDEBAR_PACKAGE" || remaining=1
uninstall_package "$CORE_PACKAGE" || remaining=1
clear_package_data "$SIDEBAR_PACKAGE"
clear_package_data "$CORE_PACKAGE"
dumpsys deviceidle whitelist -"$SIDEBAR_PACKAGE" >/dev/null 2>&1 || true
dumpsys deviceidle whitelist -"$CORE_PACKAGE" >/dev/null 2>&1 || true
clear_settings
remove_path /data/system/ys_freeform
remove_path /data/adb/ys-freeform.log

if [ "$remaining" -eq 0 ]; then
    log "both packages removed"
    rm -f "$LOG" 2>/dev/null
    rm -f "$SELF" 2>/dev/null
else
    log "some packages remain installed; keeping this script for retry"
    exit 1
fi
EOF

chmod 0755 "$CLEANUP_SCRIPT" 2>/dev/null
chown 0:0 "$CLEANUP_SCRIPT" 2>/dev/null || true

# Delete runtime files now as well; the deferred script repeats this after a
# successful package cleanup and removes itself and its log.
rm -rf /data/system/ys_freeform /data/adb/ys-freeform.log

# Try now in case the root manager runs this script after Android has booted.
# Otherwise service.d launches the persistent script later in this same boot.
if [ -f "$CLEANUP_SCRIPT" ]; then
    /system/bin/sh "$CLEANUP_SCRIPT" --now >/dev/null 2>&1 || true
fi

# If Android was already up but the synchronous pass could not finish (for
# example PackageManager was still starting), leave a detached process to
# complete it instead of waiting for the next boot. When Android is not up yet,
# service.d handles the deferred script later in this boot.
if [ -f "$CLEANUP_SCRIPT" ] && [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ]; then
    if command -v setsid >/dev/null 2>&1; then
        setsid /system/bin/sh "$CLEANUP_SCRIPT" </dev/null >/dev/null 2>&1 &
    else
        /system/bin/sh "$CLEANUP_SCRIPT" </dev/null >/dev/null 2>&1 &
    fi
fi
