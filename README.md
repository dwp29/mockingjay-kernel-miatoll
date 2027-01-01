# Mockingjay Kernel (Xiaomi `miatoll` — Android 10–17) & SYNTHETICA ReV Manager

Custom **Linux 4.14.357-openela** patchset, build scripts, cross-ROM AnyKernel3 packager, and exclusive **SYNTHETICA ReV** Manager APK source code for the Xiaomi Snapdragon 720G (`SM7125` / `miatoll`) family:

- `joyeuse` — Redmi Note 9 Pro (Global)
- `curtana` — Redmi Note 9S / Redmi Note 10 Lite (India)
- `excalibur` — Redmi Note 9 Pro Max
- `gram` — POCO M2 Pro

## Why 4.14.357-openela + 5.15/6.x Backports?

On SM7125 (`miatoll`), camera (CAMX), modem/RIL, DSP, audio, fingerprint, and Wi-Fi vendor blobs are ABI-bound to CAF 4.14. Mockingjay keeps `LINUX_VERSION_CODE = 4.14.357` for true cross-ROM hardware stability across **Android 10–17** (AOSP, CAF/CLO, LineageOS, crDroid, Lunaris, Project Infinity 4.1/4.3, and OEM Port ROMs such as **ColorOS 17 Android 17 `PJD110_17.0.2.300`**), while backporting modern Linux 5.4–5.16 features and offering:
- **Boot-time `mockingjay.bpf_515=1` (`5.15.207` `uname` compatibility):** Auto-enabled by AnyKernel3 when flashing on ColorOS / OnePlus / OPPO / Realme / 5.15+ port ROMs so Android 17 APEX `com.android.tethering` (`netbpfload`/`bpfloader`/`uprobestats`) boots cleanly, while keeping `gms.unstable` & `libmjsusfs` excluded so Play Integrity and manager checks stay accurate.
- **App-scoped `5.15.xxx` `uname` spoofing** via SUSFS on AOSP 4.14 ROMs that never tricks Android 14–17 `bpfloader` (`uid < 10000`).

## Key Features

- **Two Variants:**
  - `KSU` (`4.14.357-openela-mockingjay-1.2`): KernelSU-Next (manual hook, UAPI v4, `KSU_VERSION_OVERRIDE=34000`, inherited seccomp & post-exec Manager helper fd patches), **SUSFS v2.4.0** (with `CMD_SUSFS_SET_PRIORITY_UID_FILTER = 0x60030` cross-UID `-ESRCH` filter, header-clean), **NoMount**, **embedded offline `ReZygisk v1.0.0`** pre-installed by AnyKernel3 & bundled in Manager APK, and exclusive Manager certificate pinning.
  - `Non-KSU` (`4.14.357-openela-mockingjay-1.2-nonksu`): Zero root/SUSFS/NoMount symbols in `vmlinux`, keeping all proven optimizations, ColorOS 17 compatibility, and safe kernel-side bootloader spoofing.
