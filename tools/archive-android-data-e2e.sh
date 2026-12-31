#!/usr/bin/env bash
# An archive in Android/data of another app, seen only through Shizuku in adb mode (#53): it is
# opened, one of its folders too, an entry is shown and everything is extracted. Then the archive is
# deleted, and the app has to notice. Needs an emulator with adb root (google_apis), Android 11+.
#   bash tools/archive-android-data-e2e.sh <OpenManager debug APK> <Shizuku APK> [output folder]
set -u
[ $# -ge 2 ] || { echo "usage: $0 <OpenManager debug APK> <Shizuku APK> [output folder]" >&2; exit 2; }
APK=$1; SHIZUKU_APK=$2; OUT=${3:-archive-android-data-e2e}
PKG=com.y.om; MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity; SZ=moe.shizuku.privileged.api
OTHER=org.example.om53
D=/storage/emulated/0/Android/data/$OTHER; R=/data/media/0/Android/data/$OTHER
X=/storage/emulated/0/om53_out
W=$(mktemp -d); mkdir -p "$OUT"; FAILED=0
trap 'rm -rf "$W"' EXIT
log() { echo "$*" | tee -a "$OUT/result.txt"; }
pass() { log "PASS  $*"; }; fail() { log "FAIL  $*"; FAILED=1; }
stop() { log "FAIL  $*"; log "SOME FAILED"; exit 1; }
shot() { timeout 30 adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }
ui() { timeout 60 adb shell "rm -f /data/local/tmp/ui.xml; for i in 1 2 3; do uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; [ -s /data/local/tmp/ui.xml ] && break; done; cat /data/local/tmp/ui.xml" 2>/dev/null; }
texts() { ui | grep -o ' text="[^"]*"' | cut -d'"' -f2 | grep . | tr '\n' '|'; }
top() { adb shell dumpsys activity activities 2>/dev/null | grep -m1 -E 'topResumedActivity|mResumedActivity|ResumedActivity:'; }
# tap <text>: false when it is not on the screen.
tap() {
    local p; p=$(ui | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if " text=\"%s\"" % sys.argv[1] in n:
        a, b, c, d = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups()); print((a + c) // 2, (b + d) // 2); break
' "$1")
    [ -n "$p" ] || return 1
    # shellcheck disable=SC2086
    adb shell input tap $p; sleep 4
}
# wait_for <text>: true as soon as it is on the screen.
wait_for() {
    T=
    for _ in $(seq 1 "${2:-8}"); do T=$(texts); case "$T" in *"$1"*) return 0 ;; esac; sleep 1; done
    return 1
}
view() { timeout 60 adb shell am start -W -n $MAIN -a android.intent.action.VIEW --es $PKG.extra.PATH_URI "'$1'" >/dev/null 2>&1; sleep 4; }
sums() { (cd "$1" 2>/dev/null && find . -type f -exec md5sum {} + | sort -k2 | md5sum | cut -c1-32); }
# extracted <name> <folder on the phone> <folder here with what it should have>
extracted() {
    local got= want; want=$(sums "$3")
    for _ in $(seq 1 15); do
        rm -rf "$W/got"; adb pull "$2" "$W/got" >/dev/null 2>&1; got=$(sums "$W/got")
        [ "$got" = "$want" ] && break; sleep 2
    done
    shot "$1"
    if [ -d "$W/got" ] && [ "$got" = "$want" ]; then pass "$1: every file is identical"
    else fail "$1: $(adb shell "find $2 2>&1" | tr '\r\n' '  ' | cut -c1-400) · $(texts | cut -c1-300)"; fi
}

adb shell settings put global hide_error_dialogs 1
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); log "API $API"
[ "$API" -ge 30 ] || stop "Android/data is only closed to other apps since Android 11 (API 30)"
python3 - "$W" <<'P' || stop "the test archive could not be made"
import os, random, sys, zipfile
root = os.path.join(sys.argv[1], "tree"); noise = random.Random(53)
files = {
    "om53_top.txt": b"top\n",
    "om53_docs/om53_inner.txt": b"text inside an archive of Android/data\n" * 20,
    "om53_docs/om53_deep/om53_last.txt": b"last\n",
    "om53_docs/noise.bin": noise.randbytes(700_000),
}
with zipfile.ZipFile(os.path.join(sys.argv[1], "om53.zip"), "w", zipfile.ZIP_DEFLATED) as z:
    for name, data in files.items():
        path = os.path.join(root, name); os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f: f.write(data)
        z.writestr(name, data)
