#!/bin/bash
# Drives, end to end (docs/drives.md): a UDisks2 of its own on a bus of its own, a loop device standing for a stick,
# and prism asked to do to it what it does to a stick, twice over:
#
#   1. prism's volumes against the real daemon and the real kernel (RealUDisksTest): the stick formatted and mounted,
#      held while prism writes there, refused while a file is open on it, renamed, taken away by two at once, and
#      formatted again as each file system this machine can make;
#   2. prism's app image on a headless sway, a pointer pressing as a hand does: the stick listed, mounted by a click,
#      not let go of while a program has a file open there, taken away once it has not, and formatted from its window.
#
# Run as root (it attaches a loop device and starts daemons), after `./gradlew :app:createDistributable` for the
# second part. Needs udisks2, dbus-daemon, e2fsprogs and dosfstools; and for the second part sway, grim, python3 with
# venv, libwayland-dev (for wayland.xml), and network to fetch pywayland and the pointer's protocol once. The rows
# pressed are where they are in a sidebar that lists no drive but the root and this one. Prints PASSED or FAILED.
set -u
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
prism="$root/app/build/compose/binaries/main/app/prism/bin/prism"
[ "$(id -u)" = 0 ] || { echo "run as root: this attaches a loop device and starts a UDisks2 of its own"; exit 1; }
work=$(mktemp -d /tmp/prism-drives-check.XXXXXX)
failed=0
check() { if eval "$2"; then echo "ok: $1"; else echo "FAILED: $1"; failed=1; fi; }
first() { for each in "$@"; do [ -x "$each" ] && { echo "$each"; return; }; done; }

# What is started here is stopped here, and nothing else.
udevd=""; bus=""; udisks=""; sway=""; loop=""; holder=""
finish() {
  pkill -f "$prism" 2>/dev/null
  [ -n "$holder" ] && kill "$holder" 2>/dev/null
  [ -n "$sway" ] && kill "$sway" 2>/dev/null
  if [ -n "$loop" ]; then
    for part in "$loop"p* "$loop"; do umount "$part" 2>/dev/null; done
  fi
  [ -n "$udisks" ] && kill "$udisks" 2>/dev/null
  [ -n "$bus" ] && kill "$bus" 2>/dev/null
  [ -n "$loop" ] && losetup -d "$loop" 2>/dev/null
  [ -n "$udevd" ] && kill "$udevd" 2>/dev/null
}
trap finish EXIT

# udev tells UDisks2 what a device holds: one is started where the machine (a container) runs none.
if ! pgrep -x systemd-udevd > /dev/null; then
  "$(first /lib/systemd/systemd-udevd /usr/lib/systemd/systemd-udevd)" --daemon && udevd=$(pgrep -x systemd-udevd | head -1)
fi

# A system bus of its own, so that the machine's UDisks2, where it has one, is not the one asked.
cat > "$work/bus.conf" <<CONF
<!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN"
 "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
<busconfig>
  <type>system</type>
  <listen>unix:path=$work/bus.sock</listen>
  <auth>EXTERNAL</auth>
  <policy context="default">
    <allow user="*"/><allow own="*"/><allow send_destination="*"/><allow receive_sender="*"/>
  </policy>
</busconfig>
CONF
bus=$(dbus-daemon --config-file="$work/bus.conf" --fork --print-pid) || exit 1
export DBUS_SYSTEM_BUS_ADDRESS="unix:path=$work/bus.sock"
"$(first /usr/libexec/udisks2/udisksd /usr/lib/udisks2/udisksd /usr/libexec/udisksd)" --no-debug > "$work/udisksd.log" 2>&1 &
udisks=$!

# The stick: 256 MB of a file, as a block device whose partitions the kernel reads, as it reads a stick's.
truncate -s 256M "$work/stick.img"
loop=$(losetup --find --show --partscan "$work/stick.img") || exit 1
sleep 2
echo "== the stick is $loop, UDisks2 is on $DBUS_SYSTEM_BUS_ADDRESS"

# 1. prism's volumes, against the daemon.
(cd "$root" && ./gradlew --console=plain :desktop:test --tests '*RealUDisksTest*' \
  -Pdrives.bus="$DBUS_SYSTEM_BUS_ADDRESS" -Pdrives.device="$loop" > "$work/gradle.log" 2>&1)
check "prism formats, mounts, holds, renames and takes away a stick through the real UDisks2" \
  "grep -q 'tests=\"1\" skipped=\"0\" failures=\"0\" errors=\"0\"' \
    '$root/desktop/build/test-results/test/TEST-prism.desktop.freedesktop.RealUDisksTest.xml'"

# 2. The app, in windows.
if [ ! -x "$prism" ] || ! command -v sway > /dev/null || ! command -v grim > /dev/null; then
  echo "== the windows are not tried: they need the app image, sway and grim"
  [ $failed = 0 ] && echo PASSED || echo FAILED
  exit $failed
