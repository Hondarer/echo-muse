#!/system/bin/sh
# The part of setup-phone-calls.ps1 that runs on the Echo Show, as root. Says what it finds in lines of OK and NG.
# Based on https://github.com/muserooms/echo (MIT License), see THIRD_PARTY_NOTICES.md.
#
#   sh phone-calls-device.sh check      changes nothing
#   sh phone-calls-device.sh install    needs a restart afterwards
#   sh phone-calls-device.sh undo       needs a restart afterwards
#   sh phone-calls-device.sh status     after a restart
#
# Two files of the system are changed, 7 bytes in all, and only when they are exactly the ones this was made
# with. undo puts the same bytes back and checks that the original files are there again.
set -u
S=${SYS:-}                       # scripts/test-phone-calls-device.sh runs this on a pretend device in a folder
HERE=$(cd "$(dirname "$0")" && pwd)
PKG=jp.nuits.echomuse

# The Bluetooth driver: the chip gives the sound of a call to the sound devices, at 16 kHz.
DRIVER=$S/system/vendor/lib/modules/mt76x8_bt.ko
DRIVER_WAS=${TEST_DRIVER_WAS:-6e7c870c3a85f7186816a2635dbdb5106a95af7b38a1483ef7a8a7bf494b5bf8}
DRIVER_IS=${TEST_DRIVER_IS:-984673157006ee0d33e3489505cc9bf9be81f18c3e289d05f5180f0fd80b36e0}
DRIVER_AT=14289                  # 0 -> 1
# Android's Bluetooth library: the chip unpacks the wide-band sound (mSBC) by itself.
LIBRARY=$S/system/lib/libbluetooth.so
LIBRARY_WAS=${TEST_LIBRARY_WAS:-8347861ea0613f037ace4c0d0cb0e9e8d14b73063b4affa404f9006f1f490d5c}
LIBRARY_IS=${TEST_LIBRARY_IS:-ae669fb386337b4caf689a38a3d24221b83df5606dbec851ecea35f2b6077482}
LIBRARY_AT='642302 642303 642366 642367 642430 642431'   # 0 -> 16

OVERLAY=$S/system/product/overlay
OVERLAYS='EchoMusePhoneBluetooth EchoMusePhoneAndroid'
CALLAUDIO=$S/system/bin/callaudio
CALLAUDIO_RC=$S/system/etc/init/callaudio.rc
RECOVERY=$S/dev/block/by-name/recovery
HELPER_PKG=jp.nuits.echomuse.phonebook
HELPER=$S/system/priv-app/EchoMusePhonebook
PRIVAPP=$S/system/etc/permissions/privapp-permissions-echomuse.xml
MARK=$S/system/etc/echomuse-phone-calls   # there: this script set hidden_api_policy, so undo takes it out
BT=com.android.bluetooth
SERVICES="$BT/.hfpclient.HeadsetClientService $BT/.pbapclient.PbapClientService $BT/.pbapclient.AuthenticationService"
# On, it would hand the calls to Android's own phone app.
PHONE_APP=$BT/.hfpclient.connserv.HfpClientConnectionService

problems=0
ok() { echo "  OK  $*"; }
ng() { echo "  NG  $*"; problems=$((problems + 1)); }
fail() { echo "ERROR: $*"; exit 1; }
sha() { sha256sum "$1" 2>/dev/null | cut -c1-64; }

# original, changed or unknown
kind() { # file, original sum, changed sum
    case "$(sha "$1")" in "$2") echo original ;; "$3") echo changed ;; *) echo unknown ;; esac
}
driver_kind() { kind "$DRIVER" "$DRIVER_WAS" "$DRIVER_IS"; }
library_kind() { kind "$LIBRARY" "$LIBRARY_WAS" "$LIBRARY_IS"; }

check_files() {
    case "$(driver_kind)" in
        original) ok 'The Bluetooth driver is the one this was made for' ;;
        changed) ok 'The Bluetooth driver is already set for calls' ;;
        *) ng 'The Bluetooth driver is not the one this was made for.' ;;
    esac
    case "$(library_kind)" in
        original) ok 'The Bluetooth library is the one this was made for' ;;
        changed) ok 'The Bluetooth library is already set for calls' ;;
        *) ng 'The Bluetooth library is not the one this was made for.' ;;
    esac
}

