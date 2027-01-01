# Panduan Instalasi & Pemulihan — Mockingjay Kernel v1.3 (Xiaomi miatoll)

> **Perangkat:** Xiaomi Redmi Note 9 Pro (`joyeuse`), Redmi Note 9S (`curtana`), Redmi Note 9 Pro Max (`excalibur`), POCO M2 Pro (`gram`) — **SM7125 / Snapdragon 720G (A-only, boot Header v2, `pagesize=4096`)**  
> **Kompatibilitas:** Android **10 – 17** — **AOSP / CAF / LineageOS / crDroid / Lunaris / Project Infinity 4.1 & 4.3** **serta OEM Port ROM** termasuk **ColorOS 17 Android 17 (`PJD110_17.0.2.300_miatoll`)**  
> **Manager Eksklusif:** **SYNTHETICA ReV v1.2** (`id.puresaturday.syntheticarev`, `1.2.0-Mockingjay` — kompatibel penuh dengan Mockingjay v1.3, tidak perlu install ulang bila sudah terpasang)

---

## Pemulihan Darurat & Upgrade dari `v1.2` di ColorOS 17 (`joyeuse`)

Jika sebelumnya Anda mem-flash `Mockingjay v1.2` di Port ROM **ColorOS 17 (`PJD110_17.0.2.300`)** lalu mengalami *cold hang* / gagal boot:
1. Masuk ke **OrangeFox Recovery / TWRP**.
2. **WAJIB pulihkan boot backup asli terlebih dahulu** agar `ramdisk.cpio` asli ColorOS 17 (`1,783,296` byte) dan DTB kembali utuh:
   - Pilih **Install → Install Image**.
   - Pilih `/sdcard/Mockingjay/boot-backup-20270101-070705.img` (atau `boot-backup-*.img` asli sebelum v1.2).
   - Pilih partisi target **Boot** lalu swipe untuk flash.
3. Setelah boot asli pulih, flash **`Mockingjay-1.3-KSU-miatoll-A10-A17.zip`** (atau varian Non-KSU).
4. **Reboot System** (tidak ada auto-reboot).
5. Saat pertama kali masuk ColorOS 17, **ReZygisk sengaja disetel *disabled*** demi *first boot* yang bersih. Setelah berhasil masuk homescreen, buka **`SYNTHETICA ReV v1.2` → tab Modul**, aktifkan **ReZygisk** jika diperlukan, lalu reboot normal (layanan `00-mockingjay-bootlocked.sh` otomatis mencatat `/data/adb/ksu/.mj_boot_ok` setelah `sys.boot_completed=1`).

---

## Perbaikan Utama Mockingjay v1.3 (ColorOS 17 Boot-Fix)

1. **Full Backport Subsistem BPF Linux 5.15 + ARM64 `BPF_JMP32` JIT (`0004`):**
   - Menambahkan backport penuh subsistem BPF 5.15 (`__BPF_FUNC_MAPPER` 156 → 176, `bpf_timer_init`, atomik `BPF_FETCH`, `bpf_task_storage`, `buildid`/`jit_limit`, perbaikan `copy_array` verifier, serta *NULL guard* `saved_destroy` di `skmsg`/`sock_map`) **plus** JIT ARM64 32-bit jump (`BPF_JMP32`).
   - Saat `mockingjay.bpf_515=1` aktif di ColorOS 17, Android 17 `netbpfload` (`com.android.tethering@370399999`) dan `uprobestats@370399999` kini benar-benar menerima instruksi & helper BPF 5.15 tanpa gagal `-EINVAL`/`-ENOTSUPP`.
   - `# CONFIG_KPROBES is not set` tetap dipertahankan (`BPF_EVENTS=y` dipenuhi lewat `UPROBE_EVENTS=y`) agar `CONFIG_KSU_MANUAL_HOOK=y` tetap murni manual-hook.
