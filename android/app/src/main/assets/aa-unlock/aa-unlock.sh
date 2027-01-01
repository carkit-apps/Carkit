#!/system/bin/sh
# aa-unlock.sh receiver 260430, gear P: the Android Auto receiver's runtime patch.
# Do not edit by hand: its values belong to the one file it was made for.
#
#   su 0 sh aa-unlock.sh apply      build the patched copy from the car's own APK (checked byte for byte first) in
#                                   /data/local/tmp/aa-unlock and bind-mount it over the original, in init's mount namespace; an
#                                   earlier patch of ours that is still mounted (EARLIER_SHAS) is taken away first
#   su 0 sh aa-unlock.sh restart    restart the receiver's processes so that they load what is mounted now; refused
#                                   while an Android Auto session runs (TCP 40203 established), unless "restart force"
#   su 0 sh aa-unlock.sh remove     take the mount away (the running receiver keeps its code until it restarts)
#   su 0 sh aa-unlock.sh status     what is mounted, and which code each of the receiver's processes runs
#
# "aa-unlock: process <pid> code patched|original|none" (status, and restart for the new processes): patched = the
# process has the patched copy mapped (the device and inode of the copy), original = it has another file at the
# target mapped, or a copy that is not the current one (an earlier patch), none = it has not mapped the APK (yet).
#
# Nothing in /system_ext is written. A restart of the head unit takes the mount away by itself. Lines starting with
# "aa-unlock:" are for programs (Carkit, tools\aa-unlock.ps1); the last one is "aa-unlock: done <cmd> ok|failed".
T="/system_ext/app/XCAndroidAuto/XCAndroidAuto.apk"
P="com.ecarx.android.auto"
D="/data/local/tmp/aa-unlock"
F="$D/XCAndroidAuto.apk"
ORIG_SHA=9ed9deebdcd9d84bad2bbf7d583c07125bd4f671d96d137b00d8e6002d38bc47
PATCHED_SHA=7e329d6750aa99e95f615397833ee775146661609ae27aed4f1fc660404dd48a
# earlier patched copies for the same original; apply replaces one of them when it is mounted
EARLIER_SHAS="2f279ba5756ad772eae7dcc3d0e802ec3d348248be03095b3b6bfec5aa016664 afbbb8a13edb11d97f984e40069de485b8b49170e2f0730bed0d3ca9d86f5c43 0e9f8bf5d3f0aefc720b19696e8c7349f939a8b68b29a30cc898a0d663a14b7c"
SIZE=28400048
AAPORT=40203
CMD=$1

