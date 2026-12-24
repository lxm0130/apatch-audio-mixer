#!/system/bin/sh
set -eu
MODDIR=${0%/*}
PACKAGE=local.apatch.mixer.panel
APK="$MODDIR/panel.apk"
INSTALLED=$(cmd package path --user 0 "$PACKAGE" | sed -n 's/^package://p')
if ! cmp -s "$APK" "$INSTALLED"; then
    RESULT=$(cmd package install --user 0 -r -S "$(wc -c < "$APK")" < "$APK") || exit 1
    echo "$RESULT"
    [ "$RESULT" = Success ] || exit 1
fi
cmd appops set --user 0 "$PACKAGE" SYSTEM_ALERT_WINDOW allow
