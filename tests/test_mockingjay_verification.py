#!/usr/bin/env python3
"""Comprehensive offline verification suite for Mockingjay Kernel v1.0 & SYNTHETICA ReV Manager."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import unittest
import zipfile

REPO = Path("/home/antigravity/mockingjay-kernel-miatoll")
RELEASE = Path("/home/antigravity/mockingjay-release")
TREE = Path("/tmp/work-tree")
FIX_AVB_ARM = Path("/tmp/build-cache/fix-avb-arm")
PIN = json.loads((REPO / "configs/manager-pin.json").read_text(encoding="utf-8"))


class TestCmdlineSpoof(unittest.TestCase):
    def test_mockingjay_sanitize_cmdline_cases(self) -> None:
        src_text = (TREE / "fs/proc/cmdline.c").read_text(encoding="utf-8")
        start = src_text.index("static bool mj_append_tok(")
        end = src_text.index("static int cmdline_proc_show(")
        snippet = src_text[start:end]

        harness = r"""
#include <stdbool.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <assert.h>
""" + snippet + r"""
int main(void) {
    char out[4096];

    mockingjay_sanitize_cmdline(
        "console=ttyMSM0 androidboot.verifiedbootstate=orange androidboot.flash.locked=0 "
        "androidboot.vbmeta.device_state=unlocked androidboot.veritymode=disabled "
        "androidboot.warranty_bit=1 androidboot.selinux=permissive androidboot.oem_locked=0 foo=bar",
        out, sizeof(out));
    assert(strstr(out, "androidboot.verifiedbootstate=green"));
    assert(strstr(out, "androidboot.flash.locked=1"));
    assert(strstr(out, "androidboot.vbmeta.device_state=locked"));
    assert(strstr(out, "androidboot.veritymode=enforcing"));
    assert(strstr(out, "androidboot.warranty_bit=0"));
    assert(strstr(out, "androidboot.oem_locked=1"));
    assert(!strstr(out, "orange"));
    assert(!strstr(out, "unlocked"));
    assert(!strstr(out, "permissive"));
    assert(strstr(out, "foo=bar"));

    /* Missing flags should be appended */
    mockingjay_sanitize_cmdline("console=ttyMSM0 androidboot.hardware=qcom", out, sizeof(out));
    assert(strstr(out, "androidboot.verifiedbootstate=green"));
    assert(strstr(out, "androidboot.flash.locked=1"));
    assert(strstr(out, "androidboot.vbmeta.device_state=locked"));

    /* Empty / short buffer boundary safety */
    char tiny[20];
    mockingjay_sanitize_cmdline("androidboot.verifiedbootstate=orange extra", tiny, sizeof(tiny));
    assert(tiny[sizeof(tiny)-1] == '\0' || strlen(tiny) < sizeof(tiny));

    /* 3,500+ byte Qualcomm SM7125 command line non-truncation check */
    static char long_src[4096];
    static char long_dst[4352];
    size_t off = 0;
    off += (size_t)snprintf(long_src + off, sizeof(long_src) - off,
        "rcupdate.rcu_expedited=1 androidboot.verifiedbootstate=orange "
        "androidboot.flash.locked=0 androidboot.vbmeta.device_state=unlocked "
        "androidboot.veritymode=disabled ");
    for (int i = 0; i < 160 && off < 3650; i++) {
        off += (size_t)snprintf(long_src + off, sizeof(long_src) - off,
            "qcom.pad_%03d=val_%05d ", i, i * 37);
    }
    off += (size_t)snprintf(long_src + off, sizeof(long_src) - off,
        "androidboot.bootdevice=1d84000.ufshc androidboot.hardware=qcom trailing_marker=miatoll_ok");
    assert(strlen(long_src) >= 3500);
    mockingjay_sanitize_cmdline(long_src, long_dst, strlen(long_src) + 256);
    assert(strstr(long_dst, "androidboot.verifiedbootstate=green"));
    assert(strstr(long_dst, "androidboot.flash.locked=1"));
    assert(strstr(long_dst, "androidboot.vbmeta.device_state=locked"));
    assert(strstr(long_dst, "androidboot.veritymode=enforcing"));
    assert(strstr(long_dst, "androidboot.bootdevice=1d84000.ufshc"));
    assert(strstr(long_dst, "androidboot.hardware=qcom"));
    assert(strstr(long_dst, "trailing_marker=miatoll_ok"));
    assert(!strstr(long_dst, "orange"));
    assert(!strstr(long_dst, "unlocked"));

    printf("CMDLINE_TESTS_OK\n");
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as td:
            c_file = Path(td) / "test_cmdline.c"
            exe = Path(td) / "test_cmdline"
            c_file.write_text(harness, encoding="utf-8")
            subprocess.run(["gcc", "-std=c11", "-O2", "-Wall", "-Wextra", str(c_file), "-o", str(exe)], check=True)
            res = subprocess.run([str(exe)], check=True, text=True, capture_output=True)
            self.assertIn("CMDLINE_TESTS_OK", res.stdout)

        # Verify dynamic kmalloc allocation and UID-gating so PID 1 init reads raw saved_command_line
        self.assertIn("kmalloc(alloc_size, GFP_KERNEL)", src_text)
        self.assertNotIn("COMMAND_LINE_SIZE", src_text)
        self.assertIn("(uid >= 10000 || uid == 2000)", src_text)
        self.assertIn("seq_printf(m, \"%s\\n\", saved_command_line);", src_text)
        self.assertIn("static_branch_unlikely(&susfs_is_fake_cmdline_or_bootconfig_buffer_set)", src_text)


class TestApkSignParser(unittest.TestCase):
    def test_v2_signature_block_matches_kernel_pin(self) -> None:
        apk_path = RELEASE / "SYNTHETICA-ReV-1.0-Mockingjay-Manager.apk"
        if not apk_path.is_file():
            self.skipTest("Manager APK not built yet")

        # Pure-C style parser mirroring KernelSU-Next drivers/kernelsu/manager/apk_sign.c
        data = apk_path.read_bytes()
        eocd = data.rfind(b"PK\x05\x06")
        self.assertGreater(eocd, 0)
        cd_size, cd_offset = struct.unpack_from("<II", data, eocd + 12)
        self.assertEqual(data[cd_offset - 16:cd_offset], b"APK Sig Block 42")
        block_size = struct.unpack_from("<Q", data, cd_offset - 24)[0]
        start = cd_offset - block_size - 8
        head_size = struct.unpack_from("<Q", data, start)[0]
        self.assertEqual(head_size, block_size)

        pos = start + 8
        end = cd_offset - 24
        v2_found = 0
        v3_found = 0
        certs = []
        while pos < end:
            pair_len = struct.unpack_from("<Q", data, pos)[0]
            pos += 8
            pair_id = struct.unpack_from("<I", data, pos)[0]
            val = data[pos + 4:pos + pair_len]
            pos += pair_len
            if pair_id == 0x7109871A:
                v2_found += 1
                signers_len = struct.unpack_from("<I", val, 0)[0]
                signer_len = struct.unpack_from("<I", val, 4)[0]
                sd_len = struct.unpack_from("<I", val, 8)[0]
                sd = val[12:12 + sd_len]
                digests_len = struct.unpack_from("<I", sd, 0)[0]
                certs_off = 4 + digests_len
                certs_len = struct.unpack_from("<I", sd, certs_off)[0]
                first_cert_len = struct.unpack_from("<I", sd, certs_off + 4)[0]
                certs.append(sd[certs_off + 8:certs_off + 8 + first_cert_len])
            elif pair_id in (0xF05368C0, 0x1B93AD61):
                v3_found += 1

        self.assertEqual(v2_found, 1, "Expected exactly 1 APK v2 signing block")
        self.assertEqual(v3_found, 0, "Expected NO APK v3/v3.1 signing blocks")
        cert = certs[0]
        self.assertEqual(len(cert), PIN["cert_size_bytes"])
        self.assertEqual(hashlib.sha256(cert).hexdigest(), PIN["cert_sha256"])


class TestFixAvbArmQemu(unittest.TestCase):
    def _make_unsigned_avb_image(self, path: Path, corrupt_digest: bool = True) -> tuple[bytes, bytes]:
        payload = os.urandom(4096)
        salt = os.urandom(16)
        true_digest = hashlib.sha256(salt + payload).digest()
        stored_digest = b"\xAA" * 32 if corrupt_digest else true_digest
        name = b"boot"
        var_len = len(name) + len(salt) + len(stored_digest)
        padded_n = (116 + var_len + 7) & ~7
        # hash descriptor tag=2
        desc = bytearray(16 + padded_n)
        struct.pack_into(">QQ", desc, 0, 2, padded_n)
        struct.pack_into(">Q", desc, 16, len(payload) if not corrupt_digest else 8192)
        desc[24:30] = b"sha256"
        struct.pack_into(">IIII", desc, 56, len(name), len(salt), len(stored_digest), 0)
        desc[132:132 + 4] = name
        desc[136:136 + len(salt)] = salt
        desc[136 + len(salt):136 + len(salt) + 32] = stored_digest

        aux = bytes(desc)
        vsize = 256 + len(aux)
        hdr = bytearray(256)
        hdr[0:4] = b"AVB0"
        struct.pack_into(">Q", hdr, 12, 0)         # auth size = 0
        struct.pack_into(">Q", hdr, 20, len(aux))  # aux size
        struct.pack_into(">I", hdr, 28, 0)         # algorithm_type = 0 (NONE / unsigned)
        struct.pack_into(">Q", hdr, 96, 0)         # descriptors offset
        struct.pack_into(">Q", hdr, 104, len(aux)) # descriptors length

        voff = len(payload)
        footer = bytearray(64)
        footer[0:4] = b"AVBf"
        struct.pack_into(">I", footer, 4, 1)
        struct.pack_into(">Q", footer, 12, len(payload))
        struct.pack_into(">Q", footer, 20, voff)
        struct.pack_into(">Q", footer, 28, vsize)
        img = payload + bytes(hdr) + aux + bytes(footer)
        path.write_bytes(img)
        return payload, true_digest

    def test_fix_avb_arm_under_qemu(self) -> None:
        if not FIX_AVB_ARM.is_file() or not shutil.which("qemu-arm-static"):
            self.skipTest("fix-avb-arm or qemu-arm-static missing")
        bb = shutil.which("busybox") or "/usr/bin/env"
        # Use a tiny wrapper script calling sha256sum since desktop busybox may not be installed
        with tempfile.TemporaryDirectory() as td:
            wrap = Path(td) / "bb_wrap.sh"
            wrap.write_text("#!/bin/sh\nshift\nexec sha256sum\n", encoding="utf-8")
            os.chmod(wrap, 0o755)

            # 1. Non-AVB image passes through untouched
            non_avb = Path(td) / "nonavb.img"
            orig = b"ANDROID!" + b"\x00" * 4096
            non_avb.write_bytes(orig)
            subprocess.run(["qemu-arm-static", str(FIX_AVB_ARM), "--if-unsigned", str(non_avb), str(wrap)], check=True)
            self.assertEqual(non_avb.read_bytes(), orig)

            # 2. Signed AVB image (algo != 0) passes through untouched
            signed_avb = Path(td) / "signed.img"
            self._make_unsigned_avb_image(signed_avb, corrupt_digest=True)
            b = bytearray(signed_avb.read_bytes())
            struct.pack_into(">I", b, 4096 + 28, 1)  # SHA256_RSA2048
            signed_avb.write_bytes(b)
            before = bytes(b)
            subprocess.run(["qemu-arm-static", str(FIX_AVB_ARM), "--if-unsigned", str(signed_avb), str(wrap)], check=True)
            self.assertEqual(signed_avb.read_bytes(), before)

            # 3. Unsigned AVB image gets repaired accurately
            unsigned_avb = Path(td) / "unsigned.img"
            payload, true_digest = self._make_unsigned_avb_image(unsigned_avb, corrupt_digest=True)
            subprocess.run(["qemu-arm-static", str(FIX_AVB_ARM), "--if-unsigned", str(unsigned_avb), str(wrap)], check=True)
            repaired = unsigned_avb.read_bytes()
            repaired_size = struct.unpack_from(">Q", repaired, 4096 + 256 + 16)[0]
            repaired_digest = repaired[4096 + 256 + 136 + 16:4096 + 256 + 136 + 16 + 32]
            self.assertEqual(repaired_size, len(payload))
            self.assertEqual(repaired_digest, true_digest)


class TestReleaseArtifacts(unittest.TestCase):
    def test_anykernel_zips_and_binaries(self) -> None:
        ksu_zip = RELEASE / "Mockingjay-1.0-KSU-miatoll-A10-A17.zip"
        nonksu_zip = RELEASE / "Mockingjay-1.0-NonKSU-miatoll-A10-A17.zip"
        if not ksu_zip.is_file() or not nonksu_zip.is_file():
            self.skipTest("AnyKernel3 zips not packaged yet")

        for zpath, expect_ksu in ((ksu_zip, True), (nonksu_zip, False)):
            with zipfile.ZipFile(zpath) as z:
                self.assertIsNone(z.testzip())
                names = set(z.namelist())
                self.assertIn("Image.gz", names)
                self.assertIn("tools/fix-avb", names)
                self.assertEqual("ksud" in names, expect_ksu)
                ak = z.read("anykernel.sh").decode("utf-8")
                self.assertIn("BLOCK=/dev/block/bootdevice/by-name/boot;", ak)
                self.assertNotIn("block=/dev/block", ak)
                self.assertIn("IS_SLOT_DEVICE=0;", ak)
                self.assertNotIn("androidboot.selinux=permissive", ak)
                self.assertIn('MJ_VERSION="1.1"', ak)
                core = z.read("tools/ak3-core.sh").decode("utf-8")
                self.assertIn("d33c01c2fd84faff24c8b80b60ed32df735fc966cff2472b1d30403c3e6fec1f", core)
                info = json.loads(z.read("BUILD-INFO.txt").decode("utf-8"))
                self.assertEqual(info["version"], "1.1")
                if expect_ksu:
                    self.assertIn("00-mockingjay-bootlocked.sh", ak)
                    self.assertIn("resetprop -n ro.boot.verifiedbootstate green", ak)
                for exe in ("anykernel.sh", "tools/fix-avb", "tools/ak3-core.sh", "META-INF/com/google/android/update-binary"):
                    mode = (z.getinfo(exe).external_attr >> 16) & 0o777
                    self.assertEqual(mode, 0o755, f"{zpath.name}:{exe} mode={oct(mode)}")

    def test_symvers_signed_modules_and_images(self) -> None:
        import gzip
        import io
        ksu_dir = RELEASE / "build-ksu"
        nonksu_dir = RELEASE / "build-nonksu"
        if not (ksu_dir / "Module.symvers").is_file() or not (ksu_dir / "Image.gz").is_file():
            self.skipTest("Kernel build outputs not present yet")

        sym_bytes = (ksu_dir / "Module.symvers").read_bytes()
        sym_lines = sym_bytes.decode("utf-8").splitlines()
        self.assertEqual(len(sym_lines), 12236)
        self.assertEqual(
            hashlib.sha256(sym_bytes).hexdigest(),
            "1ce7153529b53f3f4bf361ea2e061ec575e712cd47cc5a0f10a854cf91d19ac3",
        )
        layout = [l for l in sym_lines if "\tmodule_layout\t" in l]
        self.assertEqual(len(layout), 1)
        self.assertTrue(layout[0].startswith("0xed5659d1\t"))

        # Signed modules must contain appended module signature trailer
        kos = list((ksu_dir / "modules").glob("*.ko"))
        self.assertGreater(len(kos), 0)
        for ko in kos:
            self.assertIn(b"~Module signature appended~", ko.read_bytes(), f"Unsigned module: {ko.name}")

        # Verify KSU Image.gz embeds exact IKCONFIG, package name, and Manager cert hash
        ksu_raw = gzip.decompress((ksu_dir / "Image.gz").read_bytes())
        cfg_bytes = (ksu_dir / "generated.config.txt").read_bytes()
        a = ksu_raw.index(b"IKCFG_ST") + 8
        b = ksu_raw.index(b"IKCFG_ED")
        self.assertEqual(gzip.GzipFile(fileobj=io.BytesIO(ksu_raw[a:b])).read(), cfg_bytes)
        self.assertIn(PIN["package_name"].encode("ascii"), ksu_raw)
        self.assertIn(PIN["cert_sha256"].encode("ascii"), ksu_raw)
        self.assertIn(b"4.14.357-openela-mockingjay-1.1", ksu_raw)

        # Verify Non-KSU Image.gz contains zero KernelSU traces
        if (nonksu_dir / "Image.gz").is_file():
            nk_raw = gzip.decompress((nonksu_dir / "Image.gz").read_bytes())
            self.assertNotIn(b"KernelSU", nk_raw)
            self.assertIn(b"4.14.357-openela-mockingjay-1.1-nonksu", nk_raw)

    def test_log_collector_zip(self) -> None:
        cz = RELEASE / "Mockingjay-Boot-Log-Collector.zip"
        if not cz.is_file():
            self.skipTest("Log collector zip not built yet")
        expected = {
            "META-INF/com/google/android/update-binary": 0o755,
            "collector.sh": 0o755,
            "META-INF/com/google/android/updater-script": 0o644,
            "README-ID.txt": 0o644,
        }
        with zipfile.ZipFile(cz) as z:
            self.assertIsNone(z.testzip())
            self.assertEqual(set(z.namelist()), set(expected))
            for name, want_mode in expected.items():
                mode = (z.getinfo(name).external_attr >> 16) & 0o777
                self.assertEqual(mode, want_mode, f"{name} mode={oct(mode)}")
            script = z.read("collector.sh").decode("utf-8")
            self.assertIn("/sdcard/Mockingjay", script)
            self.assertIn("Mockingjay-logs", script)


class TestNoMountAndSusfsHelper(unittest.TestCase):
    def test_libmjsusfs_nomount_and_open_redirect(self) -> None:
        apk_path = RELEASE / "SYNTHETICA-ReV-1.0-Mockingjay-Manager.apk"
        if not apk_path.is_file():
            self.skipTest("Manager APK missing")
        with zipfile.ZipFile(apk_path) as z:
            data = z.read("lib/arm64-v8a/libmjsusfs.so")
        # 1. Verify bundled binary is valid AArch64 ELF (e_machine = 183 / EM_AARCH64)
        self.assertEqual(data[:4], b"\x7fELF")
        self.assertEqual(struct.unpack_from("<H", data, 18)[0], 183)
        for tok in (
            b"nm_inject",
            b"nm_whiteout",
            b"nm_del",
            b"nm_block_uid",
            b"nm_unblock_uid",
            b"nm_status",
            b"nm_list",
            b"nm_clear",
            b"open_redirect",
            b"priority_filter",
            b"nomount",
        ):
            self.assertIn(tok, data, f"Missing symbol/cmd {tok!r} in bundled libmjsusfs.so")

        # 2. Host-compile mjsusfs.c to verify _Static_assert(sizeof(nm_payload)==4096) & runtime nm_status JSON
        src = REPO / "manager/app/src/main/cpp/mjsusfs.c"
        with tempfile.TemporaryDirectory() as td:
            bin_path = Path(td) / "mjsusfs_host"
            subprocess.run(
                ["gcc", "-std=c11", "-O2", "-Wall", "-Wextra", str(src), "-o", str(bin_path)],
                check=True,
            )
            usage = subprocess.run([str(bin_path)], capture_output=True, text=True)
            for tok in ("nm_inject", "nm_block_uid", "open_redirect", "priority_filter"):
                self.assertIn(tok, usage.stderr)
            st = subprocess.run([str(bin_path), "nm_status"], capture_output=True, text=True, check=True)
            parsed = json.loads(st.stdout.strip())
            self.assertIn("active", parsed)
            self.assertIn("rules", parsed)
            self.assertIn("uids", parsed)


class TestManagerZeroGimmicks(unittest.TestCase):
    def test_no_fake_mocks_and_real_catalog_present(self) -> None:
        apk_path = RELEASE / "SYNTHETICA-ReV-1.0-Mockingjay-Manager.apk"
        if not apk_path.is_file():
            self.skipTest("Manager APK not built yet")
        with zipfile.ZipFile(apk_path) as z:
            html = z.read("assets/www/index.html").decode("utf-8")

        for fake in (
            "Perisai Privasi Otomatis",
            "Jalur Cepat Nusantara",
            "'Singapura'",
            "'Belanda'",
            "[18, 33, 45, 67]",
            "Lokasi Samaran Halus",
        ):
            self.assertNotIn(fake, html, f"Found leftover fake mockup string: {fake}")

        for repo in (
            "Dr-TSNG/ZygiskNext",
            "PerformanC/ReZygisk",
            "maxsteeel/nomount",
            "sidex15/susfs4ksu-module",
            "osm0sis/PlayIntegrityFork",
            "5ec1cff/TrickyStore",
            "KOWX712/Tricky-Addon-Update-Target-List",
            "bindhosts/bindhosts",
            "symbuzzer/systemless-hosts-KernelSU-module",
            "JingMatrix/Vector",
            "snake-4/Zygisk-Assistant",
            "j-hc/zygisk-detach",
        ):
            self.assertIn(repo, html, f"Missing verified module repo: {repo}")

        for bridge_fn in (
            "installCatalogModule",
            "getNoMountStatusJson",
            "getZygiskStatusJson",
            "toggleSystemlessHosts",
            "applyDeviceDisguise",
        ):
            self.assertIn(bridge_fn, html, f"Missing real bridge call: {bridge_fn}")


if __name__ == "__main__":
    unittest.main()