fi

# As a stick comes from the shop, but ext4, which every kernel mounts; named to be listed first after the root.
for part in "$loop"p*; do umount "$part" 2>/dev/null; done
umount "$loop" 2>/dev/null
wipefs -qa "$loop" && mkfs.ext4 -q -F -L AAPRISM "$loop" && partprobe "$loop" 2>/dev/null
udevadm trigger --action=change "$loop"; udevadm settle 2>/dev/null; sleep 1

python3 -m venv "$work/venv" > /dev/null && "$work/venv/bin/pip" install --quiet pywayland || exit 1
curl -sSf -o "$work/virtual-pointer.xml" \
  https://raw.githubusercontent.com/swaywm/wlr-protocols/master/unstable/wlr-virtual-pointer-unstable-v1.xml || exit 1
"$work/venv/bin/python" -m pywayland.scanner -i /usr/share/wayland/wayland.xml "$work/virtual-pointer.xml" \
  -o "$work/protocols" 2> /dev/null || exit 1

export XDG_RUNTIME_DIR="$work/runtime" XDG_CONFIG_HOME="$work/config" XDG_DATA_HOME="$work/data"
export XDG_STATE_HOME="$work/state" XDG_CACHE_HOME="$work/cache"
mkdir -p "$XDG_RUNTIME_DIR" "$work/folder" && chmod 700 "$XDG_RUNTIME_DIR"
printf 'output HEADLESS-1 resolution 1280x800\ndefault_border none\n' > "$work/sway.conf"
WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDERER=pixman sway -c "$work/sway.conf" > "$work/sway.log" 2>&1 &
sway=$!
sleep 2
export WAYLAND_DISPLAY=$(cd "$XDG_RUNTIME_DIR" && ls wayland-* | grep -v lock | head -1)

pointer() { printf '%s\n' "sleep 0.5" "$@" | timeout 60 "$work/venv/bin/python" "$here/../wayland/pointer.py" 1280 800 "$work/protocols" >> "$work/pointer.log" 2>&1; }
click() { pointer "abs $1 $2" "sleep 0.3" "press" "release" "sleep ${3:-3}"; }
mounted() { findmnt -no TARGET "$1" 2> /dev/null | head -1; }

# A loop device is no USB stick, and is formatted only where prism is told this is a test (prism.drives.loops).
(JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Dprism.drives.loops=1" env -u DISPLAY timeout 300 "$prism" explore "$work/folder" \
  > "$work/prism.log" 2>&1 &)
sleep 10
grim "$work/1-listed.png"
check "plugged in, the stick is not mounted by prism unasked" "[ -z \"\$(mounted $loop)\" ]"

# Its row, sixth in the sidebar: a click mounts it and goes there.
click 100 314
at=$(mounted "$loop")
grim "$work/2-mounted.png"
check "a click on the stick's row mounts it" "[ -n '$at' ]"

# A program with a file open there: the button on its row asks, the system refuses, and it stays.
echo hello > "$at/film.txt"
tail -f "$at/film.txt" > /dev/null 2>&1 &
holder=$!
sleep 0.5
click 199 314
grim "$work/3-in-use.png"
check "a stick a program has a file open on is not taken away" "[ -n \"\$(mounted $loop)\" ]"
kill $holder; holder=""; sleep 0.5

# The notice answered, and asked again with nothing open there: unmounted, the file on it.
click 893 440 1
click 199 314
grim "$work/4-taken-away.png"
check "with nothing open there, it is taken away" "[ -z \"\$(mounted $loop)\" ]"
check "what was written there is on it" "[ \"\$(debugfs -R 'cat film.txt' $loop 2> /dev/null)\" = hello ]"

# Its menu, not mounted: Mount, Rename…, Format…; the window that formats, as it starts; and its red button.
pointer "abs 100 314" "sleep 0.3" "rpress" "rrelease" "sleep 1.5"
grim "$work/5-menu.png"
click 150 412 2
grim "$work/6-format.png"
click 843 623 8
grim "$work/7-formatted.png"
check "its window formats it: one FAT32 partition, named as it was, on a new MBR" \
  "[ \"\$(lsblk -no PTTYPE $loop | head -1)\" = dos ] && [ \"\$(lsblk -no FSTYPE,LABEL ${loop}p1 | tr -s ' ')\" = 'vfat AAPRISM' ]"
if grep -qw vfat /proc/filesystems; then
  check "and it is mounted" "[ -n \"\$(mounted ${loop}p1)\" ]"
else
  echo "note: this kernel mounts no FAT, so the stick is formatted and prism says it was not mounted"
fi

echo "== screenshots and logs in $work"
[ $failed = 0 ] && echo PASSED || echo FAILED
exit $failed