P

# As root, below the storage the apps see: with the owner, group (ext_data_rw) and label it has there.
adb push "$W/om53.zip" /data/local/tmp/om53.zip >/dev/null || stop "adb push"
adb root >/dev/null; sleep 3; adb wait-for-device
adb shell "rm -rf $R && mkdir -p $R/files && cp /data/local/tmp/om53.zip $R/files/om53.zip && echo hi > $R/files/om53_neighbour.txt \
    && chown -R 10234:1078 $R && chmod 2770 $R $R/files && chmod 660 $R/files/om53.zip $R/files/om53_neighbour.txt \
    && chcon -R \$(ls -dZ /data/media/0/Android/data | cut -d' ' -f1) $R; rm -f /data/local/tmp/om53.zip; ls -laZ $R/files" | tee -a "$OUT/result.txt"
adb unroot >/dev/null; sleep 3; adb wait-for-device
[ "$(adb shell id -u | tr -d '\r')" = 2000 ] || stop "adb is still root: Shizuku would not be in adb mode"
adb shell "ls $D/files" 2>/dev/null | grep -q om53.zip || stop "the shell itself cannot see the archive: $(adb shell "ls $D/files 2>&1")"

adb uninstall $PKG >/dev/null 2>&1; adb shell pkill -f shizuku_server; sleep 1
adb install -r "$SHIZUKU_APK" | tail -1; adb install -r -t "$APK" | tail -1
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p >/dev/null 2>&1; done
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
adb shell pm grant $PKG moe.shizuku.manager.permission.API_V23
LIB=$(adb shell pm path $SZ | head -1 | cut -d: -f2 | tr -d '\r'); ABI=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')
case "$ABI" in arm64*) ABI=arm64 ;; esac
adb shell "$(dirname "$LIB")/lib/$ABI/libshizuku.so" 2>&1 | tail -2; sleep 4
adb shell ps -A | grep -q shizuku_server || stop "Shizuku is not running"
adb logcat -c
adb shell "rm -rf $X; mkdir -p $X"
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 8

view "file://$D/files"
if wait_for om53_neighbour.txt 30; then pass "the folder in Android/data is read through Shizuku"
else shot folder; stop "the folder in Android/data is not read through Shizuku: $(echo "$T" | cut -c1-400)"; fi
# The app must not see it by itself, or this would not test anything.
adb shell "run-as $PKG ls $D/files/om53.zip" >/dev/null 2>&1 && fail "the app sees the archive without Shizuku"

U="archive:/file://$D/files/om53.zip?/"
view "$U"
if wait_for om53_top.txt; then pass "the archive opens"; else fail "the archive opens: $(echo "$T" | cut -c1-400)"; fi
shot archive
if tap om53_docs && wait_for om53_inner.txt; then pass "its folder opens"; else fail "its folder opens: $(texts | cut -c1-400)"; fi
shot subfolder
tap om53_inner.txt || fail "the entry is not in the list"
A=
for _ in $(seq 1 8); do A=$(top); case "$A" in *TextEditorActivity*) break ;; esac; sleep 1; done
case "$A" in
    *TextEditorActivity*)
        if wait_for "text inside an archive of Android/data"; then pass "the entry opens with its text"
        else fail "the entry opens: $(echo "$T" | cut -c1-300) $(adb logcat -d | grep -m1 'OMEditor.*Open failed')"; fi ;;
    *) fail "the entry opens: on the screen is $A · $(texts | cut -c1-300)" ;;
esac
shot entry
adb shell input keyevent BACK; sleep 2