2. **Perbaikan DTB ColorOS 17 (`dwc3-msm` & `THERMAL_MAX_TRIPS`) (`0005`):**
   - **`drivers/extcon/extcon.c` & `drivers/usb/dwc3/dwc3-msm.c`:** Memeriksa `of_device_is_available(node)` (mengembalikan `-ENODEV` bila `&eud` berstatus `disabled` di DT) serta registrasi extcon 2-tahap + `dwc3_msm_extcon_unregister()` sehingga tidak terjadi *use-after-free* / *spinlock deadlock* di menit awal boot.
   - **`include/linux/thermal.h`:** Menaikkan `THERMAL_MAX_TRIPS` dari `12` → `16` agar zona `quiet-therm-step` (13 trip) pada `cust-atoll-ab.dtb` ColorOS 17 tidak ditolak dengan `-EINVAL`.
   - **`kernel/cgroup/cgroup.c`, `security/selinux/hooks.c`, & syscall `448`:** Menambahkan link cgroup `noprefix`, `genfscon` `functionfs`/`securityfs`, dan syscall `process_mrelease`.
3. **Zero-Ramdisk-Touch AnyKernel3 + Safe First-Boot `ReZygisk`:**
   - Beralih dari `dump_boot`/`write_boot` ke **`split_boot;` + `flash_boot;`** (dengan patch `tools/ak3-core.sh` agar tidak menyalin `$SPLITIMG/ramdisk.cpio` ke dirinya sendiri), menjaga `ramdisk.cpio` dan DTB bawaan ColorOS 17 utuh bit-for-bit.
   - Pada *first boot* Port/OEM ROM (`MJ_NEED_BPF515=1`) atau sebelum `/data/adb/ksu/.mj_boot_ok` ada, installer otomatis membuat `/data/adb/modules/rezygisk/disable` agar `zygisk-ptrace64` tidak menempel ke PID 1 `init` sebelum boot perdana sukses.
   - Mencadangkan boot asli pertama ke `/sdcard/Mockingjay/boot-backup-original.img`.
4. **Penambahan Konfigurasi Kernel Paritas Port ROM:**
   - `CONFIG_BINARY_PRINTF=y`, `CONFIG_QTI_PDC_SDMMAGPIE=y`, `CONFIG_EXT4_ENCRYPTION=y`, `CONFIG_PID_NS=y`, `CONFIG_USER_NS=y`, `CONFIG_SYSVIPC=y`, `CONFIG_POSIX_MQUEUE=y`, `CONFIG_PM_AUTOSLEEP=y`, `CONFIG_MACVLAN=y`, `CONFIG_NETFILTER_XT_MATCH_ADDRTYPE=y`, `CONFIG_NETFILTER_XT_TARGET_HL=y`, `CONFIG_IP_NF_TARGET_TTL=y`, dan `CONFIG_IP6_NF_TARGET_HL=y`.

---

## Paket Rilis v1.3

1. **`Mockingjay-1.3-KSU-miatoll-A10-A17.zip`** (`4.14.357-openela-mockingjay-1.3`)
   - KernelSU-Next (UAPI v4, `KSU_VERSION_OVERRIDE=34000`), SUSFS v2.4.0, NoMount v20, embedded offline `ReZygisk v1.0.0` (safe first-boot), full Linux 5.15 BPF + ARM64 `BPF_JMP32` JIT, perbaikan `dwc3-msm`/thermal ColorOS 17, zero-ramdisk-touch AnyKernel3, safe UID-gated bootloader locked spoof + `00-mockingjay-bootlocked.sh`, MGLRU/UClamp/WALT/BBR.
2. **`Mockingjay-1.3-NonKSU-miatoll-A10-A17.zip`** (`4.14.357-openela-mockingjay-1.3-nonksu`)
   - Seluruh optimasi, BPF 5.15 + JMP32 JIT, perbaikan ColorOS 17 Port, dan bootloader locked spoof aman — **tanpa** KernelSU/SUSFS/NoMount (0 jejak root).
