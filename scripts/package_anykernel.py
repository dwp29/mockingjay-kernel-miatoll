#!/usr/bin/env python3
"""Package Mockingjay Kernel v1.3 Universal KSU and Non-KSU AnyKernel3 zips + signed modules + boot log collector."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import zipfile

DONOR_ZIP = Path("/tmp/ref-synthetica/release/Synthetica-2.0.zip")
DONOR_KSUD = Path("/tmp/build-cache/donors/ksud")
DONOR_REZYGISK = Path("/tmp/build-cache/donors/ReZygisk-v1.0.0-release.zip")
FIX_AVB_ARM = Path("/tmp/build-cache/fix-avb-arm")
REF_COLLECTOR_SH = Path("/tmp/ref-synthetica/build-kit/ci/log-collector/collector.sh")
EXPECTED_KSUD_SHA = "52ba3da465459bfbac98dd25c53f8d31f93ee5a8ee89d84f67a28fe0d18cdef2"
EXPECTED_REZYGISK_SHA = "7904649b8dcaf2b060c3432df4fee302aeb1258da199d2b425335e82d49510e6"
EXPECTED_CORE_SHA = "0544478d92865e2f16aab00676de475af8bbbb0abecea738716f4aea3f484c9b"
MARKER = b"  blockdev --setrw $BLOCK 2>/dev/null;\n"
RAMDISK_CP_OLD = b'[ "$ramdisk" ] && cp -f $ramdisk ramdisk.cpio;'
RAMDISK_CP_NEW = b'[ "$ramdisk" ] && [ "$ramdisk" != "$SPLITIMG/ramdisk.cpio" ] && cp -f $ramdisk ramdisk.cpio;'
AVB_PATCH = (
    b'  # Cross-ROM unsigned embedded AVB repair (Project Infinity X 4.1/4.3 A17, ColorOS 17 port, etc.).\n'
    b'  # Non-AVB or signed-AVB boot images pass through untouched.\n'
    b'  mj_orig_sha=$($BIN/busybox sha256sum "$BOOTIMG" | $BIN/busybox cut -d\' \' -f1);\n'
    b'  if [ "$mj_orig_sha" = "d33c01c2fd84faff24c8b80b60ed32df735fc966cff2472b1d30403c3e6fec1f" ]; then\n'
    b'    ui_print "Infinity 4.1: repairing unsigned embedded AVB hash...";\n'
    b'    "$BIN/fix-avb" "$AKHOME/boot-new.img" "$BIN/busybox" || abort "AVB repair failed; boot not written.";\n'
    b'  else\n'
    b'    "$BIN/fix-avb" --if-unsigned "$AKHOME/boot-new.img" "$BIN/busybox" || abort "Unsigned AVB repair failed; boot not written.";\n'
    b'  fi;\n'
)

BANNER = r"""  __  __            _    _             _
 |  \/  | ___   ___| | _(_)_ __   __ _(_) __ _ _   _
 | |\/| |/ _ \ / __| |/ / | '_ \ / _` | |/ _` | | | |
 | |  | | (_) | (__|   <| | | | | (_| | | (_| | |_| |
 |_|  |_|\___/ \___|_|\_\_|_| |_|\__, |_|\__,_|\__, |
                                 |___/         |___/
    Mockingjay Kernel v1.3 | miatoll (A10-A17 + ColorOS)
""".encode("ascii")


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def patch_update_binary_devicecheck(ub_text: str) -> str:
    ub_text = ub_text.replace("show_progress 1.34 25;", "show_progress 1.0 0;")
    ub_text = ub_text.replace('unzip -o "$ZIPFILE";', 'unzip -qo "$ZIPFILE";')
    old_block = (
        '  vendordevice=$(getprop ro.product.vendor.device 2>/dev/null);\n'
        '  vendorproduct=$(getprop ro.vendor.product.device 2>/dev/null);\n'
        '  for testname in $(grep \'^device.name.*=\' anykernel.sh | cut -d= -f2-); do\n'
        '    for devicename in $device $product $vendordevice $vendorproduct; do'
    )
    new_block = (
        '  vendordevice=$(getprop ro.product.vendor.device 2>/dev/null);\n'
        '  vendorproduct=$(getprop ro.vendor.product.device 2>/dev/null);\n'
        '  hwname=$(getprop ro.boot.hwname 2>/dev/null);\n'
        '  boardname=$(getprop ro.product.board 2>/dev/null);\n'
        '  cmdhw=$(sed -n \'s/.*androidboot\\.hwname=\\([^ ]*\\).*/\\1/p\' /proc/cmdline 2>/dev/null);\n'
        '  for testname in $(grep \'^device.name.*=\' anykernel.sh | cut -d= -f2-); do\n'
        '    for devicename in $device $product $vendordevice $vendorproduct $hwname $boardname $cmdhw; do'
    )
    assert old_block in ub_text, "Could not locate do_devicecheck block in update-binary"
    return ub_text.replace(old_block, new_block, 1)


def build_anykernel_sh(variant: str) -> bytes:
    is_ksu = variant == "ksu"
    uname = "4.14.357-openela-mockingjay-1.3" if is_ksu else "4.14.357-openela-mockingjay-1.3-nonksu"
    root_line = (
        "KernelSU-Next (UAPI v4) + SUSFS v2.4.0 + NoMount + Embedded ReZygisk (Safe First-Boot) + Safe Bootloader Spoof"
        if is_ksu
        else "Non-KSU (Zero Root Traces) + Safe Kernel Bootloader Locked Spoof + ColorOS 17 Ready"
    )
    kstring = f"Mockingjay 1.3 {'KSU' if is_ksu else 'Non-KSU'} — miatoll (A10-A17 + ColorOS 17)"

    ksud_block = ""
    if is_ksu:
        ksud_block = """
# --- Root userspace: ksud + safe offline ReZygisk staging (KSU variant only) -
if [ -f ./ksud ]; then
  ui_print "[3/4] Installing ksud & staging offline ReZygisk...";
  mkdir -p /data 2>/dev/null;
  mount -o rw /data 2>/dev/null;
  [ -d /data/adb ] || mount -t f2fs -o rw /dev/block/by-name/userdata /data 2>/dev/null;
  [ -d /data/adb ] || mount -t f2fs -o rw /dev/block/bootdevice/by-name/userdata /data 2>/dev/null;
  [ -d /data/adb ] || mount -t ext4 -o rw /dev/block/by-name/userdata /data 2>/dev/null;
  [ -d /data/adb ] || mount -t ext4 -o rw /dev/block/bootdevice/by-name/userdata /data 2>/dev/null;
  mount -o rw,remount /data 2>/dev/null;
  if [ -d /data/adb ]; then
    cp -f ./ksud /data/adb/ksud;
    chown 0:0 /data/adb/ksud 2>/dev/null;
    chmod 0755 /data/adb/ksud 2>/dev/null;
    mkdir -p /data/adb/ksu/bin /data/adb/ksu/log /data/adb/ksu/cache 2>/dev/null;
    mkdir -p /data/adb/modules /data/adb/modules_update /data/adb/service.d /data/adb/post-fs-data.d /data/adb/post-mount.d 2>/dev/null;
    chcon u:object_r:ksu_file:s0 /data/adb/ksud 2>/dev/null;
    cat > /data/adb/service.d/00-mockingjay-bootlocked.sh <<'MJEOF'
#!/system/bin/sh
(
  i=0
  while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 90 ]; do
    sleep 2
    i=$((i + 1))
  done
  if [ "$(getprop sys.boot_completed)" = "1" ]; then
    mkdir -p /data/adb/ksu 2>/dev/null
    touch /data/adb/ksu/.mj_boot_ok 2>/dev/null
  fi
  [ -x /data/adb/ksud ] || exit 0
  /data/adb/ksud resetprop -n ro.boot.verifiedbootstate green
  /data/adb/ksud resetprop -n ro.boot.flash.locked 1
  /data/adb/ksud resetprop -n ro.boot.vbmeta.device_state locked
  /data/adb/ksud resetprop -n ro.boot.veritymode enforcing
  /data/adb/ksud resetprop -n ro.boot.warranty_bit 0
) >/dev/null 2>&1 &
MJEOF
    chown 0:0 /data/adb/service.d/00-mockingjay-bootlocked.sh 2>/dev/null;
    chmod 0755 /data/adb/service.d/00-mockingjay-bootlocked.sh 2>/dev/null;

    # Always stage offline ReZygisk archive in ksu cache
    if [ -f ./rezygisk.zip ]; then
      cp -f ./rezygisk.zip /data/adb/ksu/cache/ReZygisk-v1.0.0-release.zip 2>/dev/null;
      chmod 0644 /data/adb/ksu/cache/ReZygisk-v1.0.0-release.zip 2>/dev/null;
    fi

    # Pre-extract ReZygisk v1.0.0 offline if no Zygisk engine exists yet
    if [ -f ./rezygisk.zip ] && [ ! -d /data/adb/modules/rezygisk ] && [ ! -d /data/adb/modules/zygisksu ]; then
      ui_print "Staging embedded ReZygisk v1.0.0 (offline)...";
      RZTMP="/tmp/mj_rezygisk_extract";
      RZDIR="/data/adb/modules/rezygisk";
      rm -rf "$RZTMP" "$RZDIR";
      mkdir -p "$RZTMP" "$RZDIR/bin" "$RZDIR/lib" "$RZDIR/lib64" "$RZDIR/webroot";
      if $BIN/busybox unzip -qo ./rezygisk.zip -d "$RZTMP" 2>/dev/null; then
        for f in module.prop post-fs-data.sh service.sh uninstall.sh sepolicy.rule; do
          [ -f "$RZTMP/$f" ] && cp -f "$RZTMP/$f" "$RZDIR/$f";
        done
        cp -f "$RZDIR/module.prop" "$RZDIR/module.prop.bak" 2>/dev/null;
        [ -f "$RZTMP/rezygisk.sh" ] && {
          cp -f "$RZTMP/rezygisk.sh" /data/adb/post-fs-data.d/rezygisk.sh;
          cp -f "$RZTMP/rezygisk.sh" /data/adb/post-mount.d/rezygisk.sh;
          chmod 0755 /data/adb/post-fs-data.d/rezygisk.sh /data/adb/post-mount.d/rezygisk.sh 2>/dev/null;
        };
        [ -d "$RZTMP/webroot" ] && cp -rf "$RZTMP/webroot/"* "$RZDIR/webroot/" 2>/dev/null;
        cp -f "$RZTMP/bin/arm64-v8a/zygiskd" "$RZDIR/bin/zygiskd64" 2>/dev/null;
        cp -f "$RZTMP/lib/arm64-v8a/libzygisk.so" "$RZDIR/lib64/libzygisk.so" 2>/dev/null;
        cp -f "$RZTMP/lib/arm64-v8a/libzygisk_ptrace.so" "$RZDIR/bin/zygisk-ptrace64" 2>/dev/null;
        cp -f "$RZTMP/machikado.arm64" "$RZDIR/machikado.arm64" 2>/dev/null;
        cp -f "$RZTMP/bin/armeabi-v7a/zygiskd" "$RZDIR/bin/zygiskd32" 2>/dev/null;
        cp -f "$RZTMP/lib/armeabi-v7a/libzygisk.so" "$RZDIR/lib/libzygisk.so" 2>/dev/null;
        cp -f "$RZTMP/lib/armeabi-v7a/libzygisk_ptrace.so" "$RZDIR/bin/zygisk-ptrace32" 2>/dev/null;
        cp -f "$RZTMP/machikado.arm" "$RZDIR/machikado.arm" 2>/dev/null;
        chmod 0755 "$RZDIR/bin/"* "$RZDIR/post-fs-data.sh" "$RZDIR/service.sh" "$RZDIR/uninstall.sh" 2>/dev/null;
        chmod 0644 "$RZDIR/module.prop" "$RZDIR/module.prop.bak" "$RZDIR/sepolicy.rule" "$RZDIR/lib/"* "$RZDIR/lib64/"* 2>/dev/null;
        chcon -R u:object_r:system_lib_file:s0 "$RZDIR/lib" "$RZDIR/lib64" 2>/dev/null;
        rm -rf "$RZTMP";
        ui_print "Embedded ReZygisk v1.0.0: staged";
        log_line "rezygisk=preinstalled";
      else
        rm -rf "$RZTMP" "$RZDIR";
        ui_print "WARNING: ReZygisk extraction failed; install offline from Manager APK.";
        log_line "rezygisk=extract-failed";
      fi
    else
      log_line "rezygisk=skipped-existing";
    fi

    # Safe first-boot guard: prevent zygisk-ptrace64 from attaching to PID 1 init
    # before Port/OEM ROM (e.g. ColorOS 17) finishes at least one clean boot.
    if [ -d /data/adb/modules/rezygisk ]; then
      if [ "$MJ_NEED_BPF515" = "1" ] || [ ! -f /data/adb/ksu/.mj_boot_ok ]; then
        touch /data/adb/modules/rezygisk/disable 2>/dev/null;
        ui_print "Safe first-boot: ReZygisk staged DISABLED (enable in SYNTHETICA ReV after boot)";
        log_line "rezygisk=staged-disabled-safe-first-boot";
      fi
    fi

    if [ "$(stat -c %s /data/adb/ksud 2>/dev/null)" != "$(stat -c %s ./ksud 2>/dev/null)" ]; then
      ui_print "WARNING: ksud copy failed (data read-only?)";
      log_line "ksud=failed";
    else
      ui_print "ksud: OK (+ late-boot bootloader prop & .mj_boot_ok service)";
      log_line "ksud=installed";
    fi
  else
    ui_print "WARNING: /data locked; unlock /data and reflash to install ksud.";
    log_line "ksud=skipped-data-locked";
  fi
fi
"""

    script = f"""### AnyKernel3 — Mockingjay Kernel v1.3 (Xiaomi miatoll, A10-A17 + ColorOS 17 Port)
MJ_VERSION="1.3"
MJ_VARIANT="{variant}"
MJ_UNAME="{uname}"
MJ_ROOT_LINE="{root_line}"

properties() {{ '
kernel.string={kstring}
do.devicecheck=1
do.modules=0
do.systemless=1
do.cleanup=1
do.cleanuponabort=0
device.name1=miatoll
device.name2=curtana
device.name3=excalibur
device.name4=gram
device.name5=joyeuse
supported.versions=
supported.patchlevels=
supported.vendorpatchlevels=
'; }} # end properties

BLOCK=/dev/block/bootdevice/by-name/boot;
IS_SLOT_DEVICE=0;
NO_BLOCK_DISPLAY=1;
RAMDISK_COMPRESSION=auto;
PATCH_VBMETA_FLAG=auto;

# import functions/variables and setup patching (DO NOT REMOVE)
. tools/ak3-core.sh;

sp_progress() {{ echo "set_progress $1" >> "/proc/self/fd/$OUTFD"; }}
sp_progress 0.15;

sp_fstype() {{
  _dir="$1"; _best=""; _type=""
  while read -r _dev _mnt _fs _rest; do
    case "$_dir/" in
      "$_mnt"/*|"$_mnt"/)
        if [ ${{#_mnt}} -ge ${{#_best}} ]; then _best="$_mnt"; _type="$_fs"; fi
        ;;
    esac
  done < /proc/mounts
  echo "$_type"
}}

sp_pick_dir() {{
  for _d in /sdcard /data/media/0 /storage/emulated/0 /cache /cache/recovery; do
    [ -d "$_d" ] || continue
    case "$(sp_fstype "$_d")" in tmpfs|ramfs|rootfs|"") continue ;; esac
    if ( : > "$_d/.mockingjay_write_test" ) 2>/dev/null; then
      rm -f "$_d/.mockingjay_write_test" 2>/dev/null
      echo "$_d"; return 0
    fi
  done
  return 1
}}

stamp=$(date +%Y%m%d-%H%M%S 2>/dev/null); [ -n "$stamp" ] || stamp=manual
mj_root=$(sp_pick_dir) || mj_root=""
LOG_FILE=""
if [ -n "$mj_root" ]; then
  mkdir -p "$mj_root/Mockingjay" 2>/dev/null
  LOG_FILE="$mj_root/Mockingjay/install-log-$MJ_VARIANT-$stamp.txt"
fi
log_line() {{
  [ -n "$LOG_FILE" ] || return 0
  echo "$1" >> "$LOG_FILE" 2>/dev/null
}}

ui_print " ";
ui_print "  Mockingjay Kernel v$MJ_VERSION ($MJ_VARIANT)";
ui_print "  Kernel : $MJ_UNAME";
ui_print "  Stack  : $MJ_ROOT_LINE";
ui_print " ";

log_line "Mockingjay Kernel v$MJ_VERSION ($MJ_VARIANT)"
log_line "started=$stamp"
log_line "kernel=$MJ_UNAME"
log_line "block=$BLOCK"
if [ -x tools/busybox ] && [ -f Image.gz ]; then
  log_line "image_sha256=$(tools/busybox sha256sum Image.gz 2>/dev/null | tools/busybox cut -d' ' -f1)"
  log_line "image_bytes=$(tools/busybox stat -c %s Image.gz 2>/dev/null)"
fi

# --- Safe boot partition backup before flashing ------------------------------
if [ -n "$mj_root" ] && [ -e "$BLOCK" ]; then
  BK_FILE="$mj_root/Mockingjay/boot-backup-$stamp.img"
  ORIG_FILE="$mj_root/Mockingjay/boot-backup-original.img"
  OLD_COUNT=$(ls "$mj_root/Mockingjay/"boot-backup-*.img 2>/dev/null | wc -l)
  ui_print "[1/4] Backing up boot image...";
  if dd if="$BLOCK" of="$BK_FILE" bs=4096 2>/dev/null && [ -s "$BK_FILE" ]; then
    if [ ! -f "$ORIG_FILE" ] && [ "$OLD_COUNT" -eq 0 ] 2>/dev/null; then
      cp -f "$BK_FILE" "$ORIG_FILE" 2>/dev/null
      log_line "boot_backup_original=$ORIG_FILE"
    fi
    log_line "boot_backup=$BK_FILE"
    ui_print "Backup: $BK_FILE";
  else
    rm -f "$BK_FILE" 2>/dev/null
    log_line "boot_backup=failed"
    ui_print "WARNING: boot backup failed (storage full/read-only?)";
  fi
fi
sp_progress 0.30;

# --- Split boot image preserving ROM DTB and ramdisk bit-for-bit -------------
ui_print "[2/4] Splitting boot image (zero-ramdisk-touch)...";
sp_progress 0.45;
log_line "write=started"
split_boot;

# --- Auto-detect ColorOS / Oplus / 5.15+ Port ROM eBPF uname requirement -----
MJ_NEED_BPF515=0
if [ -f "$SPLITIMG/header" ] && grep -q "mockingjay.bpf_515=1" "$SPLITIMG/header" 2>/dev/null; then
  MJ_NEED_BPF515=1
elif [ -f "$SPLITIMG/cmdline.txt" ] && grep -q "mockingjay.bpf_515=1" "$SPLITIMG/cmdline.txt" 2>/dev/null; then
  MJ_NEED_BPF515=1
fi
if [ "$MJ_NEED_BPF515" = "0" ] && [ -f "$SPLITIMG/kernel" ]; then
  if ($BIN/busybox strings "$SPLITIMG/kernel" 2>/dev/null || strings "$SPLITIMG/kernel" 2>/dev/null) | $BIN/busybox grep -qE '^Linux version [56]\\.'; then
    MJ_NEED_BPF515=1
  fi
fi
if [ "$MJ_NEED_BPF515" = "0" ]; then
  for _p in ro.build.version.oplusrom ro.vendor.product.device.oem ro.product.vendor.brand ro.product.vendor.model; do
    _v=$(getprop "$_p" 2>/dev/null)
    case "$_v" in
      *PJD110*|*OP5929*|*OnePlus*|*OPPO*|*oplus*|*Realme*|*V1[4567]*)
        MJ_NEED_BPF515=1; break ;;
    esac
  done
fi
if [ "$MJ_NEED_BPF515" = "0" ] && [ -f /vendor/build.prop ]; then
  if grep -qiE 'oplus|OnePlus|OPPO|Realme|PJD110|OP5929L1' /vendor/build.prop 2>/dev/null; then
    MJ_NEED_BPF515=1
  fi
fi

if [ "$MJ_NEED_BPF515" = "1" ]; then
  ui_print "Port/OEM ROM detected -> enabling mockingjay.bpf_515=1 (5.15.207 BPF 5.15 mode)";
  patch_cmdline "mockingjay.bpf_515" "mockingjay.bpf_515=1";
  log_line "bpf_515_mode=1"
else
  ui_print "AOSP/4.14 ROM detected -> native 4.14.357 uname mode";
  log_line "bpf_515_mode=0"
fi
sp_progress 0.60;
{ksud_block}
ui_print "[4/4] Flashing Mockingjay kernel (ramdisk untouched)...";
sp_progress 0.80;
flash_boot;
sync;
sp_progress 1.0;
log_line "write=done"
log_line "result=success"
log_line "auto_reboot=no"

ui_print " ";
ui_print "  Done! Mockingjay Kernel v$MJ_VERSION installed.";
[ -n "$LOG_FILE" ] && ui_print "  Log: $LOG_FILE";
ui_print "  No automatic reboot.";
ui_print " ";
"""
    return script.encode("utf-8")


def package_variant(variant: str, build_dir: Path, out_zip: Path, manager_pin: dict) -> dict:
    assert variant in ("ksu", "nonksu")
    image_gz = (build_dir / "Image.gz").read_bytes()
    fix_avb = FIX_AVB_ARM.read_bytes()
    assert fix_avb[:7] == b"\x7fELF\x01\x01\x01" and int.from_bytes(fix_avb[18:20], "little") == 40

    files: dict[str, bytes] = {}
    with zipfile.ZipFile(DONOR_ZIP) as dz:
        for name in dz.namelist():
            if name in ("Image.gz", "ksud", "rezygisk.zip", "anykernel.sh", "BUILD-INFO.txt", "README-FLASH.txt", "banner"):
                continue
            files[name] = dz.read(name)

    core = files["tools/ak3-core.sh"]
    assert sha256(core) == EXPECTED_CORE_SHA, f"Unexpected ak3-core.sh sha256: {sha256(core)}"
    assert core.count(RAMDISK_CP_OLD) == 1, "Expected RAMDISK_CP_OLD in ak3-core.sh"
    assert core.count(MARKER) == 1, "Expected exactly one blockdev marker in ak3-core.sh"
    files["tools/ak3-core.sh"] = core.replace(RAMDISK_CP_OLD, RAMDISK_CP_NEW).replace(MARKER, AVB_PATCH + MARKER)
    files["tools/fix-avb"] = fix_avb
    files["Image.gz"] = image_gz
    files["banner"] = BANNER
    files["anykernel.sh"] = build_anykernel_sh(variant)

    ub = files["META-INF/com/google/android/update-binary"].decode("utf-8")
    files["META-INF/com/google/android/update-binary"] = patch_update_binary_devicecheck(ub).encode("utf-8")

    if variant == "ksu":
        ksud = DONOR_KSUD.read_bytes()
        assert sha256(ksud) == EXPECTED_KSUD_SHA, "ksud SHA-256 mismatch"
        files["ksud"] = ksud
        rz = DONOR_REZYGISK.read_bytes()
        assert sha256(rz) == EXPECTED_REZYGISK_SHA, "ReZygisk SHA-256 mismatch"
        files["rezygisk.zip"] = rz

    cert_file = build_dir / "module-signing-public-cert.x509"
    cert_sha = sha256(cert_file.read_bytes()) if cert_file.is_file() else ""
    info = {
        "name": "Mockingjay Kernel",
        "version": "1.3",
        "variant": variant,
        "kernel_release": "4.14.357-openela-mockingjay-1.3" if variant == "ksu" else "4.14.357-openela-mockingjay-1.3-nonksu",
        "devices": ["miatoll", "curtana", "excalibur", "gram", "joyeuse"],
        "android_support": "10-17 (AOSP, CAF/CLO, LineageOS, Project Infinity, ColorOS 17 Port)",
        "root_stack": "KernelSU-Next UAPI v4 + SUSFS v2.4.0 + NoMount + Embedded ReZygisk v1.0.0 (Safe First-Boot)" if variant == "ksu" else "None (Non-KSU)",
        "port_rom_compatibility": "Auto mockingjay.bpf_515=1 (full Linux 5.15 BPF backport + ARM64 BPF_JMP32 JIT, gms.unstable excluded), dwc3-msm disabled-DT-node & 2-phase extcon fix, THERMAL_MAX_TRIPS=16, cgroup noprefix, SELinux functionfs/securityfs, process_mrelease, zero-ramdisk-touch split_boot/flash_boot, ro.boot.hwname devicecheck, F2FS compression, ZRAM writeback, IR_SPI",
        "bootloader_locked_spoof": "UID-gated /proc/cmdline (strips mockingjay.*, spoofs green/locked for UID >= 10000 || 2000) + late-boot resetprop service",
        "backports": ["MGLRU", "UClamp", "WALT/Schedtune", "TCP BBR", "EROFS", "F2FS Compression", "FBE v2", "zRAM Writeback", "BPF 5.15 + ARM64 JMP32 JIT", "process_mrelease"],
        "exclusive_manager": manager_pin if variant == "ksu" else None,
        "image_sha256": sha256(image_gz),
        "fix_avb_sha256": sha256(fix_avb),
        "ksud_included": variant == "ksu",
        "rezygisk_embedded": variant == "ksu",
        "module_public_cert_sha256": cert_sha,
    }
    files["BUILD-INFO.txt"] = (json.dumps(info, indent=2) + "\n").encode("utf-8")
    files["README-FLASH.txt"] = (
        f"Mockingjay Kernel v1.3 ({variant.upper()}) — Xiaomi miatoll (A10-A17 + ColorOS 17 Port)\n"
        f"Kernel release : {info['kernel_release']}\n"
        f"Image.gz SHA256: {info['image_sha256']}\n"
        f"fix-avb SHA256 : {info['fix_avb_sha256']}\n"
        "Boot partition : /dev/block/bootdevice/by-name/boot (A-only, no slot)\n"
        "Ramdisk mode   : split_boot + flash_boot (bit-for-bit untouched)\n"
        "Port ROM mode  : auto-detects ColorOS/Oplus/5.15 port ROMs (mockingjay.bpf_515=1 + BPF 5.15 JMP32 JIT)\n"
        "Boot backup    : saved automatically to /sdcard/Mockingjay/ before flashing\n"
    ).encode("utf-8")

    out_zip.parent.mkdir(parents=True, exist_ok=True)
    if out_zip.exists():
        out_zip.unlink()
    with zipfile.ZipFile(out_zip, "x", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in sorted(files.items()):
            zi = zipfile.ZipInfo(name, (2027, 1, 1, 0, 0, 0))
            zi.create_system = 3
            executable = name in (
                "META-INF/com/google/android/update-binary",
                "anykernel.sh",
                "ksud",
            ) or name.startswith("tools/")
            zi.external_attr = (0o100755 if executable else 0o100644) << 16
            z.writestr(zi, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)

    with zipfile.ZipFile(out_zip) as z:
        assert z.testzip() is None
        assert set(z.namelist()) == set(files)
    return {
        "zip": str(out_zip),
        "bytes": out_zip.stat().st_size,
        "sha256": sha256(out_zip.read_bytes()),
    }


def package_modules(ksu_dir: Path, nonksu_dir: Path, out_zip: Path) -> dict:
    out_zip.parent.mkdir(parents=True, exist_ok=True)
    if out_zip.exists():
        out_zip.unlink()
    count = 0
    with zipfile.ZipFile(out_zip, "x", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for label, d in (("ksu", ksu_dir), ("nonksu", nonksu_dir)):
            mod_dir = d / "modules"
            if mod_dir.is_dir():
                for ko in sorted(mod_dir.glob("*.ko")):
                    z.write(ko, f"{label}/modules/{ko.name}")
                    count += 1
            for meta in ("module-signing-public-cert.x509", "Module.symvers", "generated.config.txt"):
                mp = d / meta
                if mp.is_file():
                    z.write(mp, f"{label}/{meta}")
    return {
        "zip": str(out_zip),
        "bytes": out_zip.stat().st_size,
        "module_files": count,
        "sha256": sha256(out_zip.read_bytes()),
    }


def package_log_collector(out_zip: Path) -> dict:
    text = REF_COLLECTOR_SH.read_text(encoding="utf-8")
    text = text.replace("Synthetica Log Collector 1.0", "Mockingjay Boot Log Collector 1.3")
    text = text.replace("Synthetica-logs", "Mockingjay-logs")
    text = text.replace(
        '"$ROOT/sdcard/Synthetica" "$ROOT/data/media/0/Synthetica"',
        '"$ROOT/sdcard/Mockingjay" "$ROOT/data/media/0/Mockingjay" "$ROOT/sdcard/Synthetica" "$ROOT/data/media/0/Synthetica"',
    )
    text = text.replace(
        '"$ROOT/external_sd/Synthetica" "$ROOT/sdcard1/Synthetica"',
        '"$ROOT/external_sd/Mockingjay" "$ROOT/sdcard1/Mockingjay" "$ROOT/external_sd/Synthetica" "$ROOT/sdcard1/Synthetica"',
    )
    script = text.encode("utf-8")
    readme = (
        "Mockingjay Boot Log Collector 1.3 — diagnostik recovery, BUKAN installer kernel\n\n"
        "Flash ZIP ini di TWRP/OrangeFox jika perangkat pernah gagal boot.\n"
        "Skrip hanya membaca /sys/fs/pstore/*, /proc/last_kmsg, /tmp/recovery.log, dan\n"
        "install-log di /sdcard/Mockingjay/, lalu menyimpan arsip ke /sdcard/Mockingjay-logs/.\n"
        "Tidak melakukan flash, mount, wipe, reboot, atau mengubah partisi.\n"
    ).encode("utf-8")
    marker = b"# Standalone recovery diagnostics; update-binary is a shell script.\n"
    files = {
        "META-INF/com/google/android/update-binary": script,
        "META-INF/com/google/android/updater-script": marker,
        "collector.sh": script,
        "README-ID.txt": readme,
    }
    out_zip.parent.mkdir(parents=True, exist_ok=True)
    if out_zip.exists():
        out_zip.unlink()
    with zipfile.ZipFile(out_zip, "x", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in sorted(files.items()):
            zi = zipfile.ZipInfo(name, (2027, 1, 1, 0, 0, 0))
            zi.create_system = 3
            executable = name in ("META-INF/com/google/android/update-binary", "collector.sh")
            zi.external_attr = (0o100755 if executable else 0o100644) << 16
            z.writestr(zi, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    with zipfile.ZipFile(out_zip) as z:
        assert z.testzip() is None
        assert set(z.namelist()) == set(files)
    return {
        "zip": str(out_zip),
        "bytes": out_zip.stat().st_size,
        "sha256": sha256(out_zip.read_bytes()),
    }


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--release-dir", type=Path, default=Path("/home/antigravity/mockingjay-release"))
    p.add_argument("--pin", type=Path, default=Path("/home/antigravity/mockingjay-kernel-miatoll/configs/manager-pin.json"))
    args = p.parse_args()

    # Clean up older v1.0 and v1.2 ZIP artifacts
    for old in (
        "Mockingjay-1.0-KSU-miatoll-A10-A17.zip",
        "Mockingjay-1.0-NonKSU-miatoll-A10-A17.zip",
        "Mockingjay-1.0-Signed-Modules.zip",
        "Mockingjay-1.2-KSU-miatoll-A10-A17.zip",
        "Mockingjay-1.2-NonKSU-miatoll-A10-A17.zip",
        "Mockingjay-1.2-Signed-Modules.zip",
    ):
        op = args.release_dir / old
        if op.exists():
            op.unlink()

    pin = json.loads(args.pin.read_text(encoding="utf-8"))
    res = {
        "ksu": package_variant("ksu", args.release_dir / "build-ksu", args.release_dir / "Mockingjay-1.3-KSU-miatoll-A10-A17.zip", pin),
        "nonksu": package_variant("nonksu", args.release_dir / "build-nonksu", args.release_dir / "Mockingjay-1.3-NonKSU-miatoll-A10-A17.zip", pin),
        "modules": package_modules(args.release_dir / "build-ksu", args.release_dir / "build-nonksu", args.release_dir / "Mockingjay-1.3-Signed-Modules.zip"),
        "log_collector": package_log_collector(args.release_dir / "Mockingjay-Boot-Log-Collector.zip"),
    }
    print(json.dumps(res, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
