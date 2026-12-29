# Mockingjay Kernel (Xiaomi `miatoll` — Android 10–17) & SYNTHETICA ReV Manager

Custom **Linux 4.14.357-openela** patchset, build scripts, cross-ROM AnyKernel3 packager, and exclusive **SYNTHETICA ReV** Manager APK source code for the Xiaomi Snapdragon 720G (`SM7125` / `miatoll`) family:

- `joyeuse` — Redmi Note 9 Pro (Global)
- `curtana` — Redmi Note 9S / Redmi Note 10 Lite (India)
- `excalibur` — Redmi Note 9 Pro Max
- `gram` — POCO M2 Pro

## Why 4.14.357-openela + 5.15/6.x Backports?

On SM7125 (`miatoll`), camera (CAMX), modem/RIL, DSP, audio, fingerprint, and Wi-Fi vendor blobs are ABI-bound to CAF 4.14. Mockingjay keeps `LINUX_VERSION_CODE = 4.14.357` for true cross-ROM hardware stability across **Android 10–17** (AOSP, CAF/CLO, LineageOS, crDroid, Lunaris, Project Infinity 4.1/4.3), while backporting modern Linux 5.4–5.16 features and offering **optional app-scoped `5.15.xxx` `uname` spoofing** via SUSFS that never tricks Android 14–17 `bpfloader` (`uid < 10000`).

## Key Features

- **Two Variants:**
  - `KSU` (`4.14.357-openela-mockingjay-1.0`): KernelSU-Next (manual hook, UAPI v4, `KSU_VERSION_OVERRIDE=34000`, inherited seccomp & post-exec Manager helper fd patches), **SUSFS v2.4.0** (with `CMD_SUSFS_SET_PRIORITY_UID_FILTER = 0x60030` cross-UID `-ESRCH` filter), **NoMount**, and exclusive Manager certificate pinning.
  - `Non-KSU` (`4.14.357-openela-mockingjay-1.0-nonksu`): Zero root/SUSFS/NoMount symbols in `vmlinux`, keeping all performance backports and kernel-side bootloader spoofing.
- **Kernel-Side Bootloader Locked Spoofing (`fs/proc/cmdline.c`):** Active on both KSU and Non-KSU. Rewrites `/proc/cmdline` tokens (`verifiedbootstate=green`, `flash.locked=1`, `vbmeta.device_state=locked`, `veritymode=enforcing`, `warranty_bit=0`) and strips `androidboot.selinux=permissive` without altering in-kernel `saved_command_line`.
- **Android 10–17 Backports & Optimizations:**
  - **MGLRU** (`CONFIG_LRU_GEN_ENABLED=y`) + defensive `spread`/`kswapd` safety guards
  - **UCLAMP** (`UCLAMP_TASK`, `UCLAMP_TASK_GROUP`) alongside Qualcomm WALT & Schedtune
  - Syscalls: **`futex_waitv` (449)**, **`pidfd_getfd` (438)**, **`faccessat2` (439)** (preserving `ksu_handle_faccessat`)
  - **`PR_SET_IO_FLUSHER` / `PR_GET_IO_FLUSHER`** (57/58) & **`MADV_COLD` / `MADV_PAGEOUT`** (20/21)
  - **TCP BBR + `fq_codel`**, zRAM LZ4/ZSTD + writeback, `EROFS`, `F2FS`, `FBE v2`, `BPF_EVENTS` + `FTRACE`, `ASHMEM` + `BINDER`, all 6 ramdisk decompressors (`gzip`, `bzip2`, `lzma`, `xz`, `lzo`, `lz4`)
  - **Cross-ROM AVB Fix:** Static ARM32 `tools/fix-avb` repairs unsigned embedded AVB `NONE` descriptors automatically while leaving non-AVB and signed-AVB boot images untouched.
- **Exclusive `SYNTHETICA ReV` Manager (`manager/`):**
  - Hybrid Native Kotlin + C++ JNI (`libkernelsu.so` UAPI v4 + root-invoked `libmjsusfs.so` SUSFS v2.4.0 CLI helper + bundled `libksud.so`) + Hardware-Accelerated WebView hosting the 4-theme (*Glacier*, *Signal*, *Arcade*, *Backstage*) × 3-mode 3D Bento UI.
  - Elevates via `libksud.so debug su [--global-mnt]` over stdin so Manager retains control even when `su_compat` is disabled for third-party apps.
  - Signed with **APK Signature Scheme v2 only** (no v3/v4) and 16 KiB aligned.

## Repository Layout

- `configs/` — `00-common.config`, `ksu.config`, `nonksu.config`, and public `manager-pin.json` (no private keys!)
- `patches/01-base/` — 11 proven Synthetica 3.2 base patches
- `patches/02-mockingjay/` — 4 Mockingjay patches (cmdline spoof, SUSFS v2.4.0 + safe 5.15 uname, apk_sign v3/2048 compat, 5.15 syscalls & madvise)
- `anykernel3/fix_avb.c` — Static ARM32 unsigned embedded AVB hash repair helper
- `manager/` — Standalone Android Gradle source for `SYNTHETICA ReV` (`id.puresaturday.syntheticarev`)
- `scripts/` — `build_kernel.sh`, `build_manager.sh`, `package_anykernel.py`
- `tests/` — `test_mockingjay_verification.py`

## Security Note

No keystores, passwords, signing keys, or compiled binary blobs (`libksud.so`, `.apk`, `.zip`, `.ko`) are stored in this repository.
