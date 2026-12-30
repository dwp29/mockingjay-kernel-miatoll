#!/usr/bin/env bash
# =============================================================================
# Mockingjay Kernel Builder for Xiaomi miatoll (SM7125, Android 10-17)
# Usage: bash scripts/build_kernel.sh <ksu|nonksu> [tree_dir] [toolchain_bin] [jobs]
# =============================================================================
set -euo pipefail

VARIANT="${1:?usage: build_kernel.sh <ksu|nonksu> [tree_dir] [toolchain_bin] [jobs]}"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TREE="${2:-/tmp/work-tree}"
TOOLCHAIN_BIN="${3:-/tmp/build-cache/neutron/bin}"
JOBS="${4:-$(nproc)}"

case "$VARIANT" in
  ksu)
    CFG_VARIANT="$REPO_ROOT/configs/ksu.config"
    OUT="$TREE/out-ksu"
    EXPECT_REL="4.14.357-openela-mockingjay-1.1"
    ;;
  nonksu)
    CFG_VARIANT="$REPO_ROOT/configs/nonksu.config"
    OUT="$TREE/out-nonksu"
    EXPECT_REL="4.14.357-openela-mockingjay-1.1-nonksu"
    ;;
  *)
    echo "ERROR: unknown variant '$VARIANT' (expected: ksu|nonksu)" >&2
    exit 1
    ;;
esac

[ -d "$TREE" ] || { echo "ERROR: kernel tree not found: $TREE" >&2; exit 1; }
for tool in clang ld.lld llvm-ar llvm-nm llvm-objcopy llvm-objdump llvm-readelf llvm-strip; do
  [ -x "$TOOLCHAIN_BIN/$tool" ] || { echo "ERROR: missing $tool in $TOOLCHAIN_BIN" >&2; exit 1; }
done

if [ -x "$TOOLCHAIN_BIN/llvm-size" ]; then
  SIZE_TOOL="$TOOLCHAIN_BIN/llvm-size"
else
  SIZE_TOOL="/usr/bin/aarch64-linux-gnu-size"
fi

export PATH="$TOOLCHAIN_BIN:/usr/lib/ccache:/usr/bin:/bin:$PATH"
export ARCH=arm64
export SUBARCH=arm64
export LC_ALL=C
export KBUILD_BUILD_USER="puresaturday"
export KBUILD_BUILD_HOST="mockingjay"
export KBUILD_BUILD_TIMESTAMP="$(date -u '+%a %b %d %H:%M:%S UTC %Y')"
export CCACHE_DIR="${CCACHE_DIR:-/tmp/build-cache/ccache}"
mkdir -p "$CCACHE_DIR" "$OUT"

# Read public Manager pin metadata (never stores secrets)
PIN_JSON="$REPO_ROOT/configs/manager-pin.json"
MGR_PKG="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["package_name"])' "$PIN_JSON")"
MGR_SIZE="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["cert_size_hex"])' "$PIN_JSON")"
MGR_HASH="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["cert_sha256"])' "$PIN_JSON")"

MAKE_ARGS=(
  O="$OUT"
  ARCH=arm64
  CC="ccache clang"
  CLANG_TRIPLE=aarch64-linux-gnu-
  CROSS_COMPILE=aarch64-linux-gnu-
  LD=ld.lld
  AR=llvm-ar
  NM=llvm-nm
  OBJCOPY=llvm-objcopy
  OBJDUMP=llvm-objdump
  READELF=llvm-readelf
  STRIP=llvm-strip
  SIZE="$SIZE_TOOL"
  HOSTCC=clang
  HOSTCXX=clang++
  HOSTLD=ld.lld
  HOSTAR=llvm-ar
  LLVM=1
  LLVM_IAS=1
  KCFLAGS="-Wno-error=implicit-int -Wno-error=strict-prototypes"
)

if [ "$VARIANT" = "ksu" ]; then
  MAKE_ARGS+=(
    KSU_VERSION_OVERRIDE=34000
    KSU_VERSION_TAG_OVERRIDE="mockingjay-ksun-susfs-v2.4.0"
    KSU_MANAGER_PACKAGE="$MGR_PKG"
    KSU_NEXT_MANAGER_SIZE="$MGR_SIZE"
    KSU_NEXT_MANAGER_HASH="$MGR_HASH"
    "CFLAGS_apk_sign.o=-fno-builtin-strncmp"
  )