- **Safe UID-Gated Bootloader Locked Spoofing (`fs/proc/cmdline.c`):** Active on both KSU and Non-KSU. Allocates its buffer dynamically (`strlen(saved_command_line) + 256`) so long Qualcomm command lines are never truncated, and strips internal `mockingjay.*` flags from user/shell view. Serves sanitized tokens (`verifiedbootstate=green`, `flash.locked=1`, `vbmeta.device_state=locked`, `veritymode=enforcing`, `warranty_bit=0`) **only to Android apps (`UID >= 10000`) and `adb shell` (`UID 2000`)** — UID 0 `first_stage_init` / `fs_mgr` / `AvbHandle` always read the real `saved_command_line`, preventing AVB 2.0 Mi-logo bootloops on custom ROMs! In KSU builds, AnyKernel3 also installs `/data/adb/service.d/00-mockingjay-bootlocked.sh` to apply `ksud resetprop -n` safely after `sys.boot_completed=1`.
- **Android 10–17 & ColorOS 17 Port Compatibility:**
  - **MGLRU** (`CONFIG_LRU_GEN_ENABLED=y`) + defensive `spread`/`kswapd` safety guards
  - **UCLAMP** (`UCLAMP_TASK`, `UCLAMP_TASK_GROUP`) alongside Qualcomm WALT & Schedtune
  - **ColorOS 17 / OEM Port Kernel Options:** `F2FS_FS_COMPRESSION` (`LZO`/`LZ4`/`ZSTD` + `STAT_FS`), `CGROUP_PIDS`, `CGROUP_DEVICE`, `CGROUP_NET_PRIO`, `BPF_STREAM_PARSER`, `BRIDGE_NETFILTER`, `NF_TABLES`, `IP6_NF_NAT` / `MASQUERADE`, `ZRAM_WRITEBACK` (Oplus RAM+), `RD_LZO`/`RD_XZ`, and `IR_SPI` (`RC_CORE`/`RC_MAP`/`LIRC`/`RC_DEVICES`)
  - **TCP BBR + `fq_codel`**, zRAM LZ4/ZSTD, `EROFS`, `FBE v2`, `BPF_EVENTS` + `FTRACE`, `ASHMEM` + `BINDER`, and ramdisk decompressors (`gzip`, `bzip2`, `lzma`, `lz4`, `lzo`, `xz`)
  - **Signed Modules (`MODULE_SIG_FORCE=y`):** Every `.ko` is cryptographically signed during `modules_install` with the build key.
  - **AnyKernel3 Cross-ROM `devicecheck` + AVB Fix:** Checks `ro.boot.hwname`, `ro.product.board`, and `/proc/cmdline` `androidboot.hwname` (fixes OEM port ROMs like `PJD110`/`OP5929L1`/`ossi`). Static ARM32 `tools/fix-avb` repairs unsigned embedded AVB `NONE` descriptors automatically (explicit Project Infinity 4.1 stock hash check + `--if-unsigned` fallback for Infinity 4.3, ColorOS 17 port, and other ROMs) while leaving non-AVB and signed-AVB boot images untouched.
  - **Recovery Diagnostics:** `Mockingjay-Boot-Log-Collector.zip` dumps `/sys/fs/pstore/*`, `/proc/last_kmsg`, recovery logs, and `/sdcard/Mockingjay/` logs to `/sdcard/Mockingjay-logs/`.
- **Exclusive `SYNTHETICA ReV v1.2` Manager (`manager/`):**
  - Hybrid Native Kotlin + C++ JNI (`libkernelsu.so` UAPI v4 + root-invoked `libmjsusfs.so` SUSFS v2.4.0 & NoMount v20 helper + bundled `libksud.so` + offline `assets/modules/ReZygisk-v1.0.0-release.zip`) + Hardware-Accelerated WebView hosting the 4-theme (*Glacier*, *Signal*, *Arcade*, *Backstage*) × 3-mode 3D Bento UI.
  - **v1.2 Fixes:** 1-Click M-Banking Auto-Shield (SUSFS hide Manager APK/TWRP/addon.d, OverlayFS→NoMount conflict fixer, `su_compat OFF` toggle, Stealth USB Debugging/Dev Options); `su 2000` `/proc/cmdline` readout + `Redmi Note 9 Pro (joyeuse)` preset; persistent warm root shell + 100% async `callAsync` bridge (zero toggle freezes); `<adaptive-icon>` + Android 12+ SplashScreen API + `#mjSplash` fade; Quick Charger `system_temp_level` anti-throttle (`40.5°C`/`43°C` guard) + Live Charging Monitor; accurate `ReZygisk v1.0.0` runtime status & offline embed; centered floating streaming console modal (pauses background canvas rAF); `WindowInsets` `--safe-top`/`--safe-bottom` status bar handling; top-header Power Menu (`Reboot Sistem`, `Fast Reboot`, `Recovery`, `Bootloader`, `Matikan Daya`).
  - Elevates via `libksud.so debug su [--global-mnt]` over stdin so Manager retains control even when `su_compat` is disabled for third-party apps.
  - Signed with **APK Signature Scheme v2 only** (no v3/v4) and 16 KiB aligned.

## Repository Layout

- `configs/` — `00-common.config`, `ksu.config`, `nonksu.config`, and public `manager-pin.json` (no private keys!)
- `patches/01-base/` — 11 proven Synthetica 3.2 base patches
- `patches/02-mockingjay/` — 4 Mockingjay patches (UID-gated dynamic cmdline spoof stripping `mockingjay.*`, CRC-safe SUSFS v2.4.0 + `mockingjay.bpf_515` 5.15.207 uname compat, apk_sign v3/2048 compat, skmsg/sock_map `saved_destroy` backport fix)
- `anykernel3/fix_avb.c` — Static ARM32 unsigned embedded AVB hash repair helper
- `manager/` — Standalone Android Gradle source for `SYNTHETICA ReV v1.2` (`id.puresaturday.syntheticarev`)
- `scripts/` — `build_kernel.sh`, `build_manager.sh`, `package_anykernel.py`
- `tests/` — `test_mockingjay_verification.py`

## Security Note

No keystores, passwords, signing keys, or compiled binary blobs (`libksud.so`, `.apk`, `.zip`, `.ko`) are stored in this repository.
