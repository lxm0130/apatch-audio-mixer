#!/system/bin/sh
MODDIR=${0%/*}
STATE=/data/adb/apatch_audio_mixer
umask 077
mkdir -p "$STATE" || exit 1

enabled() {
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ]
}

# APatch may invoke this script before Android services and user 0 are ready.
(
    while enabled; do
        if [ "$(getprop sys.boot_completed)" = 1 ] &&
           [ "$(am get-started-user-state 0 2>/dev/null)" = RUNNING_UNLOCKED ]; then
            if result=$(/system/bin/sh "$MODDIR/install-panel.sh" 2>&1); then
                echo "$result"
                echo 'Volume panel ready'
                exit 0
            fi
            echo "$result"
            echo 'Volume panel setup failed; retrying in 5 seconds'
        fi
        sleep 5
    done
) </dev/null >>"$STATE/mixer.log" 2>&1 &

# Keep audio control available even if the helper APK needs another setup attempt.
(
    while enabled && [ "$(getprop sys.boot_completed)" != 1 ]; do
        sleep 2
    done
    enabled || exit 0
    CLASSPATH="$MODDIR/mixer.jar" /system/bin/app_process /system/bin --nice-name=apatch-audio-mixer Mixer "$STATE" "$MODDIR"
) </dev/null >>"$STATE/mixer.log" 2>&1 &
