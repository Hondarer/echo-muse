#!/bin/sh
# Runs phone-calls-device.sh on a pretend Echo Show in a folder. Needs dash (or another POSIX shell) and Linux tools.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
D=$T/device; mkdir -p "$T/bin" "$T/push" "$D/system/vendor/lib/modules" "$D/system/lib" "$D/system/product/overlay" \
    "$D/system/bin" "$D/system/etc/init" "$D/system/etc/permissions" "$D/system/priv-app"
fake() { printf '#!/bin/sh\n%s\n' "$2" >"$T/bin/$1"; chmod +x "$T/bin/$1"; }
fake getprop 'case $1 in ro.product.device) echo ${TEST_DEVICE:-cronos};; ro.build.type) echo userdebug;; esac'
fake getenforce 'echo Permissive'
fake chcon 'exit 0'
fake chown 'exit 0'
fake mount 'echo "mount $*" >>"$LOG"'
fake dumpsys 'echo android.permission.READ_CALL_LOG'
fake pm 'echo "pm $*" >>"$LOG"; [ "$1" != path ] || echo package:/data/app/base.apk; case "$*" in *"${TEST_FAIL:-never}"*) exit 1;; esac'
fake settings 'echo "settings $*" >>"$LOG"; [ "$1" != get ] || echo "${TEST_POLICY:-null}"'
# A program, not a function: in some shells VAR=value before a function stays after it.
fake run "exec \"\${TEST_SHELL:-sh}\" '$T/push/phone-calls-device.sh' \"\$@\""
export PATH="$T/bin:$PATH" LOG="$T/log" SYS="$D" TEST_SLEEP=0
DRIVER=$D/system/vendor/lib/modules/mt76x8_bt.ko; LIBRARY=$D/system/lib/libbluetooth.so
head -c 20000 /dev/zero >"$DRIVER"; head -c 700000 /dev/zero >"$LIBRARY"
mkdir -p "$D/dev/block/by-name"; echo 'TWRP 3.7' >"$D/dev/block/by-name/recovery"
sum() { sha256sum "$1" | cut -c1-64; }
put() { for at in $3; do printf "$2" | dd of="$1" bs=1 seek="$at" conv=notrunc 2>/dev/null; done; }
byte() { od -An -tx1 -j "$2" -N1 "$1" | tr -d ' \n'; }
library() { [ "$(sum "$LIBRARY")" = "$1" ] && [ "$(byte "$LIBRARY" 638975)" = "$2" ]; }   # sum, byte at 638975
put "$LIBRARY" '\015' 638975; cp "$DRIVER" "$T/d0"; cp "$LIBRARY" "$T/l0"
cp "$DRIVER" "$T/d"; put "$T/d" '\001' 14289
cp "$LIBRARY" "$T/l6"; put "$T/l6" '\020' '642302 642303 642366 642367 642430 642431'   # an older version of the script
cp "$T/l6" "$T/l"; put "$T/l" '\000' 638975
TEST_DRIVER_WAS=$(sum "$DRIVER"); TEST_DRIVER_IS=$(sum "$T/d"); TEST_LIBRARY_WAS=$(sum "$LIBRARY")
TEST_LIBRARY_OLD=$(sum "$T/l6"); TEST_LIBRARY_IS=$(sum "$T/l")
export TEST_DRIVER_WAS TEST_DRIVER_IS TEST_LIBRARY_WAS TEST_LIBRARY_OLD TEST_LIBRARY_IS
cp "$ROOT/scripts/phone-calls-device.sh" "$T/push/"
for f in callaudio callaudio.rc EchoMusePhonebook.apk EchoMusePhoneData.apk EchoMusePhoneBluetooth.apk EchoMusePhoneAndroid.apk; do echo "$f" >"$T/push/$f"; done
listing() { (cd "$D" && find . | sort; find . -type f -exec sha256sum {} + | sort); }
bad() { echo "FAILED: $*"; exit 1; }
listing >"$T/before"