# The menu's Extract, of all of it and of one folder.
adb shell am start -n $MAIN --es DEMO_EXTRACT "$D/files/om53.zip" --es DEMO_EXTRACT_TO "$X" >/dev/null 2>&1
extracted extract_all "$X/om53" "$W/tree"
adb shell am start -n $MAIN --es DEMO_COPY_FROM "'${U}om53_docs'" --es DEMO_COPY_TO "file://$X" >/dev/null 2>&1
extracted extract_folder "$X/om53_docs" "$W/tree/om53_docs"
# Beside the archive, where the native extractor cannot write: only if Android lets the shell do it.
if adb shell "mkdir $D/files/om53_try && rmdir $D/files/om53_try" >/dev/null 2>&1; then
    adb shell am start -n $MAIN --es DEMO_EXTRACT "$D/files/om53.zip" --es DEMO_EXTRACT_TO "$D/files" >/dev/null 2>&1
    extracted extract_beside "$D/files/om53" "$W/tree"
    adb shell "cp $D/files/om53.zip $X/om53_b.zip"
    adb shell am start -n $MAIN --es DEMO_EXTRACT "$X/om53_b.zip" --es DEMO_EXTRACT_TO "$D/files" >/dev/null 2>&1
    extracted extract_into_android_data "$D/files/om53_b" "$W/tree"
else
    log "SKIP  extracting beside the archive: the shell cannot write there on this Android"
fi

# A file of the shared storage copied into the archive, which only Shizuku can write (TG #1370).
if adb shell "touch $D/files/om53_try && rm $D/files/om53_try" >/dev/null 2>&1; then
    adb shell "echo added by the app > $X/om53_added.txt"
    before=$(adb shell "stat -c '%a %U %G' $D/files/om53.zip" | tr -d '\r')
    view "$U"; wait_for om53_top.txt || fail "the archive opens to add a file: $(echo "$T" | cut -c1-300)"
    adb shell am start -n $MAIN --es SHOW_DEMO_DIALOG archive_add_here --es DEMO_FILE "$X/om53_added.txt" >/dev/null 2>&1
    if wait_for om53_added.txt 20; then pass "the added file is in the list"; else fail "the added file is in the list: $(echo "$T" | cut -c1-400)"; fi
    shot added
    adb pull "$D/files/om53.zip" "$W/added.zip" >/dev/null 2>&1
    if python3 -I - "$W/added.zip" "$W/om53.zip" <<'P'
import sys, zipfile
new, old = (zipfile.ZipFile(p) for p in sys.argv[1:3])
assert new.testzip() is None
assert set(new.namelist()) == set(old.namelist()) | {"om53_added.txt"}, new.namelist()
assert all(new.read(n) == old.read(n) for n in old.namelist())
assert new.read("om53_added.txt") == b"added by the app\n"
P
    then pass "the file is in the archive and the rest is the same"; else fail "the archive after adding a file"; fi
    after=$(adb shell "stat -c '%a %U %G' $D/files/om53.zip" | tr -d '\r')
    log "archive before: $before, after: $after"
    adb shell "ls -a $D/files" | grep -q om-tmp && fail "a temporary file was left beside the archive"
else
    log "SKIP  adding to the archive: the shell cannot write there on this Android"
fi

# Deleted for real while it is open: the app leaves it for the folder it was in.
view "$U"; wait_for om53_top.txt || fail "the archive opens again: $(echo "$T" | cut -c1-300)"
adb shell "rm -f $D/files/om53.zip" >/dev/null 2>&1
adb shell "su 0 rm -f $R/files/om53.zip" >/dev/null 2>&1; sleep 2
if adb shell "ls $D/files/om53.zip" >/dev/null 2>&1; then
    log "SKIP  deleted archive: Android still shows it to the shell"
else
    tap om53_docs || fail "the list of the deleted archive is not on the screen"
    shot deleted
    if wait_for om53_neighbour.txt; then pass "a deleted archive is left for its folder"
    else fail "a deleted archive is left for its folder: $(echo "$T" | cut -c1-400)"; fi
fi

adb logcat -d > "$OUT/logcat.txt"
if grep -q "Process: $PKG" "$OUT/logcat.txt"; then fail "the app crashed"; grep -A12 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -30; fi
adb shell am force-stop $PKG; adb shell "rm -rf $X $D" >/dev/null 2>&1; adb shell "su 0 rm -rf $R" >/dev/null 2>&1
[ $FAILED = 0 ] && log "ALL PASSED" || { log "SOME FAILED"; exit 1; }
