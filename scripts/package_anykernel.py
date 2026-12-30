#!/usr/bin/env python3
"""Package Mockingjay Kernel KSU and Non-KSU AnyKernel3 zips + signed modules + boot log collector."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import zipfile

DONOR_ZIP = Path("/tmp/ref-synthetica/release/Synthetica-2.0.zip")
DONOR_KSUD = Path("/tmp/build-cache/donors/ksud")
FIX_AVB_ARM = Path("/tmp/build-cache/fix-avb-arm")
REF_COLLECTOR_SH = Path("/tmp/ref-synthetica/build-kit/ci/log-collector/collector.sh")
EXPECTED_KSUD_SHA = "52ba3da465459bfbac98dd25c53f8d31f93ee5a8ee89d84f67a28fe0d18cdef2"
EXPECTED_CORE_SHA = "0544478d92865e2f16aab00676de475af8bbbb0abecea738716f4aea3f484c9b"
MARKER = b"  blockdev --setrw $BLOCK 2>/dev/null;\n"
AVB_PATCH = (
    b'  # Cross-ROM unsigned embedded AVB repair (Project Infinity X 4.1/4.3 A17, upgrades, etc.).\n'
    b'  # Non-AVB or signed-AVB boot images (e.g. Lunaris A16) pass through untouched.\n'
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
        Mockingjay Kernel v1.1 | miatoll (A10-A17)
""".encode("ascii")


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def build_anykernel_sh(variant: str) -> bytes:
    is_ksu = variant == "ksu"
    uname = "4.14.357-openela-mockingjay-1.1" if is_ksu else "4.14.357-openela-mockingjay-1.1-nonksu"
    root_line = (
        "KernelSU-Next (UAPI v4, manual hook) + SUSFS v2.4.0 + NoMount + Safe Bootloader Spoof"
        if is_ksu
        else "Non-KSU (Zero Root Traces) + Safe Kernel Bootloader Locked Spoof"
    )
    kstring = f"Mockingjay 1.1 {'KSU' if is_ksu else 'Non-KSU'} — miatoll (A10-A17)"

    ksud_block = ""
    if is_ksu:
        ksud_block = """
# --- Root userspace: ksud (KSU variant only) ---------------------------------
if [ -f ./ksud ]; then
  ui_print "[2/4] Installing ksud...";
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
    mkdir -p /data/adb/modules /data/adb/modules_update /data/adb/service.d 2>/dev/null;
    chcon u:object_r:ksu_file:s0 /data/adb/ksud 2>/dev/null;
    cat > /data/adb/service.d/00-mockingjay-bootlocked.sh <<'MJEOF'
#!/system/bin/sh
(
  i=0
  while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 90 ]; do
    sleep 2
    i=$((i + 1))
  done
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
    if [ "$(stat -c %s /data/adb/ksud 2>/dev/null)" != "$(stat -c %s ./ksud 2>/dev/null)" ]; then
      ui_print "WARNING: ksud copy failed (data read-only?)";
      log_line "ksud=failed";
    else
      ui_print "ksud: OK (+ late-boot bootloader prop service)";
      log_line "ksud=installed";
    fi
  else
    ui_print "WARNING: /data locked; unlock /data and reflash to install ksud.";
    log_line "ksud=skipped-data-locked";
  fi
fi
"""

    script = f"""### AnyKernel3 — Mockingjay Kernel v1.1 (Xiaomi miatoll, Android 10-17)
MJ_VERSION="1.1"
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

boot_attributes() {{
set_perm_recursive 0 0 755 644 $RAMDISK/*;
set_perm_recursive 0 0 750 750 $RAMDISK/init* $RAMDISK/sbin;
}} # end attributes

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
  ui_print "[1/4] Backing up boot image...";
  if dd if="$BLOCK" of="$BK_FILE" bs=4096 2>/dev/null; then
    log_line "boot_backup=$BK_FILE"
    ui_print "Backup: $BK_FILE";
  else
    rm -f "$BK_FILE" 2>/dev/null
    log_line "boot_backup=failed"
    ui_print "WARNING: boot backup failed (storage full/read-only?)";
  fi
fi
sp_progress 0.35;
{ksud_block}
# --- Install kernel preserving ROM DTB/ramdisk -------------------------------
ui_print "[3/4] Unpacking boot image...";
sp_progress 0.55;
log_line "write=started"
dump_boot;
ui_print "[4/4] Flashing Mockingjay kernel...";
sp_progress 0.80;
write_boot;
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
            if name in ("Image.gz", "ksud", "anykernel.sh", "BUILD-INFO.txt", "README-FLASH.txt", "banner"):
                continue
            files[name] = dz.read(name)

    core = files["tools/ak3-core.sh"]
    assert sha256(core) == EXPECTED_CORE_SHA, f"Unexpected ak3-core.sh sha256: {sha256(core)}"
    assert core.count(MARKER) == 1, "Expected exactly one blockdev marker in ak3-core.sh"
    files["tools/ak3-core.sh"] = core.replace(MARKER, AVB_PATCH + MARKER)
    files["tools/fix-avb"] = fix_avb
    files["Image.gz"] = image_gz
    files["banner"] = BANNER
    files["anykernel.sh"] = build_anykernel_sh(variant)

    # Clean up update-binary presentation only
    ub = files["META-INF/com/google/android/update-binary"].decode("utf-8")
    ub = ub.replace("show_progress 1.34 25;", "show_progress 1.0 0;")
    ub = ub.replace('unzip -o "$ZIPFILE";', 'unzip -qo "$ZIPFILE";')
    files["META-INF/com/google/android/update-binary"] = ub.encode("utf-8")

    if variant == "ksu":
        ksud = DONOR_KSUD.read_bytes()
        assert sha256(ksud) == EXPECTED_KSUD_SHA, "ksud SHA-256 mismatch"
        files["ksud"] = ksud

    cert_file = build_dir / "module-signing-public-cert.x509"
    cert_sha = sha256(cert_file.read_bytes()) if cert_file.is_file() else ""
    info = {
        "name": "Mockingjay Kernel",
        "version": "1.1",
        "variant": variant,
        "kernel_release": "4.14.357-openela-mockingjay-1.1" if variant == "ksu" else "4.14.357-openela-mockingjay-1.1-nonksu",
        "devices": ["miatoll", "curtana", "excalibur", "gram", "joyeuse"],
        "android_support": "10-17 (AOSP, CAF/CLO, LineageOS, Project Infinity)",
        "root_stack": "KernelSU-Next UAPI v4 + SUSFS v2.4.0 + NoMount" if variant == "ksu" else "None (Non-KSU)",
        "bootloader_locked_spoof": "UID-gated /proc/cmdline (UID >= 10000 || shell 2000; PID 1 init reads real cmdline) + late-boot resetprop service",
        "backports": ["MGLRU (with safety guards)", "UClamp", "WALT/Schedtune", "TCP BBR", "EROFS", "FBE v2"],
        "synthetica_3_2_parity": variant == "ksu",
        "exclusive_manager": manager_pin if variant == "ksu" else None,
        "image_sha256": sha256(image_gz),
        "fix_avb_sha256": sha256(fix_avb),
        "ksud_included": variant == "ksu",
        "module_public_cert_sha256": cert_sha,
    }
    files["BUILD-INFO.txt"] = (json.dumps(info, indent=2) + "\n").encode("utf-8")
    files["README-FLASH.txt"] = (
        f"Mockingjay Kernel v1.1 ({variant.upper()}) — Xiaomi miatoll (Android 10-17)\n"
        f"Kernel release : {info['kernel_release']}\n"
        f"Image.gz SHA256: {info['image_sha256']}\n"
        f"fix-avb SHA256 : {info['fix_avb_sha256']}\n"
        "Boot partition : /dev/block/bootdevice/by-name/boot (A-only, no slot)\n"
        "Boot backup    : saved automatically to /sdcard/Mockingjay/ before flashing\n"
    ).encode("utf-8")

    out_zip.parent.mkdir(parents=True, exist_ok=True)
    if out_zip.exists():
        out_zip.unlink()
    with zipfile.ZipFile(out_zip, "x", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in sorted(files.items()):
            zi = zipfile.ZipInfo(name, (2026, 12, 30, 0, 0, 0))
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
    text = text.replace("Synthetica Log Collector 1.0", "Mockingjay Boot Log Collector 1.1")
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
        "Mockingjay Boot Log Collector 1.1 — diagnostik recovery, BUKAN installer kernel\n\n"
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
            zi = zipfile.ZipInfo(name, (2026, 12, 30, 0, 0, 0))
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

    pin = json.loads(args.pin.read_text(encoding="utf-8"))
    res = {
        "ksu": package_variant("ksu", args.release_dir / "build-ksu", args.release_dir / "Mockingjay-1.0-KSU-miatoll-A10-A17.zip", pin),
        "nonksu": package_variant("nonksu", args.release_dir / "build-nonksu", args.release_dir / "Mockingjay-1.0-NonKSU-miatoll-A10-A17.zip", pin),
        "modules": package_modules(args.release_dir / "build-ksu", args.release_dir / "build-nonksu", args.release_dir / "Mockingjay-1.0-Signed-Modules.zip"),
        "log_collector": package_log_collector(args.release_dir / "Mockingjay-Boot-Log-Collector.zip"),
    }
    print(json.dumps(res, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
