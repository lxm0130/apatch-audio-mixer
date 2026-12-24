#!/system/bin/sh
MODDIR=${0%/*}
STATE=/data/adb/apatch_audio_mixer
/system/bin/sh "$MODDIR/mixerctl" stop >/dev/null 2>&1
cmd package uninstall local.apatch.mixer.panel >/dev/null 2>&1 || true
rm -f "$STATE/levels.properties" "$STATE/levels.properties.new" "$STATE/mixer.log"
# On boot there is no previous daemon, so it is safe to remove its stale socket and lock.
if [ "$(getprop sys.boot_completed)" != 1 ]; then
    rm -f "$STATE/control" "$STATE/lock"
    rmdir "$STATE" 2>/dev/null
fi