check() {
    [ "$(getprop ro.product.device)" = cronos ] || { ng 'This is not an Echo Show 5, 2nd generation (cronos).'; return; }
    check_files
    # callaudio.rc starts it in a context only such a build has.
    if [ "$(getprop ro.build.type)" = userdebug ] && [ "$(getenforce)" = Permissive ]; then ok 'LineageOS lets callaudio run'
    else ng 'This LineageOS does not let callaudio run: it needs a userdebug build with SELinux permissive.'; fi
    if [ -n "$(pm path $PKG 2>/dev/null)" ]; then ok 'Echo Muse is installed'; else ng 'Echo Muse is not installed.'; fi
    # The way back for a device that no longer starts. Only a hint: starting TWRP is the real check.
    if [ "$(tr -d '\0' 2>/dev/null <"$RECOVERY" | grep -c -a -i twrp)" -gt 0 ]; then ok 'TWRP is in the recovery area'
    else echo '  ??  Could not tell whether TWRP is there (the recovery area may be compressed): start it once by hand before installing.'; fi
    if dumpsys package $PKG 2>/dev/null | grep -q android.permission.READ_CONTACTS; then ok 'Echo Muse can take calls'
    else ng 'This Echo Muse is too old to take calls: update it first.'; fi
    for f in callaudio callaudio.rc EchoMusePhonebook.apk EchoMusePhoneBluetooth.apk EchoMusePhoneAndroid.apk; do
        [ -s "$HERE/$f" ] || ng "$f is missing."
    done
    # shellcheck disable=SC2046
    set -- $(df -k "$S/system" | tail -1)
    if [ "${4:-0}" -ge 20480 ]; then ok "Free space in the system area: $(($4 / 1024)) MB"
    else ng 'Too little free space in the system area: 20 MB is needed.'; fi
}

# Puts a finished file in place in one step: a program that uses the old one keeps it until the restart.
place() { # new file (on the same storage), place, mode
    chown root:root "$1" && chmod "$3" "$1" && chcon u:object_r:system_file:s0 "$1" && mv -f "$1" "$2"
}
copy() { # file, place, mode
    cp "$1" "$2.new" && place "$2.new" "$2" "$3"
}
folder() {
    mkdir -p "$1" && chmod 755 "$1" && chcon u:object_r:system_file:s0 "$1"
}
bytes() { # file, printf escape, places
    f=$1 b=$2; shift 2
    for at in "$@"; do
        # shellcheck disable=SC2059
        printf "$b" | dd of="$f" bs=1 seek="$at" conv=notrunc 2>/dev/null || return 1
    done
}
# Changes a copy, and lets it take the place of the file only when it came out exactly right.
change() { # file, sum it must have, printf escape, places
    file=$1 want=$2 b=$3; shift 3
    context=$(ls -Z "$file" | sed 's/ .*//')
    cp "$file" "$file.new" && bytes "$file.new" "$b" "$@" && [ "$(sha "$file.new")" = "$want" ] &&
        chown root:root "$file.new" && chmod 644 "$file.new" && chcon "$context" "$file.new" && mv -f "$file.new" "$file" && return
    rm -f "$file.new"
    return 1
}

writable() { mount -o rw,remount / || fail 'The system area cannot be changed. Nothing was changed.'; }
# Often busy; the restart makes it read-only again. Android writes the services' states about 10 seconds later.
settle() { sync; sleep "${TEST_SLEEP:-12}"; sync; mount -o ro,remount / 2>/dev/null; }