run check-calls >/dev/null || bad 'check of a good device'
listing | cmp -s - "$T/before" || bad 'check changed something'
if TEST_DEVICE=crown run install untested >/dev/null; then bad 'install on another device'; fi
if TEST_DEVICE=checkers run install-calls >"$T/out"; then bad 'install on the 1st generation without the word'; fi
listing | cmp -s - "$T/before" || bad 'install on another device changed something'
if run check | grep -qi 'not tested'; then bad 'the 2nd generation counts as not tested'; fi
export TEST_DEVICE=checkers
run check-calls untested | grep -q 'NOT TESTED' || bad 'check of the 1st generation does not say that it is not tested'
run install-calls untested >/dev/null && run check-undo >/dev/null && run undo >/dev/null || bad 'the 1st generation'
unset TEST_DEVICE; : >"$LOG"
listing | cmp -s - "$T/before" || bad 'undo on the 1st generation left something'

echo other >"$D/dev/block/by-name/recovery"
run check >"$T/out" || bad 'check stops when TWRP cannot be told'
grep -q '??.*TWRP' "$T/out" || bad 'check does not say that TWRP cannot be told'
echo 'TWRP 3.7' >"$D/dev/block/by-name/recovery"
# Contacts and messages alone: files are only added.
run install >/dev/null || bad install
[ -s "$D/system/product/overlay/EchoMusePhoneData/EchoMusePhoneData.apk" ] || bad 'the overlay'
[ "$(sum "$DRIVER")" = "$TEST_DRIVER_WAS" ] && [ "$(sum "$LIBRARY")" = "$TEST_LIBRARY_WAS" ] || bad 'install changed the files for calls'
[ ! -e "$D/system/bin/callaudio" ] && [ ! -e "$D/system/product/overlay/EchoMusePhoneBluetooth" ] || bad 'install added parts for calls'
if grep -q 'pm enable .*HeadsetClient' "$LOG"; then bad 'install turned on the hands-free'; fi
listing >"$T/with-data"
TEST_POLICY=1 run install-calls >/dev/null || bad install-calls
[ "$(sum "$DRIVER")" = "$TEST_DRIVER_IS" ] && library "$TEST_LIBRARY_IS" 00 || bad 'the changed files'
[ -s "$D/system/priv-app/EchoMusePhonebook/EchoMusePhonebook.apk" ] && [ -s "$D/system/etc/permissions/privapp-permissions-echomuse.xml" ] || bad helper
[ -x "$D/system/bin/callaudio" ] || bad callaudio
grep -q 'settings put global hidden_api_policy 1' "$LOG" || bad 'hidden_api_policy'
run status-calls | grep -q '^  OK  The Bluetooth library is set for calls$' || bad 'status-calls of the changed library'
# Once more: the changed library is not touched.
touch -t 200001010000 "$LIBRARY" "$T/stamp"
TEST_POLICY=1 run install-calls >/dev/null || bad 'install-calls once more'
library "$TEST_LIBRARY_IS" 00 && [ -z "$(find "$LIBRARY" -newer "$T/stamp")" ] || bad 'install-calls once more touched the library'
# From TWRP: only the calls go, and contacts and messages stay.
listing >"$T/with-calls"
if run rescue >/dev/null; then bad 'rescue without the copies'; fi
listing | cmp -s - "$T/with-calls" || bad 'rescue without the copies changed something'
cp "$T/d0" "$T/push/mt76x8_bt.ko"; cp "$T/l0" "$T/push/libbluetooth.so"
run rescue >/dev/null || bad rescue
library "$TEST_LIBRARY_WAS" 0d || bad 'rescue did not put back the library'
listing | cmp -s - "$T/with-data" || bad 'rescue left something'
if SYS='' run rescue >/dev/null; then bad 'rescue without the system area'; fi
rm "$T/push/mt76x8_bt.ko" "$T/push/libbluetooth.so"
TEST_POLICY=1 run install-calls >/dev/null || bad 'install again'
run undo >/dev/null || bad undo
library "$TEST_LIBRARY_WAS" 0d || bad 'undo did not put back the library'
grep -q 'settings delete global hidden_api_policy' "$LOG" || bad 'hidden_api_policy after undo'
grep -q 'pm uninstall jp.nuits.echomuse.phonebook' "$LOG" || bad 'the newer helper stays after undo'
listing | cmp -s - "$T/before" || bad 'undo left something'

