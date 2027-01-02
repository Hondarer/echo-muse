#!/system/bin/sh
# The part of setup-phone-calls.ps1 that runs on the Echo Show, as root. Says what it finds in lines of OK and NG.
# Based on https://github.com/muserooms/echo (MIT License), see THIRD_PARTY_NOTICES.md.
#
#   sh phone-calls-device.sh check | check-calls       changes nothing
#   sh phone-calls-device.sh install | install-calls   needs a restart afterwards
#   sh phone-calls-device.sh undo                      takes out both; needs a restart afterwards
#   sh phone-calls-device.sh status | status-calls     after a restart
#   sh phone-calls-device.sh rescue                    in TWRP, with SYS set to where the system area is mounted
#
# On the 1st generation (checkers), check and install need the word untested after them: nobody has tried this there.
#
# install only adds files, for the contacts, the call history and the messages of the iPhone. install-calls also
# makes the device a hands-free. For that, two files of the system are changed, 8 bytes in all, and only when they are
# exactly the ones this was made with. undo puts the same bytes back and checks that the original files are there again.
# install-calls also brings a library changed by an older version of this script (6 bytes) up to date.
set -u
S=${SYS:-}                       # scripts/test-phone-calls-device.sh runs this on a pretend device in a folder
HERE=$(cd "$(dirname "$0")" && pwd)
PKG=jp.nuits.echomuse

# The Bluetooth driver: the chip gives the sound of a call to the sound devices, at 16 kHz.
DRIVER=$S/system/vendor/lib/modules/mt76x8_bt.ko
DRIVER_WAS=${TEST_DRIVER_WAS:-6e7c870c3a85f7186816a2635dbdb5106a95af7b38a1483ef7a8a7bf494b5bf8}
DRIVER_IS=${TEST_DRIVER_IS:-984673157006ee0d33e3489505cc9bf9be81f18c3e289d05f5180f0fd80b36e0}
DRIVER_AT=14289                  # 0 -> 1
# Android's Bluetooth library: the chip unpacks the wide-band sound (mSBC) by itself. And the Echo does not offer the
# phone to set its volume (AVRCP absolute volume), so the phone lowers the music itself.
LIBRARY=$S/system/lib/libbluetooth.so
LIBRARY_WAS=${TEST_LIBRARY_WAS:-8347861ea0613f037ace4c0d0cb0e9e8d14b73063b4affa404f9006f1f490d5c}
LIBRARY_OLD=${TEST_LIBRARY_OLD:-ae669fb386337b4caf689a38a3d24221b83df5606dbec851ecea35f2b6077482}   # only the 6 bytes for mSBC
LIBRARY_IS=${TEST_LIBRARY_IS:-5a7ea7d9089acaa26a22e62fc0c8b18c2b7b8031e269444b98b9ae0c3c9a0263}
LIBRARY_AT='642302 642303 642366 642367 642430 642431'   # 0 -> 16
LIBRARY_VOLUME_AT=638975         # 13 -> 0. CallVolume.kt reads it, with the size 4144776 and 7 bytes before and 3 after.

OVERLAY=$S/system/product/overlay
OVERLAYS=EchoMusePhoneData
CALL_OVERLAYS='EchoMusePhoneBluetooth EchoMusePhoneAndroid'
CALLAUDIO=$S/system/bin/callaudio
CALLAUDIO_RC=$S/system/etc/init/callaudio.rc
RECOVERY=$S/dev/block/by-name/recovery
UNTESTED=${2:-}
HELPER_PKG=jp.nuits.echomuse.phonebook
HELPER=$S/system/priv-app/EchoMusePhonebook
PRIVAPP=$S/system/etc/permissions/privapp-permissions-echomuse.xml
MARK=$S/system/etc/echomuse-phone-calls   # there: this script set hidden_api_policy, so undo takes it out
BT=com.android.bluetooth
SERVICES="$BT/.pbapclient.PbapClientService $BT/.pbapclient.AuthenticationService $BT/.mapclient.MapClientService"
CALL_SERVICES=$BT/.hfpclient.HeadsetClientService
PERMISSIONS='READ_CONTACTS READ_CALL_LOG RECEIVE_SMS'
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
# original, older (the 6 bytes of an older version of this script), changed or unknown
library_kind() {
    case "$(sha "$LIBRARY")" in
        "$LIBRARY_WAS") echo original ;; "$LIBRARY_OLD") echo older ;; "$LIBRARY_IS") echo changed ;; *) echo unknown ;;
    esac
}

