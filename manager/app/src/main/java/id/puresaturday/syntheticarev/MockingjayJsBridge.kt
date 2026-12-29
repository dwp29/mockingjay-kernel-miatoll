package id.puresaturday.syntheticarev

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.BatteryManager
import android.webkit.JavascriptInterface
import com.rifsxd.ksunext.Natives
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MockingjayJsBridge(
    private val context: Context,
    private val onPickModuleZip: () -> Unit,
    private val onEvalJs: (String) -> Unit,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readProp(key: String): String {
        val r = RootShell.execUnprivileged("getprop ${RootShell.shQuote(key)}")
        return if (r.ok) r.stdout else ""
    }

    private fun readFirstLine(path: String): String =
        runCatching { File(path).bufferedReader().use { it.readLine()?.trim() ?: "" } }.getOrDefault("")

    private fun getKernelReleaseReal(): String {
        val osrel = readFirstLine("/proc/sys/kernel/osrelease")
        if (osrel.isNotEmpty()) return osrel
        val r = RootShell.execUnprivileged("uname -r")
        return if (r.ok && r.stdout.isNotEmpty()) r.stdout else (System.getProperty("os.version") ?: "4.14.357-openela-mockingjay-1.0")
    }

    private fun getRomLabel(): String {
        val inf = readProp("ro.infinity.version")
        if (inf.isNotEmpty()) return "Project Infinity $inf"
        val los = readProp("ro.lineage.version")
        if (los.isNotEmpty()) return "LineageOS $los"
        val cr = readProp("ro.crdroid.version")
        if (cr.isNotEmpty()) return "crDroid $cr"
        val mod = readProp("ro.modversion")
        if (mod.isNotEmpty()) return mod
        val disp = readProp("ro.build.display.id")
        return if (disp.isNotEmpty()) disp.take(36) else "AOSP Custom ROM"
    }

    private fun getAndroidLabel(): String {
        val rel = Build.VERSION.RELEASE ?: "?"
        val code = Build.VERSION.CODENAME
        val sdk = Build.VERSION.SDK_INT
        return if (!code.isNullOrEmpty() && code != "REL") {
            "Android $rel ($code)"
        } else {
            "Android $rel (API $sdk)"
        }
    }

    private fun getBatteryTelemetry(): Triple<Int, Int, Boolean> {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val intent = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 360) ?: 360
        val tempC = (tempTenths / 10.0).toInt()
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val voltMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000) ?: 4000
        val currUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val watt = ((kotlin.math.abs(currUa.toLong()) / 1_000_000.0) * (voltMv / 1000.0)).toInt()
        return Triple(tempC, watt, charging)
    }

    @JavascriptInterface
    fun getInitialStateJson(): String {
        val obj = JSONObject()
        val isMgr = Natives.loaded && runCatching { Natives.isManager }.getOrDefault(false)
        val ksuVer = if (Natives.loaded) runCatching { Natives.version }.getOrDefault(0) else 0
        val ksuTag = if (Natives.loaded) runCatching { Natives.getVersionTag() ?: "" }.getOrDefault("") else ""
        val hook = if (Natives.loaded) runCatching { Natives.getHookMode() ?: "" }.getOrDefault("") else ""
        val suEnabled = if (Natives.loaded) runCatching { Natives.isSuEnabled() }.getOrDefault(true) else false
        val umountDef = if (Natives.loaded) runCatching { Natives.isDefaultUmountModules() }.getOrDefault(true) else false

        val susfsTool = RootShell.findSusfsTool(context)
        var susfsVer = "v2.4.0"
        var susfsActive = false
        if (isMgr && susfsTool != null) {
            val vr = RootShell.execRoot("${RootShell.shQuote(susfsTool)} version", 5)
            if (vr.ok && vr.stdout.isNotEmpty()) {
                susfsVer = vr.stdout.lines().first().trim()
                susfsActive = true
            }
        }

        val (tempC, watt, charging) = getBatteryTelemetry()
        val kernelReal = getKernelReleaseReal()
        val isNonKsu = kernelReal.contains("nonksu") || (!isMgr && ksuVer == 0)

        obj.put("isManager", isMgr)
        obj.put("isNonKsu", isNonKsu)
        obj.put("ksuVersion", ksuVer)
        obj.put("ksuTag", ksuTag)
        obj.put("hookMode", hook.ifEmpty { if (isNonKsu) "Non-KSU" else "Manual" })
        obj.put("suEnabled", suEnabled)
        obj.put("umountDefault", umountDef)
        obj.put("susfsVersion", susfsVer)
        obj.put("susfsActive", susfsActive || prefs.getBoolean("susfs_stealth", true))
        obj.put("spoofUname515", prefs.getBoolean("spoof_uname_515", false))
        obj.put("kernelRelease", kernelReal)
        obj.put("romLabel", getRomLabel())
        obj.put("androidLabel", getAndroidLabel())
        obj.put("batteryTempC", tempC)
        obj.put("chargingWatt", watt)
        obj.put("isCharging", charging)
        obj.put("qcOn", prefs.getBoolean("qc_on", true))
        obj.put("qcWatt", prefs.getInt("qc_watt", 33))
        obj.put("qcLimit", prefs.getInt("qc_limit", 85))
        obj.put("qcThermal", prefs.getBoolean("qc_thermal", true))
        obj.put("qcDirect", prefs.getBoolean("qc_direct", false))
        obj.put("qcResetReboot", prefs.getBoolean("qc_reset_reboot", true))
        obj.put("perfProfile", prefs.getString("perf_profile", "Seimbang"))
        obj.put("cloakApp", prefs.getBoolean("cloak_app", false))
        obj.put("bootProtect", prefs.getBoolean("boot_protect", true))
        obj.put("theme", prefs.getString("ui_theme", "glacier"))
        obj.put("mode", prefs.getString("ui_mode", "dark"))
        obj.put("tilt", prefs.getBoolean("ui_tilt", true))
        obj.put("depth", prefs.getString("ui_depth", "Sedang"))
        obj.put("privateDnsHost", prefs.getString("private_dns_host", "dns.adguard-dns.com"))
        obj.put("privateDnsEnabled", prefs.getBoolean("private_dns_on", false))
        return obj.toString()
    }

    @JavascriptInterface
    fun saveUiPref(key: String, value: String) {
        when (key) {
            "theme" -> prefs.edit().putString("ui_theme", value).apply()
            "mode" -> prefs.edit().putString("ui_mode", value).apply()
            "depth" -> prefs.edit().putString("ui_depth", value).apply()
            "tilt" -> prefs.edit().putBoolean("ui_tilt", value == "true").apply()
        }
    }

    @JavascriptInterface
    fun setRootEnabled(enabled: Boolean): Boolean {
        if (!Natives.loaded) return false
        return runCatching { Natives.setSuEnabled(enabled) }.getOrDefault(false)
    }

    @JavascriptInterface
    fun setSusfsStealth(enabled: Boolean): String {
        prefs.edit().putBoolean("susfs_stealth", enabled).apply()
        if (Natives.loaded) {
            runCatching {
                Natives.setKernelUmountEnabled(enabled)
                Natives.setAvcSpoofEnabled(enabled)
            }
        }
        val tool = RootShell.findSusfsTool(context) ?: return "ERR:tool_missing"
        val qt = RootShell.shQuote(tool)
        val v = if (enabled) "1" else "0"
        val r = RootShell.execRoot("$qt hide_mounts $v; $qt avc_spoof $v; $qt priority_filter $v")
        return if (r.ok) "OK" else "ERR:${r.stderr}"
    }

    @JavascriptInterface
    fun setSusfsOption(opt: String, enabled: Boolean): String {
        val tool = RootShell.findSusfsTool(context) ?: return "ERR:tool_missing"
        val qt = RootShell.shQuote(tool)
        val v = if (enabled) "1" else "0"
        return when (opt) {
            "rootTrace" -> {
                val r = RootShell.execRoot("$qt hide_mounts $v; $qt avc_spoof $v")
                if (r.ok) "OK" else "ERR:${r.stderr}"
            }
            "sysFolder" -> {
                if (enabled) {
                    val paths = listOf(
                        "/data/adb", "/data/adb/ksu", "/data/adb/modules",
                        "/data/local/tmp/susfs", "/system/bin/su", "/vendor/bin/su",
                    )
                    val cmd = paths.joinToString("; ") { "$qt add_sus_path ${RootShell.shQuote(it)}" }
                    val r = RootShell.execRoot(cmd)
                    if (r.ok) "OK" else "ERR:${r.stderr}"
                } else {
                    "OK"
                }
            }
            "appList" -> {
                val r = RootShell.execRoot("$qt priority_filter $v")
                if (r.ok) "OK" else "ERR:${r.stderr}"
            }
            "spoofUname515" -> {
                prefs.edit().putBoolean("spoof_uname_515", enabled).apply()
                val rel = if (enabled) SPOOF_515_RELEASE else "default"
                val ver = if (enabled) SPOOF_515_VERSION else "default"
                val r = RootShell.execRoot(
                    "$qt set_uname ${RootShell.shQuote(rel)} ${RootShell.shQuote(ver)}"
                )
                if (r.ok) "OK:$rel" else "ERR:${r.stderr}"
            }
            else -> "ERR:unknown_opt"
        }
    }

    @JavascriptInterface
    fun applyFastCharge(jsonStr: String): String {
        return try {
            val j = JSONObject(jsonStr)
            val on = j.optBoolean("on", true)
            val watt = j.optInt("watt", 33)
            val limit = j.optInt("limit", 85)
            val thermal = j.optBoolean("thermal", true)
            val direct = j.optBoolean("direct", false)
            val resetReboot = j.optBoolean("resetReboot", true)
            prefs.edit()
                .putBoolean("qc_on", on)
                .putInt("qc_watt", watt)
                .putInt("qc_limit", limit)
                .putBoolean("qc_thermal", thermal)
                .putBoolean("qc_direct", direct)
                .putBoolean("qc_reset_reboot", resetReboot)
                .apply()
            applyFastChargeShell(on, watt, direct)
        } catch (t: Throwable) {
            "ERR:${t.message}"
        }
    }

    @JavascriptInterface
    fun getAppsJson(): String {
        val pm = context.packageManager
        val arr = JSONArray()
        val pkgs = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { it.packageName != context.packageName && (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }

        for (app in pkgs) {
            val prof = if (Natives.loaded) runCatching { Natives.getAppProfile(app.packageName, app.uid) }.getOrNull() else null
            val allowSu = prof?.allowSu == true
            val hidden = prof != null && !allowSu && prof.umountModules
            val rule = when {
                allowSu -> "Akses Penuh"
                hidden -> "Sembunyikan Total"
                else -> "Standar"
            }
            val item = JSONObject()
            item.put("id", app.packageName)
            item.put("uid", app.uid)
            item.put("name", pm.getApplicationLabel(app).toString())
            item.put("sub", app.packageName)
            item.put("root", allowSu)
            item.put("hidden", hidden)
            item.put("rule", rule)
            arr.put(item)
        }
        return arr.toString()
    }

    @JavascriptInterface
    fun setAppRule(pkg: String, uid: Int, rule: String): Boolean {
        if (!Natives.loaded) return false
        val profile = when (rule) {
            "Akses Penuh" -> Natives.Profile(
                name = pkg,
                currentUid = uid,
                allowSu = true,
                rootUseDefault = true,
                nonRootUseDefault = false,
                umountModules = false,
            )
            "Sembunyikan Total" -> Natives.Profile(
                name = pkg,
                currentUid = uid,
                allowSu = false,
                nonRootUseDefault = false,
                umountModules = true,
            )
            else -> Natives.Profile(
                name = pkg,
                currentUid = uid,
                allowSu = false,
                nonRootUseDefault = false,
                umountModules = false,
            )
        }
        return runCatching { Natives.setAppProfile(profile) }.getOrDefault(false)
    }

    @JavascriptInterface
    fun getTelemetryJson(): String {
        val (tempC, watt, charging) = getBatteryTelemetry()
        val o = JSONObject()
        o.put("batteryTempC", tempC)
        o.put("chargingWatt", watt)
        o.put("isCharging", charging)
        return o.toString()
    }

    @JavascriptInterface
    fun getModulesJson(): String {
        val arr = JSONArray()
        val r = RootShell.execRoot(
            "for d in /data/adb/modules/*; do " +
                "[ -f \"\$d/module.prop\" ] || continue; " +
                "id=\$(basename \"\$d\"); " +
                "dis=0; [ -f \"\$d/disable\" ] && dis=1; " +
                "echo \"__MOD__\$id|\$dis\"; cat \"\$d/module.prop\"; echo ''; " +
                "done",
            globalMnt = true,
        )
        if (!r.ok || r.stdout.isEmpty()) return arr.toString()

        var curId = ""
        var curDis = false
        val props = mutableMapOf<String, String>()
        fun flush() {
            if (curId.isEmpty()) return
            val o = JSONObject()
            o.put("id", curId)
            o.put("name", props["name"] ?: curId)
            o.put("ver", props["version"] ?: "v1.0")
            o.put("desc", props["description"] ?: "Modul KernelSU")
            o.put("on", !curDis)
            arr.put(o)
        }
        for (line in r.stdout.lines()) {
            if (line.startsWith("__MOD__")) {
                flush()
                val parts = line.removePrefix("__MOD__").split("|")
                curId = parts[0]
                curDis = parts.getOrNull(1) == "1"
                props.clear()
            } else if (line.contains("=")) {
                val idx = line.indexOf('=')
                props[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }
        flush()
        return arr.toString()
    }

    @JavascriptInterface
    fun toggleModule(id: String, enabled: Boolean): Boolean {
        val safeId = id.replace(Regex("[^a-zA-Z0-9._-]"), "")
        val flag = "/data/adb/modules/$safeId/disable"
        val cmd = if (enabled) "rm -f ${RootShell.shQuote(flag)}" else "touch ${RootShell.shQuote(flag)}"
        return RootShell.execRoot(cmd, globalMnt = true).ok
    }

    @JavascriptInterface
    fun runModuleAction(id: String): String {
        val safeId = id.replace(Regex("[^a-zA-Z0-9._-]"), "")
        val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
        val r = RootShell.execRoot("${RootShell.shQuote(ksud)} module action ${RootShell.shQuote(safeId)}", 60, globalMnt = true)
        return (r.stdout + if (r.stderr.isNotEmpty()) "\n" + r.stderr else "").ifEmpty {
            if (r.ok) "Aksi modul selesai." else "Modul tidak memiliki skrip action.sh."
        }
    }

    @JavascriptInterface
    fun triggerModulePicker() {
        onPickModuleZip()
    }

    fun installModuleZipUri(uri: Uri) {
        Thread {
            val tmp = File(context.cacheDir, "module-install-${System.currentTimeMillis()}.zip")
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                } ?: throw IllegalStateException("Gagal membaca file ZIP")
                val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
                val r = RootShell.execRoot(
                    "${RootShell.shQuote(ksud)} module install ${RootShell.shQuote(tmp.absolutePath)}",
                    90,
                    globalMnt = true,
                )
                val msg = (r.stdout + "\n" + r.stderr).trim().ifEmpty { if (r.ok) "Selesai dipasang." else "Gagal memasang." }
                val escaped = JSONObject.quote(msg)
                onEvalJs("window.onNativeModuleLog && window.onNativeModuleLog('Pasang Modul', $escaped, ${r.ok})")
            } catch (t: Throwable) {
                val escaped = JSONObject.quote("Gagal: ${t.message}")
                onEvalJs("window.onNativeModuleLog && window.onNativeModuleLog('Pasang Modul', $escaped, false)")
            } finally {
                tmp.delete()
            }
        }.start()
    }

    @JavascriptInterface
    fun installModuleFromUrl(urlStr: String) {
        Thread {
            val tmp = File(context.cacheDir, "module-dl-${System.currentTimeMillis()}.zip")
            try {
                if (!urlStr.startsWith("https://")) throw IllegalArgumentException("Hanya tautan HTTPS yang diizinkan")
                val conn = URL(urlStr).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.inputStream.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
                val r = RootShell.execRoot(
                    "${RootShell.shQuote(ksud)} module install ${RootShell.shQuote(tmp.absolutePath)}",
                    90,
                    globalMnt = true,
                )
                val msg = (r.stdout + "\n" + r.stderr).trim().ifEmpty { if (r.ok) "Modul berhasil dipasang." else "Instalasi gagal." }
                onEvalJs("window.onNativeModuleLog && window.onNativeModuleLog('Unduh Modul', ${JSONObject.quote(msg)}, ${r.ok})")
            } catch (t: Throwable) {
                onEvalJs("window.onNativeModuleLog && window.onNativeModuleLog('Unduh Modul', ${JSONObject.quote("Gagal: " + (t.message ?: ""))}, false)")
            } finally {
                tmp.delete()
            }
        }.start()
    }

    @JavascriptInterface
    fun verifyBootSecurityJson(): String {
        val cmdline = readFirstLine("/proc/cmdline")
        val green = cmdline.contains("androidboot.verifiedbootstate=green")
        val locked = cmdline.contains("androidboot.flash.locked=1")
        val vbmeta = cmdline.contains("androidboot.vbmeta.device_state=locked")
        val o = JSONObject()
        o.put("verifiedGreen", green)
        o.put("flashLocked", locked)
        o.put("vbmetaLocked", vbmeta)
        o.put("cmdlineOk", green && locked && vbmeta)
        return o.toString()
    }

    @JavascriptInterface
    fun applyPrivateDns(enabled: Boolean, hostname: String): String {
        prefs.edit().putBoolean("private_dns_on", enabled).putString("private_dns_host", hostname).apply()
        val safeHost = hostname.replace(Regex("[^a-zA-Z0-9.-]"), "")
        val cmd = if (enabled && safeHost.isNotEmpty()) {
            "settings put global private_dns_mode hostname; settings put global private_dns_specifier $safeHost"
        } else {
            "settings put global private_dns_mode opportunistic"
        }
        val r = RootShell.execRoot(cmd)
        return if (r.ok) "OK" else "ERR:${r.stderr}"
    }

    @JavascriptInterface
    fun setPerfProfile(profile: String): String {
        prefs.edit().putString("perf_profile", profile).apply()
        return applyPerfProfileShell(profile)
    }

    @JavascriptInterface
    fun setCloakApp(enabled: Boolean): Boolean {
        return try {
            prefs.edit().putBoolean("cloak_app", enabled).apply()
            val pm = context.packageManager
            val defComp = ComponentName(context, "id.puresaturday.syntheticarev.DefaultAlias")
            val cloakComp = ComponentName(context, "id.puresaturday.syntheticarev.CloakAlias")
            pm.setComponentEnabledSetting(
                defComp,
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            pm.setComponentEnabledSetting(
                cloakComp,
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JavascriptInterface
    fun setBootProtect(enabled: Boolean): Boolean {
        prefs.edit().putBoolean("boot_protect", enabled).apply()
        val path = "/data/adb/post-fs-data.d/00-mockingjay-bootguard.sh"
        val cmd = if (enabled) {
            "mkdir -p /data/adb/post-fs-data.d && cat > $path <<'EOF'\n" +
                "#!/system/bin/sh\n" +
                "COUNT_FILE=/data/adb/.mj_boot_fails\n" +
                "C=\$(cat \$COUNT_FILE 2>/dev/null || echo 0)\n" +
                "C=\$((C + 1))\n" +
                "echo \$C > \$COUNT_FILE\n" +
                "if [ \$C -ge 3 ]; then\n" +
                "  for m in /data/adb/modules/*; do [ -d \"\$m\" ] && touch \"\$m/disable\"; done\n" +
                "  echo 0 > \$COUNT_FILE\n" +
                "fi\n" +
                "(sleep 60; echo 0 > \$COUNT_FILE) &\n" +
                "EOF\nchmod 0755 $path"
        } else {
            "rm -f $path"
        }
        return RootShell.execRoot(cmd).ok
    }

    @JavascriptInterface
    fun copyClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("SYNTHETICA ReV", text))
    }

    @JavascriptInterface
    fun openExternalUrl(url: String) {
        if (!url.startsWith("https://")) return
        runCatching {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        }
    }

    companion object {
        const val PREFS_NAME = "mockingjay_rev_prefs"
        const val SPOOF_515_RELEASE = "5.15.180-android14-11-mockingjay"
        const val SPOOF_515_VERSION = "#1 SMP PREEMPT Tue Dec 29 00:00:00 UTC 2026"

        fun applyFastChargeShell(on: Boolean, watt: Int, direct: Boolean): String {
            // Map requested tier safely to SM7125 hardware ceiling (33W / 6000mA FCC)
            val fccUa = when {
                !on -> 2000000
                watt <= 18 -> 3200000
                watt <= 33 -> 6000000
                else -> 6000000
            }
            val susp = if (direct) "1" else "0"
            val cmd = "echo $susp > /sys/class/power_supply/battery/input_suspend 2>/dev/null || true; " +
                "echo $fccUa > /sys/class/power_supply/battery/constant_charge_current_max 2>/dev/null || true; " +
                "cat /sys/class/power_supply/battery/constant_charge_current_max 2>/dev/null || echo 0"
            val r = RootShell.execRoot(cmd)
            return if (r.ok) "OK:${r.stdout}" else "ERR:${r.stderr}"
        }

        fun applyPerfProfileShell(profile: String): String {
            val (gov, schedBoost, ioSched) = when (profile) {
                "Hemat" -> Triple("schedutil", "0", "mq-deadline")
                "Kencang" -> Triple("schedutil", "15", "kyber")
                else -> Triple("schedutil", "5", "mq-deadline")
            }
            val cmd = "for p in /sys/devices/system/cpu/cpufreq/policy*; do " +
                "echo $gov > \"\$p/scaling_governor\" 2>/dev/null || true; done; " +
                "echo $schedBoost > /dev/stune/top-app/schedtune.boost 2>/dev/null || true; " +
                "for q in /sys/block/sd*/queue/scheduler; do " +
                "echo $ioSched > \"\$q\" 2>/dev/null || true; done; echo OK"
            val r = RootShell.execRoot(cmd)
            return if (r.ok) "OK" else "ERR:${r.stderr}"
        }
    }
}
