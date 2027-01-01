# Mockingjay Kernel v1.3 — Direct Downloads (miatoll A10–A17 + ColorOS 17 Port)

Branch `downloads` ini khusus berisi file rilis biner siap unduh **langsung tanpa Google Drive**. Branch `main` tetap berisi kode sumber murni.

## Link Unduh Langsung (1-Klik)

| File | Ukuran | SHA-256 |
|---|---|---|
| [Mockingjay-1.3-KSU-miatoll-A10-A17.zip](https://github.com/dwp29/mockingjay-kernel-miatoll/raw/downloads/Mockingjay-1.3-KSU-miatoll-A10-A17.zip) | 21.4 MB | `0f1418f5a86254f93efd92fbf75ac9608520627dcf7dba7fb82d83c64e7fddbe` |
| [Mockingjay-1.3-NonKSU-miatoll-A10-A17.zip](https://github.com/dwp29/mockingjay-kernel-miatoll/raw/downloads/Mockingjay-1.3-NonKSU-miatoll-A10-A17.zip) | 17.1 MB | `1eab8ccf745ca1577a3f9a6a79975eb85c979150a4d7cd4d024a6590ffb333a3` |
| [SYNTHETICA-ReV-1.2-Mockingjay-Manager.apk](https://github.com/dwp29/mockingjay-kernel-miatoll/raw/downloads/SYNTHETICA-ReV-1.2-Mockingjay-Manager.apk) | 11.2 MB | `59f0e45f5d8887b741081f9b2ad24c5a9a73bba50784681b7f1cd054e50371a5` |
| [Mockingjay-1.3-Signed-Modules.zip](https://github.com/dwp29/mockingjay-kernel-miatoll/raw/downloads/Mockingjay-1.3-Signed-Modules.zip) | 672.3 KB | `84f390c7b6a76c70b1063425634c279ee12aad3373c2dfe02d1125a2411f0dca` |
| [Mockingjay-Boot-Log-Collector.zip](https://github.com/dwp29/mockingjay-kernel-miatoll/raw/downloads/Mockingjay-Boot-Log-Collector.zip) | 15.1 KB | `e52a56028d3ee7705cec8d396776206576b5b61cde268188d1c9b174836bc03a` |
| [PANDUAN-INSTALASI.md](https://github.com/dwp29/mockingjay-kernel-miatoll/raw/downloads/PANDUAN-INSTALASI.md) | 8.0 KB | `4f3bfbc8c9346510151cd41268e145255078a76181ef4203ddca4b4e016a76f6` |
| [SHA256SUMS.txt](https://github.com/dwp29/mockingjay-kernel-miatoll/raw/downloads/SHA256SUMS.txt) | 608 B | — |

## Langkah Flash Aman di OrangeFox Recovery (`joyeuse` ColorOS 17)

1. **Wajib restore boot backup asli dulu** agar `ramdisk.cpio` asli ColorOS 17 (`1,783,296` byte) dan DTB kembali utuh:
   - Masuk OrangeFox → **Install → Install Image** → pilih `/sdcard/Mockingjay/boot-backup-20270101-070705.img` → target **Boot** → *swipe* untuk flash.
2. Flash **`Mockingjay-1.3-KSU-miatoll-A10-A17.zip`** (atau varian Non-KSU).
3. **Reboot System** (tidak ada auto-reboot).
4. Setelah masuk homescreen ColorOS 17, buka **`SYNTHETICA ReV v1.2`**. Jika butuh Zygisk, aktifkan **ReZygisk** dari tab **Modul**, lalu reboot normal.