# setup-phone-calls.ps1 reads the words for the original files: it saves only those as the originals.
check_files() {
    case "$(driver_kind)" in
        original) ok 'The Bluetooth driver is the one this was made for' ;;
        changed) ok 'The Bluetooth driver is already set for calls' ;;
        *) ng 'The Bluetooth driver is not the one this was made for.' ;;
    esac
    case "$(library_kind)" in
        original) ok 'The Bluetooth library is the one this was made for' ;;
        older) ok 'The Bluetooth library is set for calls by an older version of this setup: -Calls once more brings it up to date' ;;
        changed) ok 'The Bluetooth library is already set for calls, in the newest way' ;;
        *) ng 'The Bluetooth library is not the one this was made for.' ;;
    esac
}

needs() { # files
    for f in "$@"; do [ -s "$HERE/$f" ] || ng "$f is missing."; done
}

device() {
    case "$(getprop ro.product.device)" in
        cronos) ok 'Echo Show 5, 2nd generation (cronos)' ;;
        checkers)
            [ "$UNTESTED" = untested ] || { ng 'Echo Show 5, 1st generation (checkers): nobody has tried this on it. It needs -Untested.'; return 1; }
            echo '  ??  Echo Show 5, 1st generation (checkers): NOT TESTED. It should work by its code, but nobody has tried this on it.' ;;
        *) ng 'This is not an Echo Show 5, 1st or 2nd generation (checkers or cronos).'; return 1 ;;
    esac
}

check() {
    device || return
    if [ -n "$(pm path $PKG 2>/dev/null)" ]; then ok 'Echo Muse is installed'; else ng 'Echo Muse is not installed.'; fi
    # The way back for a device that no longer starts. Only a hint: starting TWRP is the real check.
    if [ "$(tr -d '\0' 2>/dev/null <"$RECOVERY" | grep -c -a -i twrp)" -gt 0 ]; then ok 'TWRP is in the recovery area'
    else echo '  ??  Could not tell whether TWRP is there (the recovery area may be compressed): start it once by hand before installing.'; fi
    if dumpsys package $PKG 2>/dev/null | grep -q android.permission.READ_CALL_LOG; then ok 'Echo Muse knows contacts and messages'
    else ng 'This Echo Muse is too old for contacts and messages: update it first.'; fi
    needs EchoMusePhonebook.apk EchoMusePhoneData.apk
    # shellcheck disable=SC2046
    set -- $(df -k "$S/system" | tail -1)
    if [ "${4:-0}" -ge 20480 ]; then ok "Free space in the system area: $(($4 / 1024)) MB"
    else ng 'Too little free space in the system area: 20 MB is needed.'; fi
}

