#!/system/bin/sh

ui_print "- Installing YS-Freeform system-server code"

# Cancel a deferred cleanup from an earlier uninstall so it cannot remove the
# freshly installed apps and clear settings on the next boot.
rm -f /data/adb/service.d/ys-freeform-cleanup.sh /data/adb/ys-freeform-uninstall.log

if [ ! -f "$MODPATH/classes.dex" ]; then
    ui_print "! YS-Freeform classes.dex was not packaged; installation cannot continue"
    exit 1
fi

mkdir -p /data/system/ys_freeform || exit 1
chown system:system /data/system/ys_freeform || exit 1
chmod 0700 /data/system/ys_freeform || exit 1
cp "$MODPATH/classes.dex" /data/system/ys_freeform/freeform.dex || exit 1
chown system:system /data/system/ys_freeform/freeform.dex || exit 1
chmod 0600 /data/system/ys_freeform/freeform.dex || exit 1

ui_print "- YS-Freeform system-server code installed"