fi

echo "================================================================"
echo " Mockingjay Kernel Build — Variant: $VARIANT ($EXPECT_REL)"
echo " Tree: $TREE"
echo " Out : $OUT"
echo " Jobs: $JOBS"
[ "$VARIANT" = "ksu" ] && echo " Manager: $MGR_PKG (size=$MGR_SIZE, hash=$MGR_HASH)"
echo "================================================================"

# Merge base defconfig + 00-common.config + variant config
BASE_DEF="$TREE/arch/arm64/configs/vendor/xiaomi/miatoll_defconfig"
MERGED_TMP="$OUT/.merged_defconfig"
cat "$BASE_DEF" "$REPO_ROOT/configs/00-common.config" "$CFG_VARIANT" > "$MERGED_TMP"
cp "$MERGED_TMP" "$OUT/.config"
make -C "$TREE" "${MAKE_ARGS[@]}" olddefconfig

# Strictly verify resolved .config before investing build time
python3 - "$OUT/.config" "$VARIANT" "$EXPECT_REL" <<'PY'
from pathlib import Path
import sys

cfg_path, variant, expect_rel = sys.argv[1], sys.argv[2], sys.argv[3]
def read_cfg(p):
    d = {}
    for raw in open(p, encoding="utf-8"):
        line = raw.strip()
        if line.startswith("# CONFIG_") and line.endswith(" is not set"):
            d[line[9:-11]] = "n"
        elif line.startswith("CONFIG_"):
            k, _, v = line[7:].partition("=")
            d[k] = v
    return d

cfg = read_cfg(cfg_path)
required_common = [
    "RD_GZIP", "RD_BZIP2", "RD_LZMA", "RD_LZ4",
    "ASHMEM", "ANDROID_BINDER_IPC",
    "EROFS_FS", "F2FS_FS", "FS_ENCRYPTION", "FS_ENCRYPTION_INLINE_CRYPT", "DM_DEFAULT_KEY",
    "FTRACE", "BPF_SYSCALL", "BPF_JIT", "BPF_JIT_ALWAYS_ON", "BPF_EVENTS", "UPROBE_EVENTS",
    "LRU_GEN", "LRU_GEN_ENABLED", "UCLAMP_TASK", "UCLAMP_TASK_GROUP",
    "SCHED_WALT", "SCHED_TUNE", "WQ_POWER_EFFICIENT_DEFAULT",
    "CPU_FREQ_DEFAULT_GOV_SCHEDUTIL", "TCP_CONG_BBR", "DEFAULT_BBR", "DEFAULT_FQ_CODEL",
    "ZRAM", "CRYPTO_LZ4", "CRYPTO_LZ4HC", "CRYPTO_ZSTD",
    "SECURITY_SELINUX", "SECCOMP", "SECCOMP_FILTER", "DM_VERITY",
    "MODVERSIONS", "MODULE_SIG", "MODULE_SIG_FORCE",
    "PSTORE", "PSTORE_CONSOLE", "PSTORE_PMSG", "PSTORE_RAM",
]
bad = [k for k in required_common if cfg.get(k) != "y"]
if cfg.get("MODULE_FORCE_LOAD", "n") != "n":
    bad.append("MODULE_FORCE_LOAD!=n")

if variant == "ksu":
    for k in ["KSU", "KSU_MANUAL_HOOK", "KSU_SUSFS", "KSU_SUSFS_SUS_PATH",
              "KSU_SUSFS_SUS_MOUNT", "KSU_SUSFS_SUS_KSTAT", "KSU_SUSFS_SUS_MAP",
              "KSU_SUSFS_SPOOF_UNAME", "KSU_SUSFS_SPOOF_CMDLINE_OR_BOOTCONFIG",
              "KSU_SUSFS_OPEN_REDIRECT", "KSU_SUSFS_HIDE_KSU_SUSFS_SYMBOLS", "NOMOUNT"]:
        if cfg.get(k) != "y":
            bad.append(f"{k}!=y")
    for k in ["KSU_SUSFS_SUS_MEMFD", "KSU_SUSFS_TRY_UMOUNT"]:
        if cfg.get(k, "n") != "n":
            bad.append(f"{k}!=n")
    # Strict parity gate against proven Synthetica 3.1/3.2 config if present
    ref31 = Path("/tmp/config31.txt")
    if ref31.is_file():
        c31 = read_cfg(ref31)
        diffs = {
            k: (c31.get(k, "n"), cfg.get(k, "n"))
            for k in sorted(set(c31) | set(cfg))
            if c31.get(k, "n") != cfg.get(k, "n")
        }
        expected = {"LOCALVERSION": ('"-synthetica-3.1"', '"-mockingjay-1.1"')}
        if diffs != expected:
            bad.append(f"CONFIG_PARITY_31_FAILED={diffs}")