put_in() {
    for o in $OVERLAYS; do
        folder "$OVERLAY/$o" && copy "$HERE/$o.apk" "$OVERLAY/$o/$o.apk" 644 || return 1
    done
    copy "$HERE/callaudio" "$CALLAUDIO" 755 && copy "$HERE/callaudio.rc" "$CALLAUDIO_RC" 644 || return 1
    # The permission file first: Android does not start when the app is there without it.
    echo "<permissions><privapp-permissions package=\"$HELPER_PKG\"><permission name=\"android.permission.BLUETOOTH_PRIVILEGED\"/></privapp-permissions></permissions>" >"$PRIVAPP.new" &&
        place "$PRIVAPP.new" "$PRIVAPP" 644 && sync &&
        folder "$HELPER" && copy "$HERE/EchoMusePhonebook.apk" "$HELPER/EchoMusePhonebook.apk" 644 || return 1
    # Echo Muse answers calls through an interface that Android keeps from ordinary apps.
    case "$(settings get global hidden_api_policy)" in
        null|'')
            echo 'set hidden_api_policy' >"$MARK.new" && place "$MARK.new" "$MARK" 644 &&
                settings put global hidden_api_policy 1 || return 1 ;;
    esac
    # Bluetooth does not start until the services its overlay names are on.
    for c in $SERVICES; do pm enable "$c" >/dev/null || return 1; done
    pm disable "$PHONE_APP" >/dev/null || return 1
    pm grant $PKG android.permission.READ_CONTACTS || return 1
    # shellcheck disable=SC2086
    [ "$(library_kind)" = changed ] || change "$LIBRARY" "$LIBRARY_IS" '\020' $LIBRARY_AT || return 1
    [ "$(driver_kind)" = changed ] || change "$DRIVER" "$DRIVER_IS" '\001' $DRIVER_AT || return 1
}

take_out() {
    rc=0
    [ "$(driver_kind)" != changed ] || change "$DRIVER" "$DRIVER_WAS" '\000' $DRIVER_AT || rc=1
    # shellcheck disable=SC2086
    [ "$(library_kind)" != changed ] || change "$LIBRARY" "$LIBRARY_WAS" '\000' $LIBRARY_AT || rc=1
    for o in $OVERLAYS; do rm -rf "${OVERLAY:?}/$o" || rc=1; done
    rm -f "$CALLAUDIO" "$CALLAUDIO_RC" || rc=1
    for c in $SERVICES $PHONE_APP; do pm default-state "$c" >/dev/null || rc=1; done
    # The app before its permission file.
    rm -rf "$HELPER" && sync && rm -f "$PRIVAPP" || rc=1
    if [ -e "$MARK" ]; then settings delete global hidden_api_policy >/dev/null && rm -f "$MARK" || rc=1; fi
    pm revoke $PKG android.permission.READ_CONTACTS 2>/dev/null   # An older Echo Muse does not ask for it.
    return $rc
}

case "${1:-}" in
check)
    check
    [ $problems = 0 ] ;;
check-undo)
    [ "$(getprop ro.product.device)" = cronos ] || { ng 'This is not an Echo Show 5, 2nd generation (cronos).'; exit 1; }
    check_files
    [ $problems = 0 ] ;;
install)
    check >/dev/null
    [ $problems = 0 ] || fail 'Something changed since the check. Nothing was changed: run this again.'
    writable
    if put_in; then settle; echo 'The Echo Show is ready for calls after a restart.'; else
        if take_out; then settle; fail 'It did not work, and everything was put back as it was.'
        else settle; fail 'It did not work, and not everything could be put back. Do not restart; run this with -Undo.'; fi
    fi ;;
undo)
    writable
    take_out || { settle; fail 'Not everything could be put back. Run this with -Undo again.'; }
    settle
    [ "$(driver_kind)" = original ] && [ "$(library_kind)" = original ] || fail 'The original Bluetooth files are not back.'
    echo 'The original Bluetooth files are back.' ;;
status)
    if [ "$(library_kind)" = changed ]; then ok 'The Bluetooth library is set for calls'; else ng 'The Bluetooth library is not set for calls.'; fi
    if [ "$(driver_kind)" = changed ]; then ok 'The Bluetooth driver is set for calls'; else ng 'The Bluetooth driver is not set for calls.'; fi
    if [ "$(getprop init.svc.callaudio)" = running ]; then ok 'callaudio runs'; else ng 'callaudio does not run.'; fi
    bluetooth=$(dumpsys bluetooth_manager 2>/dev/null)
    case "$bluetooth" in *"state: ON"*) ok 'Bluetooth is on' ;; *) ng 'Bluetooth is not on.' ;; esac
    case "$bluetooth" in *"Profile: HeadsetClientService"*) ok 'The Echo Show can take calls' ;; *) ng 'Bluetooth does not offer to take calls.' ;; esac
    if dumpsys package $HELPER_PKG 2>/dev/null | grep -q 'BLUETOOTH_PRIVILEGED: granted=true'; then ok 'The contacts can be copied'
    else ng 'The helper for the contacts is not ready.'; fi
    [ $problems = 0 ] ;;
*) sed -n '2,12p' "$0"; exit 2 ;;
esac