say() { echo "aa-unlock: $*"; }
end() { say "done $CMD $1"; [ "$1" = ok ]; exit $?; }
fail() { say "error $*"; end failed; }
mounted() { grep -F -q " $T " /proc/1/mounts; }
sha() { sha256sum "$1" 2>/dev/null | cut -d ' ' -f 1; }
ctx() { ls -Zd "$1" 2>/dev/null | cut -d ' ' -f 1; }
pids() {
    ps -A -o PID,NAME 2>/dev/null | while read -r pid name; do
        case "$name" in "$P"|"$P":*) echo "$pid";; esac
    done
}
# an Android Auto session: an established TCP connection on the receiver's port (wireless Android Auto), IPv4 or IPv6
aa_session() {
    port=$(printf '%04X' "$AAPORT")
    cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | while read -r sl local remote st rest; do
        case "$local" in *:"$port") [ "$st" = 01 ] && { echo yes; break; };; esac
    done
}
# which code a process runs: patched (it maps the copy: same device and inode), original (it maps the target, or an
# earlier copy whose mount apply took away: such a file shows as "/" or "/ (deleted)" on the copy's device), none
# (not mapped yet)
code_of() {
    fdev=$(stat -c %d "$F" 2>/dev/null); fino=$(stat -c %i "$F" 2>/dev/null)
    r=none
    while read -r range perms off dev ino path; do
        case "$path" in
            "$T"|"$T "*) r=original; [ -n "$fino" ] && [ "$ino" = "$fino" ] || continue ;;
            "/"|"/ (deleted)") ;;
            *) continue ;;
        esac
        ma=${dev%%:*}; mi=${dev##*:}
        d=$(( (16#$mi & 255) | (16#$ma << 8) | ((16#$mi & ~255) << 12) ))
        [ "$d" = "$fdev" ] || continue
        [ -n "$fino" ] && [ "$ino" = "$fino" ] && { echo patched; return; }
        r=original
    done < "/proc/$1/maps"
    echo "$r"
}
same_ns() { [ "$(readlink /proc/self/ns/mnt)" = "$(readlink /proc/1/ns/mnt)" ]; }

check_root() {
    [ "$(id -u)" = 0 ] || fail "not-root (run as: su 0 sh $0 $CMD)"
    same_ns || fail "not-in-init-namespace (mount would not be seen by apps)"
}

build_copy() {
    mkdir -p "$D" || fail "mkdir $D"
    chmod 755 "$D"
    [ "$(sha "$F")" = "$PATCHED_SHA" ] && return 0
    cp "$T" "$F.new" || fail "copy"
    [ "$(stat -c %s "$F.new")" = "$SIZE" ] || { rm -f "$F.new"; fail "copy-size"; }
    printf '\340\213\225\215' | dd of="$F.new" bs=1 seek=1742 conv=notrunc 2>/dev/null || fail write-1742
    printf '\021\237\363\156\226\102\273\361\260\326\233\040\204\234\202\370\032\225\062\304\072\374\034\170' | dd of="$F.new" bs=1 seek=1784 conv=notrunc 2>/dev/null || fail write-1784
    printf '\000' | dd of="$F.new" bs=1 seek=3157240 conv=notrunc 2>/dev/null || fail write-3157240
    printf '\023\002\145' | dd of="$F.new" bs=1 seek=3160018 conv=notrunc 2>/dev/null || fail write-3160018
    printf '\340\213\225\215' | dd of="$F.new" bs=1 seek=28360886 conv=notrunc 2>/dev/null || fail write-28360886
    [ "$(sha "$F.new")" = "$PATCHED_SHA" ] || { rm -f "$F.new"; fail "patched-copy-wrong (sha256 $(sha "$F.new"))"; }
    mv "$F.new" "$F" || fail "rename"
}

# Takes every mount at the target away. A process that has the file mapped (the running receiver) makes a plain
# umount fail with EBUSY: the mount is then detached (umount -l). Processes started from now on see the original; the
# running one keeps the code it loaded until it restarts. Sets n (mounts taken away).
unmount_all() {
    n=0
    while mounted && [ $n -lt 10 ]; do umount "$T" 2>/dev/null || umount -l "$T" || break; n=$((n + 1)); done
    ! mounted
}

apply() {
    check_root
    if mounted; then
        s=$(sha "$T")
        [ "$s" = "$PATCHED_SHA" ] && { say "already-applied"; end ok; }
        case " $EARLIER_SHAS " in
            *" $s "*)
                [ -n "$s" ] || fail "something-else-mounted $T (unreadable)"
                unmount_all || fail "earlier-patch-still-mounted"
                say "replaced-earlier-patch $s ($n)" ;;
            *) fail "something-else-mounted $T (sha256 $s)" ;;
        esac
    fi
    [ -f "$T" ] || fail "no-target $T"
    s=$(sha "$T")
    [ "$s" = "$ORIG_SHA" ] || fail "receiver-changed sha256 $s (made for $ORIG_SHA): not applied"
    build_copy
    c=$(ctx "$T")
    chown 0:0 "$F" && chmod 644 "$F" || fail "chmod"
    [ -n "$c" ] && { chcon "$c" "$F" || fail "chcon $c"; }
    mount -o bind "$F" "$T" || fail "mount"
    mounted || fail "mount-not-in-init-table"
    s=$(sha "$T")
    [ "$s" = "$PATCHED_SHA" ] || { umount "$T"; fail "mounted-file-reads-wrong $s"; }
    say "applied $T label $(ctx "$T")"
    end ok
}

restart() {
    check_root
    if [ "$2" != force ] && [ "$(aa_session)" = yes ]; then say "refused aa-session (TCP $AAPORT established)"; end failed; fi
    old=$(pids | tr '\n' ' ')
    if [ -z "$old" ]; then say "not-running (it loads what is mounted when it starts)"; end ok; fi
    case "$2" in
        force-stop) am force-stop --user all "$P" ;;
        *) kill -9 $old ;;
    esac
    n=0; new=""
    while [ $n -lt 40 ]; do
        sleep 0.5; n=$((n + 1))
        new=""
        for p in $(pids); do case " $old " in *" $p "*) ;; *) new="$new $p";; esac; done
        [ -n "$new" ] && break
    done
    if [ -z "$new" ]; then say "restarted old=[$old] new=[] (not back within 20 s; it loads the mount when it starts)"; end ok; fi
    # wait (up to 10 s) until the new processes have mapped the APK, then say which code they run
    n=0
    while [ $n -lt 20 ]; do
        sleep 0.5; n=$((n + 1))
        waiting=no
        for p in $new; do [ "$(code_of "$p")" = none ] && waiting=yes; done
        [ "$waiting" = no ] && break
    done
    for p in $new; do say "process $p code $(code_of "$p")"; done
    say "restarted old=[$old] new=[$new]"
    end ok
}

remove() {
    check_root
    unmount_all || fail "still-mounted"
    say "removed ($n)"
    end ok
}

status() {
    m=no; mounted && m=yes
    say "mounted $m"
    say "aa-session $( [ "$(aa_session)" = yes ] && echo yes || echo no)"
    say "selinux $(getenforce 2>/dev/null)"
    [ "$2" = full ] && say "target-sha256 $(sha "$T") (original $ORIG_SHA, patched $PATCHED_SHA)"
    n=0
    for p in $(pids); do say "process $p code $(code_of "$p")"; n=$((n + 1)); done
    [ $n = 0 ] && say "not-running"
    end ok
}

case "$CMD" in
    apply) apply ;;
    restart) restart "$@" ;;
    remove) remove ;;
    status) status "$@" ;;
    *) echo "usage: su 0 sh $0 apply|restart [force|force-stop]|remove|status [full]"; exit 2 ;;
esac