3. **`SYNTHETICA-ReV-1.2-Mockingjay-Manager.apk`** (`id.puresaturday.syntheticarev`, `1.2.0-Mockingjay`, signed v2-only, 16 KiB aligned, sertifikat `f9ad266d...`).
4. **`Mockingjay-1.3-Signed-Modules.zip`** (modul `.ko` bertanda tangan kunci build untuk KSU & Non-KSU).
5. **`Mockingjay-Boot-Log-Collector.zip`** (ZIP diagnostik recovery saja — tidak mem-flash kernel).
6. **`SHA256SUMS.txt`** (daftar hash integritas semua file rilis).

---

## Cara Install Bersih (AOSP / Project Infinity / ColorOS 17)

1. Boot ke recovery (OrangeFox / TWRP). *(Khusus bila sebelumnya gagal boot v1.2 di ColorOS 17, restore dulu `/sdcard/Mockingjay/boot-backup-20270101-070705.img` ke partisi **Boot**).*
2. Flash **`Mockingjay-1.3-KSU-miatoll-A10-A17.zip`** (untuk root + Manager) atau **`Mockingjay-1.3-NonKSU-miatoll-A10-A17.zip`** (tanpa root).
   - Installer otomatis mencadangkan boot lama ke `/sdcard/Mockingjay/` dan mempertahankan ramdisk/DTB utuh.
   - Pada **ColorOS 17 (`PJD110`)**, perhatikan log menampilkan:  
     `Port/OEM ROM detected -> enabling mockingjay.bpf_515=1 (5.15.207 BPF 5.15 mode)` dan `Safe first-boot: ReZygisk staged DISABLED (enable in SYNTHETICA ReV after boot)`.
   - Jika `/data` terkunci di recovery, `ksud` & `ReZygisk` dilewati sementara; buka kunci di Android lalu flash ulang ZIP kernel untuk memasangnya.
3. Reboot ke sistem (tidak ada auto-reboot).
4. *(Khusus varian KSU)* Install/buka **`SYNTHETICA-ReV-1.2-Mockingjay-Manager.apk`**, pastikan status **Beranda** menampilkan **`Aktif • Manager Eksklusif`**, lalu aktifkan **ReZygisk** di tab **Modul** bila diperlukan dan reboot.

---

## Checklist Anti-Deteksi M-Banking & E-Wallet

1. Buka **SYNTHETICA ReV v1.2** → masuk ke tab **Samaran / Perlindungan**.
2. Jalankan **`Auto-Shield M-Banking 1-Klik`** (mengaktifkan `umount modules` default, `AVC spoof`, menyembunyikan path Manager APK & jejak `/sdcard/TWRP`/`addon.d` via SUSFS).
3. Jika sebelumnya memakai modul OverlayFS, jalankan **`Fix Konflik OverlayFS → NoMount`**.
4. Aktifkan **`su_compat OFF`** (Manager tetap memiliki akses root penuh melalui `libksud.so debug su`).
5. Aktifkan **`Stealth USB Debugging / Developer Options`** jika aplikasi bank memeriksa opsi pengembang.
6. Di tab **Samaran**, terapkan preset **`Redmi Note 9 Pro (joyeuse)`** agar identitas partisi konsisten.
7. Paksa berhenti (Force Stop) & hapus cache aplikasi bank sebelum membukanya kembali. *(Untuk Strong/Device Play Integrity, pasang modul **PlayIntegrityFork** dan **TrickyStore** dari tautan resmi di tab **Download**).*

---

## Cara Menggunakan `Mockingjay-Boot-Log-Collector.zip`

1. Boot ke recovery (jangan wipe data).
2. Flash **`Mockingjay-Boot-Log-Collector.zip`**.
3. Ambil laporan log dari `/sdcard/Mockingjay-logs/` (atau `/tmp/Mockingjay-logs/` lewat `adb pull` jika `/sdcard` terenkripsi). Periksa data sensitif sebelum membagikannya secara privat.

## Verifikasi Integritas File

```bash
sha256sum -c SHA256SUMS.txt
```