# Set up by an older version of this: the library has only the 6 bytes for mSBC.
TEST_POLICY=1 run install-calls >/dev/null && cp "$T/l6" "$LIBRARY" || bad 'install for the older library'
run check-calls >"$T/out" && grep -q '^  OK  The Bluetooth library .*older.*-Calls once more' "$T/out" || bad 'check-calls of the older library'
run check-undo >"$T/out" && grep -q '^  OK  The Bluetooth library .*older' "$T/out" || bad 'check-undo of the older library'
run status-calls | grep -q '^  NG  The Bluetooth library .*older.*-Calls again' || bad 'status-calls of the older library'
TEST_POLICY=1 run install-calls >/dev/null || bad 'install-calls from the older library'
[ "$(sum "$DRIVER")" = "$TEST_DRIVER_IS" ] && library "$TEST_LIBRARY_IS" 00 || bad 'the older library was not brought up to date'
cp "$T/l6" "$LIBRARY"; run undo >/dev/null || bad 'undo from the older library'
library "$TEST_LIBRARY_WAS" 0d || bad 'undo did not put back the older library'
listing | cmp -s - "$T/before" || bad 'undo from the older library left something'

for what in install install-calls; do
    if TEST_FAIL='grant ' run $what >/dev/null; then bad "$what that fails"; fi
done
if TEST_FAIL=HeadsetClient run install-calls >/dev/null; then bad 'install-calls that fails late'; fi
listing | cmp -s - "$T/before" || bad 'a failed install left something'
# A failure between the two steps of the library, from the original and from the older one: all goes out again.
if TEST_LIBRARY_IS=0 run install-calls >/dev/null; then bad 'install-calls that fails in the middle'; fi
library "$TEST_LIBRARY_WAS" 0d && listing | cmp -s - "$T/before" || bad 'a failure in the middle left something'
TEST_POLICY=1 run install-calls >/dev/null && cp "$T/l6" "$LIBRARY" || bad 'install for the older library'
if TEST_LIBRARY_IS=0 run install-calls >/dev/null; then bad 'an update that fails in the middle'; fi
library "$TEST_LIBRARY_WAS" 0d && listing | cmp -s - "$T/before" || bad 'a failed update left something'
: >"$LOG"; TEST_POLICY=2 run install >/dev/null && run undo >/dev/null || bad 'with a policy of the user'
if grep -Eq 'settings (put|delete)' "$LOG"; then bad 'a policy of the user was changed'; fi

put "$LIBRARY" '\007' 5; listing >"$T/other"
run check-calls | grep -q '^  NG  The Bluetooth library is not the one' || bad 'check-calls of an unknown library'
if run install-calls >/dev/null; then bad 'install-calls with an unknown library'; fi
listing | cmp -s - "$T/other" || bad 'an unknown library was changed'
cp "$T/l0" "$LIBRARY"

put "$DRIVER" '\007' 5; listing >"$T/other"
if run install-calls >/dev/null; then bad 'install-calls with an unknown driver'; fi
listing | cmp -s - "$T/other" || bad 'an unknown driver was changed'
run install >/dev/null && run check-undo >/dev/null && run undo >/dev/null || bad 'contacts and messages with an unknown driver'
listing | cmp -s - "$T/other" || bad 'undo changed an unknown driver'
echo 'phone-calls-device: ok'
