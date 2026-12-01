#!/vendor/bin/sh
#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#
# Rebuilds zram0 for the DeviceSettings kernel manager.
#
#   $1  size as percent of MemTotal: 0, 25, 50, 75, 100. Empty (or anything
#       else) restores the vendor default from init.kernel.post_boot-memory.sh.
#       0 leaves zram reset, i.e. no compressed swap.
#   $2  compression algorithm; must be listed in comp_algorithm. Empty or
#       "keep" keeps the current one (lz4 on the default path).
#
# init passes "default"/"keep" when the props are unset or empty, since an
# empty ${prop} would make it refuse to start the service.
#
# Started by init (init.kernel_manager.rc) in vendor_qti_init_shell, the
# domain the QTI post-boot script uses for the same swapoff/mkswap/swapon.

ZRAM=/sys/block/zram0
DEV=/dev/block/zram0
TAG=kernel_manager_zram

say() {
    log -p i -t $TAG "$*" 2>/dev/null
}

fail() {
    log -p e -t $TAG "$*" 2>/dev/null
    exit 1
}

[ -e $ZRAM/disksize ] || fail "no zram0"

PCT="$1"
ALGO="$2"
[ "$ALGO" = "keep" ] && ALGO=""

# Size in MiB
mem_kb=$(grep MemTotal /proc/meminfo | tr -s ' ' | cut -d ' ' -f 2)
[ -n "$mem_kb" ] || fail "cannot read MemTotal"
case "$PCT" in
    0|25|50|75|100)
        size_mb=$(( mem_kb / 1024 * PCT / 100 ))
        ;;
    *)
        # Same formula as configure_zram_parameters(): 75% of the rounded-up
        # RAM size, capped at 6 GiB, lz4.
        PCT=default
        ram_gb=$(( mem_kb / 1048576 + 1 ))
        size_mb=$(( ram_gb * 1024 * 3 / 4 ))
        [ $size_mb -gt 6144 ] && size_mb=6144
        [ -z "$ALGO" ] && ALGO=lz4
        ;;
esac

# Validate the algorithm against what the kernel offers ("lzo [lz4] zstd").
avail=$(cat $ZRAM/comp_algorithm | tr -d '[]')
if [ -n "$ALGO" ]; then
    found=0
    for a in $avail; do
        [ "$a" = "$ALGO" ] && found=1
    done
    [ $found -eq 1 ] || fail "unsupported algorithm '$ALGO' (have: $avail)"
else
    ALGO=$(cat $ZRAM/comp_algorithm | sed 's/.*\[\([^]]*\)\].*/\1/')
fi

say "reconfigure: size=$PCT (${size_mb}M) algo=$ALGO"

# Swapped-out pages are pulled back into RAM here. If there is not enough
# free memory this fails, and zram0 is left exactly as it was.
if [ "$(cat $ZRAM/disksize)" != "0" ]; then
    swapoff $DEV 2>/dev/null
    # swapoff fails both when it is busy and when zram0 was never swapped
    # on; reset tells the two apart (EBUSY while still in use).
fi
echo 1 > $ZRAM/reset || fail "reset failed (zram0 still in use)"

echo "$ALGO" > $ZRAM/comp_algorithm || fail "cannot set algorithm $ALGO"

if [ "$PCT" = "0" ]; then
    say "zram disabled"
    exit 0
fi

[ -e $ZRAM/use_dedup ] && echo 1 > $ZRAM/use_dedup
echo "${size_mb}M" > $ZRAM/disksize || fail "cannot set disksize ${size_mb}M"
mkswap $DEV >/dev/null || fail "mkswap failed"
swapon $DEV -p 32758 || fail "swapon failed"
say "zram active: ${size_mb}M $ALGO"