else:
    for k in ["KSU", "KSU_MANUAL_HOOK", "KSU_SUSFS", "NOMOUNT"]:
        if cfg.get(k, "n") != "n":
            bad.append(f"{k}!=n")

if bad:
    raise SystemExit("CONFIG CHECK FAILED: " + ", ".join(bad))
print(f"CONFIG CHECK OK for {variant}: {len(required_common)} common invariants verified.")
PY

# Prevent compile.h race in drivers/kernelsu
make -C "$TREE" "${MAKE_ARGS[@]}" -j1 prepare init/version.o

# Full build: Image.gz, dtbs, modules
make -C "$TREE" "${MAKE_ARGS[@]}" -j"$JOBS" Image.gz dtbs modules

ACTUAL_REL="$(cat "$OUT/include/config/kernel.release")"
echo "Kernel release: $ACTUAL_REL"
if [ "$ACTUAL_REL" != "$EXPECT_REL" ]; then
  echo "ERROR: expected release '$EXPECT_REL', got '$ACTUAL_REL'" >&2
  exit 1
fi

# Strictly verify Module.symvers parity against proven Synthetica 3.1/3.2 (ksu variant)
if [ "$VARIANT" = "ksu" ] && [ -f /tmp/transfer31.zip ]; then
  python3 - "$OUT/Module.symvers" /tmp/transfer31.zip <<'PY'
import hashlib, sys, zipfile
gen_bytes = open(sys.argv[1], "rb").read()
with zipfile.ZipFile(sys.argv[2]) as z:
    ref_bytes = z.read("Module.symvers")
gen_sha = hashlib.sha256(gen_bytes).hexdigest()
ref_sha = "1ce7153529b53f3f4bf361ea2e061ec575e712cd47cc5a0f10a854cf91d19ac3"
lines = gen_bytes.decode("utf-8").splitlines()
layout = [l for l in lines if "\tmodule_layout\t" in l]
if gen_bytes != ref_bytes or gen_sha != ref_sha or len(lines) != 12236:
    raise SystemExit(f"SYMVERS PARITY FAILED: lines={len(lines)} sha={gen_sha} layout={layout}")
print(f"SYMVERS PARITY OK: {len(lines)} symbols, sha256={gen_sha}, {layout[0]}")
PY
fi

# Sign and stage kernel modules via modules_install (required by MODULE_SIG_FORCE=y)
rm -rf "$OUT/modstage"
make -C "$TREE" "${MAKE_ARGS[@]}" INSTALL_MOD_PATH="$OUT/modstage" modules_install

# Collect build outputs cleanly
DEST="/home/antigravity/mockingjay-release/build-$VARIANT"
rm -rf "$DEST"
mkdir -p "$DEST/modules"
cp "$OUT/arch/arm64/boot/Image.gz" "$DEST/Image.gz"
cp "$OUT/.config" "$DEST/generated.config.txt"
cp "$OUT/Module.symvers" "$DEST/Module.symvers"
cp "$OUT/System.map" "$DEST/System.map"
if [ -f "$OUT/certs/signing_key.x509" ]; then
  cp "$OUT/certs/signing_key.x509" "$DEST/module-signing-public-cert.x509"
fi
find "$OUT/modstage" -name '*.ko' -exec cp {} "$DEST/modules/" \;
cp "$OUT/arch/arm64/boot/dts/qcom/"*atoll*.dtb "$DEST/" 2>/dev/null || true

ls -lh "$DEST/Image.gz" "$DEST/modules/"
ccache -s | head -n 10 || true
echo "BUILD COMPLETE: $VARIANT -> $DEST"
