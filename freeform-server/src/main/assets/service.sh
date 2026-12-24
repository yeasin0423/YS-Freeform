#!/system/bin/sh
# Runs after boot. Installs or updates the frontend APKs as normal user apps,
# grants their permissions and appops, whitelists the sidebar from battery
# optimization, and starts the sidebar service.

MODDIR=${0%/*}
LOG=/data/adb/ys-freeform.log
APPS_DIR="$MODDIR/apps"
CORE_PACKAGE=com.ys.freeform
SIDEBAR_PACKAGE=com.ys.sidebar

log() {
    echo "[YS-Freeform] $*" >> "$LOG"
}

until [ "$(getprop sys.boot_completed)" = "1" ]; do
    sleep 1
done

installed_path() {
    pm path "$1" 2>/dev/null | sed -n 's/^package://p' | head -n 1
}

file_sha256() {
    sha256sum "$1" 2>/dev/null | awk '{print $1}'
}

install_or_update() {
    package_name="$1"
    apk="$2"
    label="$3"

    if [ ! -f "$apk" ]; then
        log "ERROR: $label APK missing at $apk"
        return 1
    fi

    current_path="$(installed_path "$package_name")"
    if [ -n "$current_path" ] && [ -f "$current_path" ]; then
        bundled_hash="$(file_sha256 "$apk")"
        installed_hash="$(file_sha256 "$current_path")"
        if [ -n "$bundled_hash" ] && [ "$bundled_hash" = "$installed_hash" ]; then
            log "$label is up to date"
            return 0
        fi
    fi

    log "Installing $label"
    output="$(pm install -r --user 0 "$apk" 2>&1)"
    result=$?
    log "pm install $label ($result): $(printf '%s' "$output" | tr '\n' ' ')"
    return $result
}

configure_overlay() {
    package_name="$1"
    label="$2"
    if [ -z "$(installed_path "$package_name")" ]; then
        log "Skipping $label: package is not installed"
        return 1
    fi
    if appops set --user 0 "$package_name" SYSTEM_ALERT_WINDOW allow 2>/dev/null; then
        log "Granted overlay appop to $label"
    else
        log "WARNING: could not grant overlay appop to $label"
    fi
}

if install_or_update "$CORE_PACKAGE" "$APPS_DIR/core.apk" "$CORE_PACKAGE"; then
    configure_overlay "$CORE_PACKAGE" "$CORE_PACKAGE"
fi

if install_or_update "$SIDEBAR_PACKAGE" "$APPS_DIR/sidebar.apk" "$SIDEBAR_PACKAGE"; then
    configure_overlay "$SIDEBAR_PACKAGE" "$SIDEBAR_PACKAGE"

    if pm grant --user 0 "$SIDEBAR_PACKAGE" android.permission.WRITE_SECURE_SETTINGS 2>/dev/null; then
        log "Granted WRITE_SECURE_SETTINGS to $SIDEBAR_PACKAGE"
    else
        log "WARNING: could not grant WRITE_SECURE_SETTINGS to $SIDEBAR_PACKAGE"
    fi
    if pm grant --user 0 "$SIDEBAR_PACKAGE" android.permission.INTERACT_ACROSS_USERS 2>/dev/null; then
        log "Granted INTERACT_ACROSS_USERS to $SIDEBAR_PACKAGE"
    else
        log "WARNING: could not grant INTERACT_ACROSS_USERS to $SIDEBAR_PACKAGE"
    fi

    appops set --user 0 "$SIDEBAR_PACKAGE" RUN_IN_BACKGROUND allow 2>/dev/null \
        && log "Allowed background execution for $SIDEBAR_PACKAGE" \
        || log "WARNING: could not allow background execution for $SIDEBAR_PACKAGE"
    appops set --user 0 "$SIDEBAR_PACKAGE" RUN_ANY_IN_BACKGROUND allow 2>/dev/null \
        && log "Allowed background activity for $SIDEBAR_PACKAGE" \
        || log "WARNING: could not allow background activity for $SIDEBAR_PACKAGE"

    if dumpsys deviceidle whitelist +"$SIDEBAR_PACKAGE" >/dev/null 2>&1; then
        log "Added $SIDEBAR_PACKAGE to the battery optimization whitelist"
    else
        log "WARNING: could not whitelist $SIDEBAR_PACKAGE from battery optimization"
    fi

    start_output="$(am start-service --user 0 -n "$SIDEBAR_PACKAGE/.service.SidebarService" 2>&1)"
    start_result=$?
    log "am start-service ($start_result): $(printf '%s' "$start_output" | tr '\n' ' ')"
fi