check_calls() {
    check_files
    # callaudio.rc starts it in a context only such a build has.
    if [ "$(getprop ro.build.type)" = userdebug ] && [ "$(getenforce)" = Permissive ]; then ok 'LineageOS lets callaudio run'
    else ng 'This LineageOS does not let callaudio run: it needs a userdebug build with SELinux permissive.'; fi
    needs callaudio callaudio.rc EchoMusePhoneBluetooth.apk EchoMusePhoneAndroid.apk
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

# For a device that does not start: from the copies beside this script. Writing into the file keeps its owner and context.
put_back() { # file, original sum
    [ "$(sha "$1")" != "$2" ] || return 0
    [ "$(sha "$HERE/${1##*/}")" = "$2" ] || return 1
    cat "$HERE/${1##*/}" >"$1" && sync && [ "$(sha "$1")" = "$2" ]
}

writable() { mount -o rw,remount / || fail 'The system area cannot be changed. Nothing was changed.'; }
# Often busy; the restart makes it read-only again. Android writes the services' states about 10 seconds later.
settle() { sync; sleep "${TEST_SLEEP:-12}"; sync; mount -o ro,remount / 2>/dev/null; }

overlays() {
    for o in "$@"; do
        folder "$OVERLAY/$o" && copy "$HERE/$o.apk" "$OVERLAY/$o/$o.apk" 644 || return 1
    done
}

put_in() {
    # shellcheck disable=SC2086
    overlays $OVERLAYS || return 1
    # The permission file first: Android does not start when the app is there without it.
    echo "<permissions><privapp-permissions package=\"$HELPER_PKG\"><permission name=\"android.permission.BLUETOOTH_PRIVILEGED\"/><permission name=\"android.permission.CAPTURE_AUDIO_OUTPUT\"/><permission name=\"android.permission.MODIFY_AUDIO_ROUTING\"/></privapp-permissions></permissions>" >"$PRIVAPP.new" &&
        place "$PRIVAPP.new" "$PRIVAPP" 644 && sync &&
        folder "$HELPER" && copy "$HERE/EchoMusePhonebook.apk" "$HELPER/EchoMusePhonebook.apk" 644 || return 1
    # The contacts, the messages and the calls are behind interfaces that Android keeps from other apps.
    case "$(settings get global hidden_api_policy)" in
        null|'')
            echo 'set hidden_api_policy' >"$MARK.new" && place "$MARK.new" "$MARK" 644 &&
                settings put global hidden_api_policy 1 || return 1 ;;
    esac
    # Bluetooth does not start until the services its overlay names are on.
    for c in $SERVICES; do pm enable "$c" >/dev/null || return 1; done
    for p in $PERMISSIONS; do pm grant $PKG "android.permission.$p" || return 1; done
}

put_in_calls() {
    # shellcheck disable=SC2086
    overlays $CALL_OVERLAYS || return 1
    copy "$HERE/callaudio" "$CALLAUDIO" 755 && copy "$HERE/callaudio.rc" "$CALLAUDIO_RC" 644 || return 1
    pm enable "$CALL_SERVICES" >/dev/null && pm disable "$PHONE_APP" >/dev/null || return 1
    # Two steps, each checked: original -> older -> changed.
    # shellcheck disable=SC2086
    [ "$(library_kind)" != original ] || change "$LIBRARY" "$LIBRARY_OLD" '\020' $LIBRARY_AT || return 1
    [ "$(library_kind)" = changed ] || change "$LIBRARY" "$LIBRARY_IS" '\000' "$LIBRARY_VOLUME_AT" || return 1
    [ "$(driver_kind)" = changed ] || change "$DRIVER" "$DRIVER_IS" '\001' $DRIVER_AT || return 1
}

take_out() {
    rc=0
    [ "$(driver_kind)" != changed ] || change "$DRIVER" "$DRIVER_WAS" '\000' $DRIVER_AT || rc=1
    # The same steps backwards: changed -> older -> original. A failed step leaves one of the three.
    [ "$(library_kind)" != changed ] || change "$LIBRARY" "$LIBRARY_OLD" '\015' "$LIBRARY_VOLUME_AT" || rc=1
    # shellcheck disable=SC2086
    [ "$(library_kind)" != older ] || change "$LIBRARY" "$LIBRARY_WAS" '\000' $LIBRARY_AT || rc=1
    for o in $OVERLAYS $CALL_OVERLAYS; do rm -rf "${OVERLAY:?}/$o" || rc=1; done
    rm -f "$CALLAUDIO" "$CALLAUDIO_RC" || rc=1
    for c in $SERVICES $CALL_SERVICES $PHONE_APP; do pm default-state "$c" >/dev/null || rc=1; done
    # A newer version of the helper, installed over the one in the system area, is in /data.
    case "$(pm path $HELPER_PKG 2>/dev/null)" in *:/data/*) pm uninstall $HELPER_PKG >/dev/null || rc=1 ;; esac
    # The app before its permission file.
    rm -rf "$HELPER" && sync && rm -f "$PRIVAPP" || rc=1
    if [ -e "$MARK" ]; then settings delete global hidden_api_policy >/dev/null && rm -f "$MARK" || rc=1; fi
    for p in $PERMISSIONS; do pm revoke $PKG "android.permission.$p" 2>/dev/null; done   # An older Echo Muse does not ask for them.
    return $rc
}

install() { # what to put in
    [ $problems = 0 ] || fail 'Something changed since the check. Nothing was changed: run this again.'
    writable
    for part in "$@"; do
        "$part" && continue
        if take_out; then settle; fail 'It did not work, and everything this script adds was taken out again. Restart.'
        else settle; fail 'It did not work, and not everything could be put back. Do not restart; run this with -Undo.'; fi
    done
    settle
}

status() {
    bluetooth=$(dumpsys bluetooth_manager 2>/dev/null)
    case "$bluetooth" in *"state: ON"*) ok 'Bluetooth is on' ;; *) ng 'Bluetooth is not on.' ;; esac
    case "$bluetooth" in *"Profile: PbapClientService"*) ok 'Bluetooth takes contacts and call history' ;; *) ng 'Bluetooth does not take contacts.' ;; esac
    case "$bluetooth" in *"Profile: MapClientService"*) ok 'Bluetooth takes messages' ;; *) ng 'Bluetooth does not take messages.' ;; esac
    if dumpsys package $HELPER_PKG 2>/dev/null | grep -q 'BLUETOOTH_PRIVILEGED: granted=true'; then ok 'The helper may ask the iPhone'
    else ng 'The helper for contacts and messages is not ready.'; fi
    if dumpsys package $HELPER_PKG 2>/dev/null | grep -q 'READ_SMS: granted=true'; then ok 'The helper may ask for unread messages'
    else ng 'The helper may not ask for unread messages.'; fi
    package=$(dumpsys package $PKG 2>/dev/null)
    for p in $PERMISSIONS; do
        case "$package" in *"$p: granted=true"*) ok "Echo Muse has $p" ;; *) ng "Echo Muse does not have $p." ;; esac
    done
}

status_calls() {
    case "$(library_kind)" in
        changed) ok 'The Bluetooth library is set for calls' ;;
        older) ng 'The Bluetooth library is set for calls by an older version: run this with -Calls again to bring it up to date.' ;;
        *) ng 'The Bluetooth library is not set for calls.' ;;
    esac
    if [ "$(driver_kind)" = changed ]; then ok 'The Bluetooth driver is set for calls'; else ng 'The Bluetooth driver is not set for calls.'; fi
    if [ "$(getprop init.svc.callaudio)" = running ]; then ok 'callaudio runs'; else ng 'callaudio does not run.'; fi
    case "$bluetooth" in *"Profile: HeadsetClientService"*) ok 'The Echo Show can take calls' ;; *) ng 'Bluetooth does not offer to take calls.' ;; esac
}

case "${1:-}" in
check) check; [ $problems = 0 ] ;;
check-calls) check; check_calls; [ $problems = 0 ] ;;
check-undo)
    # A changed file that is not known cannot be put back by its bytes. Without one, there is nothing to put back.
    UNTESTED=untested   # What is in can always go out.
    device || exit 1
    check_files
    [ $problems = 0 ] || [ ! -e "$CALLAUDIO" ] ;;
install)
    check >/dev/null
    install put_in
    echo 'The Echo Show is ready for contacts and messages after a restart.' ;;
install-calls)
    { check; check_calls; } >/dev/null
    install put_in put_in_calls
    echo 'The Echo Show is ready for calls after a restart.' ;;
undo)
    had_calls=no; [ ! -e "$CALLAUDIO" ] || had_calls=yes
    writable
    take_out || { settle; fail 'Not everything could be put back. Run this with -Undo again.'; }
    settle
    if [ $had_calls = no ]; then echo 'The added files are gone.'; exit 0; fi
    [ "$(driver_kind)" = original ] && [ "$(library_kind)" = original ] || fail 'The original Bluetooth files are not back.'
    echo 'The original Bluetooth files are back.' ;;
status) status; [ $problems = 0 ] ;;
status-calls) status; status_calls; [ $problems = 0 ] ;;
rescue)
    [ -n "$S" ] && [ -f "$DRIVER" ] && [ -f "$LIBRARY" ] || fail 'The system area is not there. Nothing was changed.'
    put_back "$DRIVER" "$DRIVER_WAS" && put_back "$LIBRARY" "$LIBRARY_WAS" || fail 'The original Bluetooth files are not back.'
    for o in $CALL_OVERLAYS; do rm -rf "${OVERLAY:?}/$o"; done
    rm -f "$CALLAUDIO" "$CALLAUDIO_RC"
    sync
    [ ! -e "$CALLAUDIO_RC" ] && [ ! -e "$OVERLAY/EchoMusePhoneBluetooth" ] || fail 'The added files are still there.'
    echo 'The original Bluetooth files are back, and the parts for calls are gone.' ;;
*) sed -n '2,17p' "$0"; exit 2 ;;
esac
