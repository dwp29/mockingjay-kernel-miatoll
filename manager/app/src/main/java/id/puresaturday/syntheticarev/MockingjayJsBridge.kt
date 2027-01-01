package id.puresaturday.syntheticarev

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.webkit.JavascriptInterface
import com.rifsxd.ksunext.Natives
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MockingjayJsBridge(
    private val context: Context,
    private val onPickModuleZip: () -> Unit,
    private val onEvalJs: (String) -> Unit,
    private val getSafeInsets: () -> Pair<Int, Int> = { Pair(28, 14) },
    private val onLightModeChanged: (Boolean) -> Unit = {},
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val ioPool = Executors.newCachedThreadPool()

    private fun readProp(key: String): String {
        val r = RootShell.execUnprivileged("getprop ${RootShell.shQuote(key)}")
        return if (r.ok) r.stdout.trim() else ""
    }

    private fun readFirstLine(path: String): String =
        runCatching { File(path).bufferedReader().use { it.readLine()?.trim() ?: "" } }.getOrDefault("")

    private fun getKernelReleaseReal(): String {
        val osrel = readFirstLine("/proc/sys/kernel/osrelease")
        if (osrel.isNotEmpty()) return osrel
        val r = RootShell.execUnprivileged("uname -r")
        return if (r.ok && r.stdout.isNotEmpty()) r.stdout else (System.getProperty("os.version") ?: "4.14.357-openela-mockingjay-1.2")
    }

    private fun getRomLabel(): String {
        val oplusDisp = readProp("ro.build.version.oplusrom.display")
        if (oplusDisp.isNotEmpty()) return "ColorOS $oplusDisp"
        val oplusVer = readProp("ro.build.version.oplusrom")
        if (oplusVer.isNotEmpty()) return "ColorOS $oplusVer"
        val inf = readProp("ro.infinity.version")
        if (inf.isNotEmpty()) return "Project Infinity $inf"
        val hyper = readProp("ro.mi.os.version.name")
        if (hyper.isNotEmpty()) return "HyperOS $hyper"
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

    private data class BatteryTelemetry(
        val tempC: Int,
        val tempFloat: Float,
        val watt: Int,
        val wattFloat: Float,
        val charging: Boolean,
        val pct: Int,
        val fccMa: Int,
        val currMa: Int,
        val battVoltMv: Int,
        val vbusMv: Int,
        val realType: String,
        val chargeType: String,
        val statusLabel: String,
        val thermalLevel: Int,
        val cycleCount: Int,
        val chargingEnabled: Boolean,
    )

    private fun normalizeCurrentMa(raw: Long): Int {
        val a = abs(raw)
        return when {
            a >= 10000L -> (a / 1000L).toInt() // microamps -> mA
            else -> a.toInt() // already milliamps on some Xiaomi CAF builds
        }
    }

    private fun formatChargerType(raw: String, charging: Boolean): String {
        if (!charging && raw.isEmpty()) return "Tidak Dicas"
        val up = raw.uppercase(Locale.ROOT)
        return when {
            up.contains("PD_PPS") || up.contains("PPS") -> "USB PD PPS (33W)"
            up.contains("PD") -> "USB Power Delivery"
            up.contains("HVDCP_3P5") || up.contains("QC3P5") -> "Quick Charge 3.5"
            up.contains("HVDCP_3") -> "Quick Charge 3.0"
            up.contains("HVDCP") -> "Quick Charge 2.0"
            up.contains("DCP") -> "Adaptor AC (DCP)"
            up.contains("CDP") -> "USB CDP"
            up.contains("USB_FLOAT") -> "USB Float"
            up.contains("USB") -> "USB Standar"
            charging -> raw.ifEmpty { "Pengisian Aktif" }
            else -> "Baterai"
        }
    }

    private fun getBatteryTelemetry(useRootSysfs: Boolean = false): BatteryTelemetry {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val statusInt = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = statusInt == BatteryManager.BATTERY_STATUS_CHARGING || statusInt == BatteryManager.BATTERY_STATUS_FULL
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else 0
        val intentTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 350) ?: 350
        val intentVoltMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000) ?: 4000

        var currRaw = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        var battVoltUv = intentVoltMv.toLong() * 1000L
        var vbusUv = 0L
        var tempDeci = intentTemp
        var fccUa = 0L
        var realType = ""
        var chargeType = ""
        var statusStr = ""
        var thermLvl = -1
        var cycle = -1
        var chgEnStr = ""

        if (useRootSysfs) {
            val r = RootShell.execRoot(
                "echo \"C|\$(cat /sys/class/power_supply/battery/current_now 2>/dev/null)\"; " +
                    "echo \"V|\$(cat /sys/class/power_supply/battery/voltage_now 2>/dev/null)\"; " +
                    "echo \"T|\$(cat /sys/class/power_supply/battery/temp 2>/dev/null)\"; " +
                    "echo \"FCC|\$(cat /sys/class/power_supply/battery/constant_charge_current_max 2>/dev/null)\"; " +
                    "echo \"EN|\$(cat /sys/class/power_supply/battery/charging_enabled 2>/dev/null)\"; " +
                    "echo \"ST|\$(cat /sys/class/power_supply/battery/status 2>/dev/null)\"; " +
                    "echo \"CT|\$(cat /sys/class/power_supply/battery/charge_type 2>/dev/null)\"; " +
                    "echo \"TL|\$(cat /sys/class/power_supply/battery/system_temp_level 2>/dev/null)\"; " +
                    "echo \"CY|\$(cat /sys/class/power_supply/battery/cycle_count 2>/dev/null)\"; " +
                    "echo \"UV|\$(cat /sys/class/power_supply/usb/voltage_now 2>/dev/null)\"; " +
                    "echo \"RT|\$(cat /sys/class/power_supply/usb/real_type 2>/dev/null)\"",
                4,
            )
            if (r.ok && r.stdout.isNotEmpty()) {
                for (ln in r.stdout.lines()) {
                    val idx = ln.indexOf('|')
                    if (idx <= 0) continue
                    val k = ln.substring(0, idx)
                    val v = ln.substring(idx + 1).trim()
                    if (v.isEmpty()) continue
                    when (k) {
                        "C" -> v.toLongOrNull()?.let { currRaw = it }
                        "V" -> v.toLongOrNull()?.let { if (it > 0) battVoltUv = it }
                        "T" -> v.toIntOrNull()?.let { tempDeci = it }
                        "FCC" -> v.toLongOrNull()?.let { fccUa = it }
                        "EN" -> chgEnStr = v
                        "ST" -> statusStr = v
                        "CT" -> chargeType = v
                        "TL" -> v.toIntOrNull()?.let { thermLvl = it }
                        "CY" -> v.toIntOrNull()?.let { cycle = it }
                        "UV" -> v.toLongOrNull()?.let { vbusUv = it }
                        "RT" -> realType = v
                    }
                }
            }
        } else {
            val sCurr = readFirstLine("/sys/class/power_supply/battery/current_now").toLongOrNull()
            if (sCurr != null && sCurr != 0L) currRaw = sCurr
            fccUa = readFirstLine("/sys/class/power_supply/battery/constant_charge_current_max").toLongOrNull() ?: 0L
            chgEnStr = readFirstLine("/sys/class/power_supply/battery/charging_enabled")
            realType = readFirstLine("/sys/class/power_supply/usb/real_type")
            thermLvl = readFirstLine("/sys/class/power_supply/battery/system_temp_level").toIntOrNull() ?: -1
        }

        val battVoltMv = if (battVoltUv >= 100000L) (battVoltUv / 1000L).toInt() else battVoltUv.toInt()
        val vbusMv = if (vbusUv >= 100000L) (vbusUv / 1000L).toInt() else vbusUv.toInt()
        val currMa = normalizeCurrentMa(currRaw)
        val wattFloat = ((currMa / 1000.0) * (battVoltMv / 1000.0)).toFloat()
        val tempFloat = (tempDeci / 10.0f)
        val fccMa = if (fccUa >= 10000L) (fccUa / 1000L).toInt() else fccUa.toInt()
        val isChgReal = charging || statusStr.equals("Charging", true) || statusStr.equals("Full", true)
        val chargingEnabled = if (chgEnStr.isEmpty()) isChgReal else chgEnStr != "0"
        val statusLabel = when {
            statusStr.equals("Full", true) || statusInt == BatteryManager.BATTERY_STATUS_FULL -> "Penuh"
            !chargingEnabled && isChgReal -> "Bypass / Tertahan"
            statusStr.equals("Charging", true) || statusInt == BatteryManager.BATTERY_STATUS_CHARGING -> "Mengisi Daya"
            else -> "Menggunakan Baterai"
        }

        return BatteryTelemetry(
            tempC = (tempDeci / 10.0).toInt(),
            tempFloat = tempFloat,
            watt = wattFloat.toInt(),
            wattFloat = wattFloat,
            charging = isChgReal,
            pct = pct,
            fccMa = fccMa,
            currMa = currMa,
            battVoltMv = battVoltMv,
            vbusMv = vbusMv,
            realType = formatChargerType(realType, isChgReal),
            chargeType = chargeType.ifEmpty { if (isChgReal) "Fast" else "Normal" },
            statusLabel = statusLabel,
            thermalLevel = thermLvl,
            cycleCount = cycle,
            chargingEnabled = chargingEnabled,
        )
    }

    private fun evalConsoleStart(title: String) {
        onEvalJs("window.onConsoleStart && window.onConsoleStart(${JSONObject.quote(title)})")
    }

    private fun evalConsoleLine(line: String) {
        onEvalJs("window.onConsoleLine && window.onConsoleLine(${JSONObject.quote(line)})")
    }

    private fun evalConsoleDone(title: String, ok: Boolean, canReboot: Boolean = true) {
        onEvalJs("window.onConsoleDone && window.onConsoleDone(${JSONObject.quote(title)}, $ok, $canReboot)")
    }

    private fun detectConflictsJson(): JSONObject {
        val r = RootShell.execRoot(
            "ov=0; [ -d /data/adb/modules/meta-overlayfs ] && [ ! -f /data/adb/modules/meta-overlayfs/disable ] && [ ! -f /data/adb/modules/meta-overlayfs/remove ] && ov=1; " +
                "ts=0; [ -d /data/adb/modules/tricky_store ] && [ ! -f /data/adb/modules/tricky_store/disable ] && [ ! -f /data/adb/modules/tricky_store/remove ] && ts=1; " +
                "echo \"C|\$ov|\$ts\"",
            5,
            globalMnt = true,
        )
        var overlayConflict = false
        var trickyActive = false
        for (ln in r.stdout.lines()) {
            if (ln.startsWith("C|")) {
                val p = ln.split("|")
                overlayConflict = p.getOrNull(1) == "1"
                trickyActive = p.getOrNull(2) == "1"
            }
        }
        val adbOn = RootShell.execUnprivileged("settings get global adb_enabled").stdout.trim() == "1"
        val devOn = RootShell.execUnprivileged("settings get global development_settings_enabled").stdout.trim() == "1"
        return JSONObject()
            .put("overlayFsConflict", overlayConflict)
            .put("trickyStoreActive", trickyActive)
            .put("devOptionsVisible", adbOn || devOn)
    }

    @JavascriptInterface
    fun getSafeInsetsJson(): String {
        val (t, b) = getSafeInsets()
        return JSONObject().put("top", t).put("bottom", b).toString()
    }

    @JavascriptInterface
    fun setLightMode(isLight: Boolean) {
        prefs.edit().putString("ui_mode", if (isLight) "light" else "dark").apply()
        onLightModeChanged(isLight)
    }

    @JavascriptInterface
    fun callAsync(reqId: String, action: String, arg1: String, arg2: String) {
        ioPool.execute {
            val resultStr = try {
                when (action) {
                    "getInitialState" -> getInitialStateJson()
                    "getLiveCharge" -> getLiveChargeTelemetryJson()
                    "getTelemetry" -> getTelemetryJson()
                    "getModules" -> getModulesJson()
                    "getApps" -> getAppsJson()
                    "getZygiskStatus" -> getZygiskStatusJson()
                    "setZygiskEnabled" -> JSONObject().put("ok", setZygiskEnabled(arg1 == "true")).toString()
                    "getNoMountStatus" -> getNoMountStatusJson()
                    "setNoMountSync" -> setNoMountSync(arg1 == "true")
                    "clearNoMountRules" -> clearNoMountRules()
                    "getNoMountRules" -> getNoMountRulesText()
                    "verifyBootSecurity" -> verifyBootSecurityJson()
                    "getNetworkPrivacy" -> getNetworkPrivacyJson()
                    "getConflicts" -> detectConflictsJson().toString()
                    "setRootEnabled" -> JSONObject().put("ok", setRootEnabled(arg1 == "true")).toString()
                    "setStrictSuHide" -> JSONObject().put("ok", setStrictSuHide(arg1 == "true")).toString()
                    "setSusfsStealth" -> setSusfsStealth(arg1 == "true")
                    "setSusfsOption" -> setSusfsOption(arg1, arg2 == "true")
                    "getSusfsFeatures" -> getSusfsFeaturesText()
                    "setSelinuxStealth" -> JSONObject().put("ok", setSelinuxStealth(arg1 == "true")).toString()
                    "nukeExt4Sysfs" -> nukeExt4Sysfs()
                    "applyDeviceDisguise" -> applyDeviceDisguise(arg1)
                    "applyFastCharge" -> applyFastCharge(arg1)
                    "setAppRule" -> {
                        val j = JSONObject(arg1)
                        JSONObject().put("ok", setAppRule(j.getString("pkg"), j.getInt("uid"), j.getString("rule"))).toString()
                    }
                    "applyBankingShield" -> applyBankingShieldJson()
                    "setAutoBankShield" -> {
                        prefs.edit().putBoolean("auto_bank_shield", arg1 == "true").apply()
                        JSONObject().put("ok", true).toString()
                    }
                    "fixOverlayFsConflict" -> disableOverlayFsAndEnableNoMountJson()
                    "setStealthDevMode" -> setStealthDeveloperMode(arg1 == "true")
                    "toggleModule" -> JSONObject().put("ok", toggleModule(arg1, arg2 == "true")).toString()
                    "uninstallModule" -> JSONObject().put("ok", uninstallModule(arg1)).toString()
                    "setVpnStealth" -> setVpnStealth(arg1 == "true")
                    "applyPrivateDns" -> applyPrivateDns(arg1 == "true", arg2)
                    "setPerfProfile" -> setPerfProfile(arg1)
                    "setCloakApp" -> JSONObject().put("ok", setCloakApp(arg1 == "true")).toString()
                    "setBootProtect" -> JSONObject().put("ok", setBootProtect(arg1 == "true")).toString()
                    "systemPowerAction" -> systemPowerAction(arg1)
                    else -> JSONObject().put("error", "unknown_action:$action").toString()
                }
            } catch (t: Throwable) {
                JSONObject().put("error", t.message ?: "bridge_error").toString()
            }
            onEvalJs("window.onBridgeAsync && window.onBridgeAsync(${JSONObject.quote(reqId)}, ${JSONObject.quote(resultStr)})")
        }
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
        val selinuxHide = if (Natives.loaded) runCatching { Natives.isSelinuxHideEnabled() }.getOrDefault(prefs.getBoolean("selinux_stealth", false)) else prefs.getBoolean("selinux_stealth", false)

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

        val tel = getBatteryTelemetry(useRootSysfs = isMgr)
        val kernelReal = getKernelReleaseReal()
        val isNonKsu = kernelReal.contains("nonksu") || (!isMgr && ksuVer == 0)
        val hwName = readProp("ro.boot.hwname").ifEmpty { readProp("ro.product.board") }
        val (safeTop, safeBottom) = getSafeInsets()
        val conflicts = if (isMgr) detectConflictsJson() else JSONObject()

        obj.put("managerVersion", "1.2.0")
        obj.put("isManager", isMgr)
        obj.put("isNonKsu", isNonKsu)
        obj.put("ksuVersion", ksuVer)
        obj.put("ksuTag", ksuTag)
        obj.put("hookMode", hook.ifEmpty { if (isNonKsu) "Non-KSU" else "Manual" })
        obj.put("suEnabled", suEnabled)
        obj.put("strictSuHide", prefs.getBoolean("strict_su_hide", false))
        obj.put("umountDefault", umountDef)
        obj.put("autoBankShield", prefs.getBoolean("auto_bank_shield", true))
        obj.put("overlayFsConflict", conflicts.optBoolean("overlayFsConflict", false))
        obj.put("trickyStoreActive", conflicts.optBoolean("trickyStoreActive", false))
        obj.put("devOptionsVisible", conflicts.optBoolean("devOptionsVisible", false))
        obj.put("susfsVersion", susfsVer)
        obj.put("susfsActive", susfsActive || prefs.getBoolean("susfs_stealth", true))
        obj.put("spoofUname515", prefs.getBoolean("spoof_uname_515", false))
        obj.put("selinuxStealth", selinuxHide)
        obj.put("nomountSync", prefs.getBoolean("nomount_sync", false))
        obj.put("vpnStealth", prefs.getBoolean("vpn_stealth", false))
        obj.put("disguisePreset", prefs.getString("device_disguise", "Asli ROM"))
        obj.put("deviceModel", readProp("ro.product.model").ifEmpty { Build.MODEL ?: "miatoll" })
        obj.put("hwName", hwName.ifEmpty { "miatoll" })
        obj.put("kernelRelease", kernelReal)
        obj.put("romLabel", getRomLabel())
        obj.put("androidLabel", getAndroidLabel())
        obj.put("batteryTempC", tel.tempC)
        obj.put("batteryTempFloat", tel.tempFloat.toDouble())
        obj.put("chargingWatt", tel.watt)
        obj.put("chargingWattFloat", tel.wattFloat.toDouble())
        obj.put("currMa", tel.currMa)
        obj.put("battVoltMv", tel.battVoltMv)
        obj.put("vbusMv", tel.vbusMv)
        obj.put("realType", tel.realType)
        obj.put("statusLabel", tel.statusLabel)
        obj.put("thermalLevel", tel.thermalLevel)
        obj.put("cycleCount", tel.cycleCount)
        obj.put("isCharging", tel.charging)
        obj.put("batteryPct", tel.pct)
        obj.put("fccMa", tel.fccMa)
        obj.put("chargingEnabled", tel.chargingEnabled)
        obj.put("qcOn", prefs.getBoolean("qc_on", true))
        obj.put("qcWatt", prefs.getInt("qc_watt", 33).coerceAtMost(33))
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
        obj.put("safeTop", safeTop)
        obj.put("safeBottom", safeBottom)
        return obj.toString()
    }

    @JavascriptInterface
    fun saveUiPref(key: String, value: String) {
        when (key) {
            "theme" -> prefs.edit().putString("ui_theme", value).apply()
            "mode" -> {
                prefs.edit().putString("ui_mode", value).apply()
                onLightModeChanged(value == "light")
            }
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
    fun setStrictSuHide(hide: Boolean): Boolean {
        prefs.edit().putBoolean("strict_su_hide", hide).apply()
        if (!Natives.loaded) return false
        return runCatching {
            Natives.setDefaultUmountModules(true)
            Natives.setKernelUmountEnabled(true)
            Natives.setSuEnabled(!hide)
        }.getOrDefault(false)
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
                    val paths = mutableListOf(
                        "/data/adb", "/data/adb/ksu", "/data/adb/modules",
                        "/data/local/tmp/susfs", "/system/bin/su", "/vendor/bin/su",
                        "/sdcard/TWRP", "/sdcard/Fox", "/sdcard/OrangeFox",
                        "/sdcard/Mockingjay", "/sdcard/Mockingjay-logs",
                        "/system/addon.d", "/system/bin/install-recovery.sh",
                        "/vendor/bin/install-recovery.sh",
                    )
                    File(context.applicationInfo.sourceDir).parentFile?.absolutePath?.let { paths.add(it) }
                    paths.add("/data/data/${context.packageName}")
                    val cmd = paths.joinToString("; ") { "$qt add_sus_path ${RootShell.shQuote(it)} 2>/dev/null || true" }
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
    fun getSusfsFeaturesText(): String {
        val tool = RootShell.findSusfsTool(context) ?: return "libmjsusfs.so tidak ditemukan."
        val r = RootShell.execRoot("${RootShell.shQuote(tool)} features", 5)
        return when {
            r.ok && r.stdout.isNotEmpty() -> r.stdout
            r.stderr.isNotEmpty() -> "Gagal membaca fitur SUSFS: ${r.stderr}"
            else -> "SUSFS tidak merespons (pastikan menggunakan kernel Mockingjay KSU)."
        }
    }

    @JavascriptInterface
    fun setSelinuxStealth(enabled: Boolean): Boolean {
        prefs.edit().putBoolean("selinux_stealth", enabled).apply()
        var ok = false
        if (Natives.loaded) {
            runCatching {
                Natives.setSelinuxHideEnabled(enabled)
                Natives.setAvcSpoofEnabled(enabled)
                ok = true
            }
        }
        val tool = RootShell.findSusfsTool(context)
        if (tool != null) {
            val v = if (enabled) "1" else "0"
            val r = RootShell.execRoot("${RootShell.shQuote(tool)} avc_spoof $v", 5)
            ok = ok || r.ok
        }
        return ok
    }

    @JavascriptInterface
    fun nukeExt4Sysfs(): String {
        val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
        val tool = RootShell.findSusfsTool(context)
        val cmd = buildString {
            append("${RootShell.shQuote(ksud)} kernel nuke-ext4-sysfs /data/adb/modules 2>&1")
            if (tool != null) {
                append("; ${RootShell.shQuote(tool)} hide_mounts 1 2>&1")
            }
        }
        val r = RootShell.execRoot(cmd, 15, globalMnt = true)
        return (r.stdout + if (r.stderr.isNotEmpty()) "\n" + r.stderr else "").trim()
            .ifEmpty { if (r.ok) "Jejak mount Ext4 & SUSFS berhasil dibersihkan." else "Perintah gagal dijalankan." }
    }

    @JavascriptInterface
    fun applyBankingShieldJson(): String {
        val (protectedCount, pathsHidden) = applyBankingShieldShell(context)
        val conflicts = detectConflictsJson()
        return JSONObject()
            .put("ok", true)
            .put("appsProtected", protectedCount)
            .put("pathsHidden", pathsHidden)
            .put("overlayFsConflict", conflicts.optBoolean("overlayFsConflict", false))
            .toString()
    }

    @JavascriptInterface
    fun disableOverlayFsAndEnableNoMountJson(): String {
        val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
        RootShell.execRoot(
            "${RootShell.shQuote(ksud)} module disable meta-overlayfs 2>/dev/null || true; " +
                "touch /data/adb/modules/meta-overlayfs/disable 2>/dev/null || true",
            10,
            globalMnt = true,
        )
        prefs.edit().putBoolean("nomount_sync", true).apply()
        val rules = syncNoMountRules(context)
        return JSONObject()
            .put("ok", true)
            .put("nomountRules", rules)
            .put("message", "OverlayFS MetaModule dinonaktifkan & NoMount disinkronkan ($rules aturan). Reboot agar /proc/mounts bersih total.")
            .toString()
    }

    @JavascriptInterface
    fun setStealthDeveloperMode(hide: Boolean): String {
        val cmd = if (hide) {
            "settings put global adb_enabled 0; settings put global development_settings_enabled 0"
        } else {
            "settings put global development_settings_enabled 1; settings put global adb_enabled 1"
        }
        val r = RootShell.execRoot(cmd, 6)
        return JSONObject()
            .put("ok", r.ok)
            .put("hidden", hide)
            .put("message", if (hide) "USB Debugging & Opsi Pengembang disembunyikan." else "USB Debugging & Opsi Pengembang ditampilkan kembali.")
            .toString()
    }

    @JavascriptInterface
    fun applyDeviceDisguise(preset: String): String {
        prefs.edit().putString("device_disguise", preset).apply()
        return applyDeviceDisguiseShell(context, preset)
    }

    /* --- NoMount v20 VFS Engine --- */
    @JavascriptInterface
    fun getNoMountStatusJson(): String {
        val tool = RootShell.findSusfsTool(context)
        val base = if (tool != null) {
            val r = RootShell.execRoot("${RootShell.shQuote(tool)} nm_status", 8, globalMnt = true)
            runCatching { JSONObject(r.stdout.trim()) }.getOrNull()
        } else null
        val o = base ?: JSONObject()
            .put("active", false)
            .put("version", "")
            .put("rules", 0)
            .put("uids", 0)
        o.put("autoSync", prefs.getBoolean("nomount_sync", false))
        return o.toString()
    }

    @JavascriptInterface
    fun setNoMountSync(enabled: Boolean): String {
        prefs.edit().putBoolean("nomount_sync", enabled).apply()
        val tool = RootShell.findSusfsTool(context)
        if (tool != null) {
            if (enabled) {
                syncNoMountRules(context)
            } else {
                RootShell.execRoot("${RootShell.shQuote(tool)} nm_clear", 10, globalMnt = true)
            }
        }
        return getNoMountStatusJson()
    }

    @JavascriptInterface
    fun clearNoMountRules(): String {
        val tool = RootShell.findSusfsTool(context)
        if (tool != null) {
            RootShell.execRoot("${RootShell.shQuote(tool)} nm_clear", 10, globalMnt = true)
        }
        return getNoMountStatusJson()
    }

    @JavascriptInterface
    fun getNoMountRulesText(): String {
        val tool = RootShell.findSusfsTool(context) ?: return "libmjsusfs.so tidak ditemukan."
        val r = RootShell.execRoot("${RootShell.shQuote(tool)} nm_list", 8, globalMnt = true)
        return r.stdout.ifEmpty { if (r.ok) "Belum ada aturan NoMount aktif." else "Gagal: ${r.stderr}" }
    }

    /* --- Zygisk Controller (Fixed detection for ReZygisk v1.0.0 & Zygisk Next + Offline Embedded Install) --- */
    @JavascriptInterface
    fun getZygiskStatusJson(): String {
        val selfEnv = System.getenv("ZYGISK_ENABLED") == "1"
        val o = JSONObject()
            .put("installed", false)
            .put("provider", "Belum Terpasang")
            .put("moduleId", "")
            .put("version", "")
            .put("enabled", false)
            .put("running", selfEnv)
            .put("hasEmbedded", true)

        val r = RootShell.execRoot(
            "for id in rezygisk zygisksu; do " +
                "d=\"/data/adb/modules/\$id\"; " +
                "[ -d \"\$d\" ] || continue; " +
                "[ -f \"\$d/remove\" ] && continue; " +
                "dis=0; [ -f \"\$d/disable\" ] && dis=1; " +
                "ver=\$(grep '^version=' \"\$d/module.prop\" 2>/dev/null | head -n1 | cut -d= -f2-); " +
                "name=\$(grep '^name=' \"\$d/module.prop\" 2>/dev/null | head -n1 | cut -d= -f2-); " +
                "desc=\$(grep '^description=' \"\$d/module.prop\" 2>/dev/null | head -n1 | cut -d= -f2-); " +
                "echo \"FOUND|\$id|\$dis|\$ver|\$name|\$desc\"; break; " +
                "done; " +
                "pids=\$(pidof zygiskd zygiskd64 zygiskd32 rezygiskd zn-daemon zygisk-ptrace64 zygisk-ptrace32 2>/dev/null || true); " +
                "echo \"PID|\$pids\"; " +
                "rt=0; " +
                "if [ -d /data/adb/rezygisk ] && [ -n \"\$(ls -A /data/adb/rezygisk 2>/dev/null)\" ]; then rt=1; fi; " +
                "if [ -d /data/adb/zygisksu ] && [ -n \"\$(ls -A /data/adb/zygisksu 2>/dev/null)\" ]; then rt=1; fi; " +
                "echo \"RT|\$rt\"; " +
                "map=0; " +
                "zp=\$(pidof zygote64 zygote 2>/dev/null | awk '{print \$1}'); " +
                "if [ -n \"\$zp\" ] && grep -qiE 'zygisk|rezygisk' \"/proc/\$zp/maps\" 2>/dev/null; then map=1; fi; " +
                "echo \"MAP|\$map\"; " +
                "pshit=\$(ps -A -o ARGS 2>/dev/null | grep -E 'zygisk-ptrace|zygiskd|zn-daemon' | grep -v grep | head -n1 || true); " +
                "echo \"PS|\$pshit\"",
            6,
            globalMnt = true,
        )
        if (!r.ok && r.stdout.isEmpty()) return o.toString()

        var isRunning = selfEnv
        for (line in r.stdout.lines()) {
            when {
                line.startsWith("FOUND|") -> {
                    val p = line.split("|", limit = 6)
                    val id = p.getOrNull(1) ?: ""
                    val dis = p.getOrNull(2) == "1"
                    val ver = p.getOrNull(3) ?: ""
                    val name = p.getOrNull(4)?.takeIf { it.isNotEmpty() }
                        ?: if (id == "zygisksu") "Zygisk Next" else "ReZygisk"
                    val desc = p.getOrNull(5) ?: ""
                    if (!dis && (desc.contains("is running", true) || desc.contains("Active", true) || desc.contains("monitor", true))) {
                        isRunning = true
                    }
                    o.put("installed", true)
                    o.put("moduleId", id)
                    o.put("provider", name)
                    o.put("version", ver)
                    o.put("enabled", !dis)
                }
                line.startsWith("PID|") -> if (line.removePrefix("PID|").trim().isNotEmpty()) isRunning = true
                line.startsWith("RT|") -> if (line.removePrefix("RT|").trim() == "1") isRunning = true
                line.startsWith("MAP|") -> if (line.removePrefix("MAP|").trim() == "1") isRunning = true
                line.startsWith("PS|") -> if (line.removePrefix("PS|").trim().isNotEmpty()) isRunning = true
            }
        }
        o.put("running", isRunning && o.optBoolean("enabled", false))
        return o.toString()
    }

    @JavascriptInterface
    fun setZygiskEnabled(enabled: Boolean): Boolean {
        val status = runCatching { JSONObject(getZygiskStatusJson()) }.getOrNull() ?: return false
        val id = status.optString("moduleId", "")
        if (id.isEmpty()) return false
        val safeId = id.replace(Regex("[^a-zA-Z0-9._-]"), "")
        val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
        val action = if (enabled) "enable" else "disable"
        val flagCmd = if (enabled) {
            "rm -f /data/adb/modules/$safeId/disable"
        } else {
            "touch /data/adb/modules/$safeId/disable"
        }
        return RootShell.execRoot(
            "${RootShell.shQuote(ksud)} module $action ${RootShell.shQuote(safeId)} 2>/dev/null || true; $flagCmd",
            10,
            globalMnt = true,
        ).ok
    }

    @JavascriptInterface
    fun installEmbeddedZygisk() {
        ioPool.execute {
            val title = "Pasang ReZygisk Bawaan (Offline)"
            val tmp = File(context.cacheDir, "embedded-rezygisk-${System.currentTimeMillis()}.zip")
            evalConsoleStart(title)
            try {
                evalConsoleLine("[1/3] Mengekstrak paket ReZygisk v1.0.0 dari APK (tanpa internet)...")
                context.assets.open("modules/ReZygisk-v1.0.0-release.zip").use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                evalConsoleLine("[2/3] Memasang via ksud (${tmp.length() / 1024} KB)...")
                val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
                val r = RootShell.execRootStreaming(
                    "${RootShell.shQuote(ksud)} module install ${RootShell.shQuote(tmp.absolutePath)}",
                    90,
                    globalMnt = true,
                    onLine = { evalConsoleLine(it) },
                )
                evalConsoleLine(if (r.ok) "[3/3] Selesai! Reboot perangkat untuk mengaktifkan injeksi Zygisk." else "[3/3] Pemasangan selesai dengan kode ${r.exitCode}.")
                evalConsoleDone(title, r.ok, canReboot = true)
            } catch (t: Throwable) {
                evalConsoleLine("[ERR] ${t.message ?: "Gagal mengekstrak aset ReZygisk"}")
                evalConsoleDone(title, false, canReboot = false)
            } finally {
                tmp.delete()
            }
        }
    }

    /* --- Real SM7125 Quick Charger (qpnp-smb5 + smb1398) & Live Monitor --- */
    @JavascriptInterface
    fun applyFastCharge(jsonStr: String): String {
        return try {
            val j = JSONObject(jsonStr)
            val on = j.optBoolean("on", true)
            val watt = j.optInt("watt", 33).coerceIn(12, 33)
            val limit = j.optInt("limit", 85).coerceIn(70, 100)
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
            applyFastChargeShell(on, watt, limit, thermal, direct)
        } catch (t: Throwable) {
            "ERR:${t.message}"
        }
    }

    @JavascriptInterface
    fun getLiveChargeTelemetryJson(): String {
        val tel = getBatteryTelemetry(useRootSysfs = true)
        return JSONObject()
            .put("batteryTempC", tel.tempC)
            .put("batteryTempFloat", String.format(Locale.US, "%.1f", tel.tempFloat).toDouble())
            .put("chargingWatt", tel.watt)
            .put("chargingWattFloat", String.format(Locale.US, "%.1f", tel.wattFloat).toDouble())
            .put("isCharging", tel.charging)
            .put("batteryPct", tel.pct)
            .put("fccMa", tel.fccMa)
            .put("currMa", tel.currMa)
            .put("battVoltMv", tel.battVoltMv)
            .put("vbusMv", tel.vbusMv)
            .put("realType", tel.realType)
            .put("chargeType", tel.chargeType)
            .put("statusLabel", tel.statusLabel)
            .put("thermalLevel", tel.thermalLevel)
            .put("cycleCount", tel.cycleCount)
            .put("chargingEnabled", tel.chargingEnabled)
            .toString()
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
            val isBank = isBankingApp(app)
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
            item.put("isBank", isBank)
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
        val ok = runCatching { Natives.setAppProfile(profile) }.getOrDefault(false)
        if (ok && uid > 0) {
            val tool = RootShell.findSusfsTool(context)
            if (tool != null) {
                val nmCmd = if (rule == "Sembunyikan Total") "nm_block_uid" else "nm_unblock_uid"
                RootShell.execRoot("${RootShell.shQuote(tool)} $nmCmd $uid", 5, globalMnt = true)
            }
        }
        return ok
    }

    @JavascriptInterface
    fun getTelemetryJson(): String {
        val tel = getBatteryTelemetry(useRootSysfs = false)
        return JSONObject()
            .put("batteryTempC", tel.tempC)
            .put("batteryTempFloat", String.format(Locale.US, "%.1f", tel.tempFloat).toDouble())
            .put("chargingWatt", tel.watt)
            .put("chargingWattFloat", String.format(Locale.US, "%.1f", tel.wattFloat).toDouble())
            .put("isCharging", tel.charging)
            .put("batteryPct", tel.pct)
            .put("fccMa", tel.fccMa)
            .put("currMa", tel.currMa)
            .put("battVoltMv", tel.battVoltMv)
            .put("realType", tel.realType)
            .put("chargingEnabled", tel.chargingEnabled)
            .toString()
    }

    @JavascriptInterface
    fun getModulesJson(): String {
        val arr = JSONArray()
        val r = RootShell.execRoot(
            "for d in /data/adb/modules/*; do " +
                "[ -f \"\$d/module.prop\" ] || continue; " +
                "[ -f \"\$d/remove\" ] && continue; " +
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
    fun uninstallModule(id: String): Boolean {
        val safeId = id.replace(Regex("[^a-zA-Z0-9._-]"), "")
        if (safeId.isEmpty()) return false
        val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
        return RootShell.execRoot(
            "${RootShell.shQuote(ksud)} module uninstall ${RootShell.shQuote(safeId)} || touch /data/adb/modules/$safeId/remove",
            20,
            globalMnt = true,
        ).ok
    }

    @JavascriptInterface
    fun runModuleActionAsync(id: String, title: String) {
        ioPool.execute {
            val safeId = id.replace(Regex("[^a-zA-Z0-9._-]"), "")
            val label = title.ifEmpty { safeId }
            evalConsoleStart("Aksi: $label")
            val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
            val r = RootShell.execRootStreaming(
                "${RootShell.shQuote(ksud)} module action ${RootShell.shQuote(safeId)}",
                90,
                globalMnt = true,
                onLine = { evalConsoleLine(it) },
            )
            if (r.stdout.isEmpty()) {
                evalConsoleLine(if (r.ok) "Aksi modul selesai." else "Modul tidak memiliki skrip action.sh.")
            }
            evalConsoleDone("Aksi: $label", r.ok, canReboot = false)
        }
    }

    @JavascriptInterface
    fun triggerModulePicker() {
        onPickModuleZip()
    }

    fun installModuleZipUri(uri: Uri) {
        ioPool.execute {
            val title = "Pasang ZIP Modul"
            val tmp = File(context.cacheDir, "module-install-${System.currentTimeMillis()}.zip")
            evalConsoleStart(title)
            try {
                evalConsoleLine("Membaca arsip ZIP dari penyimpanan...")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                } ?: throw IllegalStateException("Gagal membaca file ZIP")
                evalConsoleLine("Memasang ${tmp.length() / 1024} KB via ksud...")
                val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
                val r = RootShell.execRootStreaming(
                    "${RootShell.shQuote(ksud)} module install ${RootShell.shQuote(tmp.absolutePath)}",
                    120,
                    globalMnt = true,
                    onLine = { evalConsoleLine(it) },
                )
                evalConsoleDone(title, r.ok, canReboot = r.ok)
            } catch (t: Throwable) {
                evalConsoleLine("[ERR] Gagal: ${t.message}")
                evalConsoleDone(title, false, canReboot = false)
            } finally {
                tmp.delete()
            }
        }
    }

    private fun resolveGithubZipAsset(repo: String): String? {
        if (!repo.matches(Regex("^[a-zA-Z0-9._-]+/[a-zA-Z0-9._-]+$"))) return null
        return try {
            val conn = (URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "SYNTHETICA-ReV/1.2")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val assets = JSONObject(body).optJSONArray("assets") ?: return null
            var fallback: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name", "")
                val dl = a.optString("browser_download_url", "")
                if (name.endsWith(".zip", ignoreCase = true) && dl.startsWith("https://")) {
                    if (!name.contains("debug", ignoreCase = true)) return dl
                    if (fallback == null) fallback = dl
                }
            }
            fallback
        } catch (_: Throwable) {
            null
        }
    }

    @JavascriptInterface
    fun installCatalogModule(hubId: String, repo: String, fallbackUrl: String, title: String) {
        ioPool.execute {
            val tmp = File(context.cacheDir, "hub-${System.currentTimeMillis()}.zip")
            evalConsoleStart(title)
            try {
                onEvalJs("window.onHubProgress && window.onHubProgress(${JSONObject.quote(hubId)}, 8, 'Mencari rilis terbaru...')")
                evalConsoleLine("[1/3] Mencari rilis terbaru dari $repo...")
                val resolved = resolveGithubZipAsset(repo)
                val targetUrl = resolved ?: fallbackUrl
                if (!targetUrl.startsWith("https://")) throw IllegalArgumentException("Tautan unduhan tidak valid")
                evalConsoleLine("URL: $targetUrl")

                val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 60000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "SYNTHETICA-ReV/1.2")
                }
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("HTTP ${conn.responseCode} saat mengunduh")
                }
                val totalLen = conn.contentLengthLong
                var downloaded = 0L
                var lastEmit = 0L
                conn.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(16384)
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            out.write(buf, 0, n)
                            downloaded += n
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 300) {
                                lastEmit = now
                                val pct = if (totalLen > 0) (10 + (downloaded * 75 / totalLen).toInt()).coerceIn(10, 85) else 45
                                onEvalJs("window.onHubProgress && window.onHubProgress(${JSONObject.quote(hubId)}, $pct, 'Mengunduh ${downloaded / 1024} KB...')")
                            }
                        }
                    }
                }
                evalConsoleLine("[2/3] Unduhan selesai (${tmp.length() / 1024} KB). Memverifikasi ZIP...")
                if (tmp.length() < 256) throw IllegalStateException("File unduhan terlalu kecil")
                val magic = ByteArray(4)
                tmp.inputStream().use { it.read(magic) }
                val isZip = magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() && magic[2] == 0x03.toByte() && magic[3] == 0x04.toByte()
                if (!isZip) throw IllegalStateException("File unduhan bukan ZIP modul valid")

                onEvalJs("window.onHubProgress && window.onHubProgress(${JSONObject.quote(hubId)}, 90, 'Memasang via ksud...')")
                evalConsoleLine("[3/3] Memasang via ksud (log langsung)...")
                val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
                val r = RootShell.execRootStreaming(
                    "${RootShell.shQuote(ksud)} module install ${RootShell.shQuote(tmp.absolutePath)}",
                    120,
                    globalMnt = true,
                    onLine = { evalConsoleLine(it) },
                )
                onEvalJs("window.onHubFinished && window.onHubFinished(${JSONObject.quote(hubId)}, ${JSONObject.quote(title)}, ${r.ok})")
                evalConsoleDone(title, r.ok, canReboot = r.ok)
            } catch (t: Throwable) {
                evalConsoleLine("[ERR] ${t.message ?: "kesalahan jaringan"}")
                onEvalJs("window.onHubFinished && window.onHubFinished(${JSONObject.quote(hubId)}, ${JSONObject.quote(title)}, false)")
                evalConsoleDone(title, false, canReboot = false)
            } finally {
                tmp.delete()
            }
        }
    }

    @JavascriptInterface
    fun installModuleFromUrl(urlStr: String) {
        ioPool.execute {
            val title = "Impor Modul HTTPS"
            val tmp = File(context.cacheDir, "module-dl-${System.currentTimeMillis()}.zip")
            evalConsoleStart(title)
            try {
                if (!urlStr.startsWith("https://")) throw IllegalArgumentException("Hanya tautan HTTPS yang diizinkan")
                evalConsoleLine("Mengunduh $urlStr ...")
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 60000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "SYNTHETICA-ReV/1.2")
                }
                if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
                conn.inputStream.use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
                evalConsoleLine("Memasang ${tmp.length() / 1024} KB via ksud...")
                val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
                val r = RootShell.execRootStreaming(
                    "${RootShell.shQuote(ksud)} module install ${RootShell.shQuote(tmp.absolutePath)}",
                    120,
                    globalMnt = true,
                    onLine = { evalConsoleLine(it) },
                )
                evalConsoleDone(title, r.ok, canReboot = r.ok)
            } catch (t: Throwable) {
                evalConsoleLine("[ERR] Gagal: ${t.message ?: ""}")
                evalConsoleDone(title, false, canReboot = false)
            } finally {
                tmp.delete()
            }
        }
    }

    /* --- Fixed Boot Security Check (reads UID 2000 spoofed /proc/cmdline + ro.boot.* props) --- */
    @JavascriptInterface
    fun verifyBootSecurityJson(): String {
        val r = RootShell.execRoot(
            "CMD=\$(su 2000 -c 'cat /proc/cmdline' 2>/dev/null || cat /proc/cmdline 2>/dev/null || true); " +
                "echo \"CMD|\$CMD\"; " +
                "echo \"VBS|\$(getprop ro.boot.verifiedbootstate)\"; " +
                "echo \"FLK|\$(getprop ro.boot.flash.locked)\"; " +
                "echo \"VBM|\$(getprop ro.boot.vbmeta.device_state)\"",
            6,
        )
        var cmdline = ""
        var vbs = ""
        var flk = ""
        var vbm = ""
        for (ln in r.stdout.lines()) {
            when {
                ln.startsWith("CMD|") -> cmdline = ln.removePrefix("CMD|")
                ln.startsWith("VBS|") -> vbs = ln.removePrefix("VBS|").trim()
                ln.startsWith("FLK|") -> flk = ln.removePrefix("FLK|").trim()
                ln.startsWith("VBM|") -> vbm = ln.removePrefix("VBM|").trim()
            }
        }
        // Self-heal ro.boot.* props if still showing unlocked
        if (vbs != "green" || flk != "1" || vbm != "locked") {
            ensureBootLockedPropsShell(context)
            val r2 = RootShell.execRoot(
                "echo \"VBS|\$(getprop ro.boot.verifiedbootstate)\"; " +
                    "echo \"FLK|\$(getprop ro.boot.flash.locked)\"; " +
                    "echo \"VBM|\$(getprop ro.boot.vbmeta.device_state)\"",
                5,
            )
            for (ln in r2.stdout.lines()) {
                when {
                    ln.startsWith("VBS|") -> vbs = ln.removePrefix("VBS|").trim()
                    ln.startsWith("FLK|") -> flk = ln.removePrefix("FLK|").trim()
                    ln.startsWith("VBM|") -> vbm = ln.removePrefix("VBM|").trim()
                }
            }
        }

        val greenCmd = cmdline.contains("androidboot.verifiedbootstate=green")
        val lockedCmd = cmdline.contains("androidboot.flash.locked=1")
        val vbmetaCmd = cmdline.contains("androidboot.vbmeta.device_state=locked")
        val green = greenCmd || vbs == "green"
        val locked = lockedCmd || flk == "1"
        val vbmeta = vbmetaCmd || vbm == "locked"
        return JSONObject()
            .put("verifiedGreen", green)
            .put("flashLocked", locked)
            .put("vbmetaLocked", vbmeta)
            .put("cmdlineOk", greenCmd && lockedCmd && vbmetaCmd)
            .put("propVbs", vbs)
            .put("propFlk", flk)
            .put("propVbm", vbm)
            .toString()
    }

    /* --- System Power / Reboot Shortcuts --- */
    @JavascriptInterface
    fun systemPowerAction(mode: String): String {
        val cmd = when (mode) {
            "reboot" -> "sync; svc power reboot || /system/bin/reboot"
            "soft_reboot" -> "sync; setprop ctl.restart zygote || killall zygote64 zygote"
            "recovery" -> "sync; svc power reboot recovery || /system/bin/reboot recovery"
            "bootloader" -> "sync; svc power reboot bootloader || /system/bin/reboot bootloader"
            "shutdown" -> "sync; svc power shutdown || /system/bin/reboot -p"
            else -> return JSONObject().put("ok", false).put("error", "unknown_mode").toString()
        }
        val r = RootShell.execRoot(cmd, 8)
        return JSONObject().put("ok", r.ok).put("mode", mode).toString()
    }

    /* --- Network: Systemless Hosts (AdAway Compatible), Private DNS, & VPN Stealth --- */
    @JavascriptInterface
    fun getNetworkPrivacyJson(): String {
        val o = JSONObject()
        val dnsMode = readProp("private_dns_mode").ifEmpty {
            RootShell.execUnprivileged("settings get global private_dns_mode").stdout.trim()
        }
        val dnsHost = RootShell.execUnprivileged("settings get global private_dns_specifier").stdout.trim()
        o.put("dnsMode", if (dnsMode == "null") "opportunistic" else dnsMode)
        o.put("dnsHost", if (dnsHost == "null") "" else dnsHost)

        val adawayInstalled = runCatching {
            context.packageManager.getPackageInfo("org.adaway", 0)
            true
        }.getOrDefault(false)
        o.put("adawayInstalled", adawayInstalled)

        val hostsCheck = RootShell.execRoot(
            "d=/data/adb/modules/mockingjay-hosts; " +
                "en=0; cnt=0; " +
                "if [ -f \"\$d/system/etc/hosts\" ] && [ ! -f \"\$d/disable\" ]; then " +
                "en=1; cnt=\$(grep -c '^0\\.0\\.0\\.0 ' \"\$d/system/etc/hosts\" 2>/dev/null || echo 0); " +
                "fi; " +
                "bh=0; [ -d /data/adb/modules/bindhosts ] && [ ! -f /data/adb/modules/bindhosts/disable ] && bh=1; " +
                "echo \"HOSTS|\$en|\$cnt|\$bh\"",
            8,
            globalMnt = true,
        )
        var hostsOn = false
        var hostsCount = 0
        var bindhostsActive = false
        for (line in hostsCheck.stdout.lines()) {
            if (line.startsWith("HOSTS|")) {
                val p = line.split("|")
                hostsOn = p.getOrNull(1) == "1"
                hostsCount = p.getOrNull(2)?.toIntOrNull() ?: 0
                bindhostsActive = p.getOrNull(3) == "1"
            }
        }
        o.put("hostsEnabled", hostsOn)
        o.put("hostsCount", hostsCount)
        o.put("bindhostsActive", bindhostsActive)

        val vpnRegex = Regex("^(tun|wg|ppp|utun|tailscale)[0-9]*$")
        val activeVpns = runCatching {
            File("/sys/class/net").list()?.filter { vpnRegex.matches(it) }?.sorted() ?: emptyList()
        }.getOrDefault(emptyList())
        o.put("vpnIfaces", JSONArray(activeVpns))
        o.put("vpnActive", activeVpns.isNotEmpty())
        o.put("vpnStealth", prefs.getBoolean("vpn_stealth", false))
        return o.toString()
    }

    @JavascriptInterface
    fun toggleSystemlessHosts(enabled: Boolean) {
        ioPool.execute {
            val tool = RootShell.findSusfsTool(context)
            val modDir = "/data/adb/modules/mockingjay-hosts"
            if (!enabled) {
                val cmd = buildString {
                    if (tool != null) append("${RootShell.shQuote(tool)} nm_del /system/etc/hosts 2>/dev/null || true; ")
                    append("mkdir -p $modDir && touch $modDir/disable")
                }
                val r = RootShell.execRoot(cmd, 15, globalMnt = true)
                onEvalJs("window.onHostsResult && window.onHostsResult(${r.ok}, 0, ${JSONObject.quote(if (r.ok) "Blokir iklan systemless hosts dimatikan." else "Gagal: ${r.stderr}")})")
                return@execute
            }

            val tmp = File(context.cacheDir, "mj-hosts-${System.currentTimeMillis()}.txt")
            try {
                val conn = (URL("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 45000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "SYNTHETICA-ReV/1.2")
                }
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("HTTP ${conn.responseCode} saat mengunduh daftar hosts")
                }
                var count = 0
                conn.inputStream.bufferedReader().use { reader ->
                    tmp.bufferedWriter().use { writer ->
                        reader.lineSequence().forEach { line ->
                            writer.write(line)
                            writer.newLine()
                            if (line.startsWith("0.0.0.0 ") && !line.startsWith("0.0.0.0 0.0.0.0")) {
                                count++
                            }
                        }
                    }
                }
                if (count < 100) throw IllegalStateException("Daftar hosts tidak valid ($count domain)")

                val cmd = buildString {
                    append("mkdir -p $modDir/system/etc && ")
                    append("cat > $modDir/module.prop <<'EOF'\n")
                    append("id=mockingjay-hosts\n")
                    append("name=Mockingjay Systemless Hosts (AdAway Compatible)\n")
                    append("version=v1.2\n")
                    append("versionCode=12\n")
                    append("author=SYNTHETICA ReV\n")
                    append("description=Pemblokir iklan systemless hosts (StevenBlack) dengan injeksi instan NoMount.\n")
                    append("EOF\n")
                    append("cp -f ${RootShell.shQuote(tmp.absolutePath)} $modDir/system/etc/hosts && ")
                    append("chmod 0644 $modDir/system/etc/hosts && ")
                    append("rm -f $modDir/disable")
                    if (tool != null) {
                        append(" && (${RootShell.shQuote(tool)} nm_inject /system/etc/hosts $modDir/system/etc/hosts || true)")
                    }
                }
                val r = RootShell.execRoot(cmd, 30, globalMnt = true)
                val msg = if (r.ok) {
                    "Systemless hosts aktif ($count domain diblokir, kompatibel AdAway & NoMount)."
                } else {
                    "Gagal memasang hosts: ${r.stderr}"
                }
                onEvalJs("window.onHostsResult && window.onHostsResult(${r.ok}, $count, ${JSONObject.quote(msg)})")
            } catch (t: Throwable) {
                onEvalJs("window.onHostsResult && window.onHostsResult(false, 0, ${JSONObject.quote("Gagal mengunduh hosts: ${t.message}")})")
            } finally {
                tmp.delete()
            }
        }
    }

    @JavascriptInterface
    fun openOrDownloadAdAway(): String {
        val launch = context.packageManager.getLaunchIntentForPackage("org.adaway")
        return if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(launch) }
            "LAUNCHED"
        } else {
            openExternalUrl("https://github.com/AdAway/AdAway/releases/latest")
            "OPENED_DOWNLOAD"
        }
    }

    @JavascriptInterface
    fun setVpnStealth(enabled: Boolean): String {
        prefs.edit().putBoolean("vpn_stealth", enabled).apply()
        val tool = RootShell.findSusfsTool(context) ?: return "ERR:tool_missing"
        if (!enabled) return "OK:off"
        val qt = RootShell.shQuote(tool)
        val cmd = listOf("/sys/class/net/tun0", "/sys/class/net/wg0", "/sys/class/net/ppp0", "/sys/class/net/utun0")
            .joinToString("; ") { "$qt add_sus_path ${RootShell.shQuote(it)} 2>/dev/null || true" }
        val r = RootShell.execRoot(cmd, 8)
        return if (r.ok) "OK:on" else "ERR:${r.stderr}"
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
        const val SPOOF_515_RELEASE = "5.15.207-mockingjay-1.2"
        const val SPOOF_515_VERSION = "#1 SMP PREEMPT Wed Dec 30 00:00:00 UTC 2026"

        private val BANKING_EXACT_OR_PREFIX = listOf(
            "com.bca", "id.co.bcadigital", "id.bmri.livin", "id.co.bankmandiri",
            "id.co.bri.brimo", "id.co.bri", "id.bni", "src.com.bni", "id.co.bni",
            "id.co.seabank", "com.jago", "com.btpn.dc", "id.co.cimbniaga",
            "id.co.bankbsi", "id.bsi", "net.bankbsi", "com.permata",
            "id.co.bankdanamon", "com.danamon", "id.co.maybank", "com.btn",
            "id.allobank", "com.neobank", "id.co.superbank", "com.linebank",
            "id.dana", "ovo.id", "com.gojek", "com.shopeepay", "com.shopee.id",
            "com.telkom.mwallet", "com.kredivo", "io.silvrr", "com.akulaku",
            "com.grabtaxi", "com.tokopedia", "com.google.android.apps.walletnfcrel",
            "com.paypal", "com.revolut", "com.wise", "com.binance",
        )

        fun isBankingApp(app: ApplicationInfo): Boolean {
            val pkg = app.packageName.lowercase(Locale.ROOT)
            if (BANKING_EXACT_OR_PREFIX.any { pkg == it || pkg.startsWith("$it.") || pkg.startsWith(it) }) {
                return true
            }
            return pkg.contains("mbanking") || pkg.contains("ewallet") || pkg.contains("bank")
        }

        fun ensureBootLockedPropsShell(context: Context) {
            val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
            val qk = RootShell.shQuote(ksud)
            RootShell.execRoot(
                "$qk resetprop -n ro.boot.verifiedbootstate green 2>/dev/null || true; " +
                    "$qk resetprop -n ro.boot.flash.locked 1 2>/dev/null || true; " +
                    "$qk resetprop -n ro.boot.vbmeta.device_state locked 2>/dev/null || true; " +
                    "$qk resetprop -n ro.boot.veritymode enforcing 2>/dev/null || true; " +
                    "$qk resetprop -n ro.boot.warranty_bit 0 2>/dev/null || true; " +
                    "$qk resetprop -n ro.build.tags release-keys 2>/dev/null || true; " +
                    "$qk resetprop -n ro.build.type user 2>/dev/null || true; " +
                    "$qk resetprop -n ro.debuggable 0 2>/dev/null || true; " +
                    "$qk resetprop -n ro.secure 1 2>/dev/null || true",
                8,
            )
        }

        fun applyBankingShieldShell(context: Context): Pair<Int, Int> {
            val tool = RootShell.findSusfsTool(context)
            var protectedApps = 0
            var hiddenPaths = 0

            if (Natives.loaded) {
                runCatching {
                    Natives.setDefaultUmountModules(true)
                    Natives.setKernelUmountEnabled(true)
                    Natives.setAvcSpoofEnabled(true)
                }
                val pm = context.packageManager
                val pkgs = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    .filter { it.packageName != context.packageName && (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                val nmCmds = mutableListOf<String>()
                for (app in pkgs) {
                    if (isBankingApp(app)) {
                        val prof = Natives.Profile(
                            name = app.packageName,
                            currentUid = app.uid,
                            allowSu = false,
                            nonRootUseDefault = false,
                            umountModules = true,
                        )
                        if (runCatching { Natives.setAppProfile(prof) }.getOrDefault(false)) {
                            protectedApps++
                            if (tool != null) {
                                nmCmds.add("${RootShell.shQuote(tool)} nm_block_uid ${app.uid} >/dev/null 2>&1 || true")
                            }
                        }
                    }
                }
                if (nmCmds.isNotEmpty()) {
                    RootShell.execRoot(nmCmds.joinToString("; "), 15, globalMnt = true)
                }
            }

            if (tool != null) {
                val qt = RootShell.shQuote(tool)
                val paths = mutableListOf(
                    "/data/adb", "/data/adb/ksu", "/data/adb/modules", "/data/adb/rezygisk",
                    "/data/local/tmp/susfs", "/system/bin/su", "/vendor/bin/su",
                    "/sdcard/TWRP", "/sdcard/Fox", "/sdcard/OrangeFox",
                    "/sdcard/Mockingjay", "/sdcard/Mockingjay-logs",
                    "/system/addon.d", "/system/bin/install-recovery.sh",
                    "/vendor/bin/install-recovery.sh",
                )
                File(context.applicationInfo.sourceDir).parentFile?.absolutePath?.let { paths.add(it) }
                paths.add("/data/data/${context.packageName}")
                val cmd = buildString {
                    append("$qt hide_mounts 1 2>/dev/null || true; ")
                    append("$qt avc_spoof 1 2>/dev/null || true; ")
                    append("$qt priority_filter 1 2>/dev/null || true; ")
                    for (p in paths) {
                        append("$qt add_sus_path ${RootShell.shQuote(p)} 2>/dev/null || true; ")
                    }
                }
                RootShell.execRoot(cmd, 12)
                hiddenPaths = paths.size
            }
            return Pair(protectedApps, hiddenPaths)
        }

        fun applyFastChargeShell(on: Boolean, watt: Int, limit: Int, thermal: Boolean, direct: Boolean): String {
            // Honest SM7125 (qpnp-smb5 + smb1398) charging ceiling: 33W / 6000mA FCC
            val fccUa = when {
                !on -> 2000000
                watt <= 12 -> 2000000
                watt <= 18 -> 3200000
                watt <= 27 -> 4800000
                else -> 6000000
            }
            val usbMaxUa = when {
                !on -> 1500000
                watt <= 12 -> 1500000
                watt <= 18 -> 2000000
                else -> 3000000
            }
            val fcMode = if (on && watt >= 18) "1" else "0"
            val chgEn = if (direct) "0" else "1"
            val stepEn = if (on && watt >= 27) "0" else "1"
            val needDaemon = !direct && (limit < 100 || thermal || (on && watt >= 27))
            val resumePct = (limit - 3).coerceAtLeast(60)
            val dir = "/data/adb/mockingjay"
            val pidFile = "$dir/charge-guard.pid"
            val scriptFile = "$dir/charge-guard.sh"

            val daemonBlock = if (needDaemon) {
                "mkdir -p $dir && cat > $scriptFile <<'MJEOF'\n" +
                    "#!/system/bin/sh\n" +
                    "LIMIT=$limit\n" +
                    "RESUME=$resumePct\n" +
                    "THERMAL=${if (thermal) 1 else 0}\n" +
                    "TARGET_FCC=$fccUa\n" +
                    "TARGET_USB=$usbMaxUa\n" +
                    "STOPPED=0\n" +
                    "while true; do\n" +
                    "  CAP=\$(cat /sys/class/power_supply/battery/capacity 2>/dev/null || echo 50)\n" +
                    "  TEMP=\$(cat /sys/class/power_supply/battery/temp 2>/dev/null || echo 350)\n" +
                    "  if [ \"\$LIMIT\" -lt 100 ]; then\n" +
                    "    if [ \"\$CAP\" -ge \"\$LIMIT\" ] && [ \"\$STOPPED\" -eq 0 ]; then\n" +
                    "      echo 0 > /sys/class/power_supply/battery/charging_enabled 2>/dev/null || true\n" +
                    "      STOPPED=1\n" +
                    "    elif [ \"\$CAP\" -le \"\$RESUME\" ] && [ \"\$STOPPED\" -eq 1 ]; then\n" +
                    "      echo 1 > /sys/class/power_supply/battery/charging_enabled 2>/dev/null || true\n" +
                    "      STOPPED=0\n" +
                    "    fi\n" +
                    "  fi\n" +
                    "  if [ \"\$STOPPED\" -eq 0 ]; then\n" +
                    "    if [ \"\$THERMAL\" -eq 1 ] && [ \"\$TEMP\" -ge 430 ]; then\n" +
                    "      chmod 0644 /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true\n" +
                    "      echo 6 > /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true\n" +
                    "      FCC=1800000\n" +
                    "    elif [ \"\$THERMAL\" -eq 1 ] && [ \"\$TEMP\" -ge 405 ]; then\n" +
                    "      chmod 0644 /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true\n" +
                    "      echo 2 > /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true\n" +
                    "      FCC=3000000\n" +
                    "    elif [ \"\$TEMP\" -lt 395 ]; then\n" +
                    "      chmod 0644 /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true\n" +
                    "      echo 0 > /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true\n" +
                    "      chmod 0444 /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true\n" +
                    "      FCC=\$TARGET_FCC\n" +
                    "    else\n" +
                    "      FCC=''\n" +
                    "    fi\n" +
                    "    if [ -n \"\$FCC\" ]; then\n" +
                    "      echo 0 > /sys/class/power_supply/battery/parallel_disable 2>/dev/null || true\n" +
                    "      echo \$FCC > /sys/class/power_supply/main/force_main_fcc 2>/dev/null || true\n" +
                    "      echo \$FCC > /sys/class/power_supply/battery/constant_charge_current_max 2>/dev/null || true\n" +
                    "      echo \$TARGET_USB > /sys/class/power_supply/usb/current_max 2>/dev/null || true\n" +
                    "    fi\n" +
                    "  fi\n" +
                    "  sleep 10\n" +
                    "done\n" +
                    "MJEOF\n" +
                    "chmod 0755 $scriptFile && nohup sh $scriptFile </dev/null >/dev/null 2>&1 & echo \$! > $pidFile"
            } else {
                "chmod 0644 /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true; rm -f $scriptFile"
            }

            val cmd = "if [ -f $pidFile ]; then kill \$(cat $pidFile) 2>/dev/null || true; rm -f $pidFile; fi; " +
                "echo 0 > /sys/class/power_supply/battery/input_suspend 2>/dev/null || true; " +
                "echo $chgEn > /sys/class/power_supply/battery/charging_enabled 2>/dev/null || true; " +
                "echo 0 > /sys/class/power_supply/battery/parallel_disable 2>/dev/null || true; " +
                "echo $stepEn > /sys/class/power_supply/battery/step_charging_enabled 2>/dev/null || true; " +
                "chmod 0644 /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true; " +
                "echo 0 > /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true; " +
                (if (on && watt >= 18) "chmod 0444 /sys/class/power_supply/battery/system_temp_level 2>/dev/null || true; " else "") +
                "echo $fcMode > /sys/class/power_supply/usb/fastcharge_mode 2>/dev/null || true; " +
                "echo $usbMaxUa > /sys/class/power_supply/usb/current_max 2>/dev/null || true; " +
                "echo $fccUa > /sys/class/power_supply/main/force_main_fcc 2>/dev/null || true; " +
                "chmod 0644 /sys/class/power_supply/battery/constant_charge_current_max 2>/dev/null || true; " +
                "echo $fccUa > /sys/class/power_supply/battery/constant_charge_current_max 2>/dev/null || true; " +
                "$daemonBlock; " +
                "cat /sys/class/power_supply/battery/constant_charge_current_max 2>/dev/null || echo $fccUa"
            val r = RootShell.execRoot(cmd, 12)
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

        fun applyDeviceDisguiseShell(context: Context, preset: String): String {
            val ksud = RootShell.findKsud(context) ?: "/data/adb/ksud"
            val qk = RootShell.shQuote(ksud)
            val origFile = "/data/adb/mockingjay/orig_props.sh"
            val saveOrig = "mkdir -p /data/adb/mockingjay; " +
                "if [ ! -f $origFile ]; then " +
                "printf 'ORIG_MODEL=%s\\nORIG_BRAND=%s\\nORIG_MFR=%s\\n' " +
                "\"\$(getprop ro.product.model)\" \"\$(getprop ro.product.brand)\" \"\$(getprop ro.product.manufacturer)\" > $origFile; " +
                "fi; "

            val triple = when (preset) {
                "Redmi Note 9 Pro (joyeuse)" -> Triple("Redmi Note 9 Pro", "Redmi", "Xiaomi")
                "Pixel 9 Pro" -> Triple("Pixel 9 Pro", "google", "Google")
                "Galaxy S25" -> Triple("SM-S931B", "samsung", "samsung")
                "Xiaomi 15" -> Triple("24129PN74G", "Xiaomi", "Xiaomi")
                else -> null
            }
            val partitions = listOf("", "system.", "vendor.", "product.", "system_ext.", "odm.")
            val cmd = if (triple == null) {
                buildString {
                    append("$saveOrig. $origFile 2>/dev/null || true; ")
                    for (p in partitions) {
                        append("[ -n \"\${ORIG_MODEL:-}\" ] && $qk resetprop -n ro.product.${p}model \"\$ORIG_MODEL\" 2>/dev/null || true; ")
                        append("[ -n \"\${ORIG_BRAND:-}\" ] && $qk resetprop -n ro.product.${p}brand \"\$ORIG_BRAND\" 2>/dev/null || true; ")
                        append("[ -n \"\${ORIG_MFR:-}\" ] && $qk resetprop -n ro.product.${p}manufacturer \"\$ORIG_MFR\" 2>/dev/null || true; ")
                    }
                    append("getprop ro.product.model")
                }
            } else {
                buildString {
                    append(saveOrig)
                    for (p in partitions) {
                        append("$qk resetprop -n ro.product.${p}model ${RootShell.shQuote(triple.first)} 2>/dev/null || true; ")
                        append("$qk resetprop -n ro.product.${p}brand ${RootShell.shQuote(triple.second)} 2>/dev/null || true; ")
                        append("$qk resetprop -n ro.product.${p}manufacturer ${RootShell.shQuote(triple.third)} 2>/dev/null || true; ")
                    }
                    append("$qk resetprop -n ro.build.type user 2>/dev/null || true; ")
                    append("$qk resetprop -n ro.build.tags release-keys 2>/dev/null || true; ")
                    append("getprop ro.product.model")
                }
            }
            val r = RootShell.execRoot(cmd, 12)
            return if (r.ok && r.stdout.isNotEmpty()) "OK:${r.stdout.lines().last().trim()}" else "ERR:${r.stderr}"
        }

        fun syncNoMountRules(context: Context): Int {
            val tool = RootShell.findSusfsTool(context) ?: return 0
            val qt = RootShell.shQuote(tool)
            val cmd = "TOOL=$qt; " +
                "\$TOOL nm_clear >/dev/null 2>&1 || true; " +
                "CNT=0; " +
                "for mod in /data/adb/modules/*; do " +
                "[ -d \"\$mod\" ] || continue; " +
                "[ -f \"\$mod/disable\" ] && continue; " +
                "[ -f \"\$mod/remove\" ] && continue; " +
                "for part in system vendor product system_ext; do " +
                "[ -d \"\$mod/\$part\" ] || continue; " +
                "for f in \$(find \"\$mod/\$part\" -type f 2>/dev/null | head -n 500); do " +
                "[ \"\$CNT\" -ge 500 ] && break 3; " +
                "base=\$(basename \"\$f\"); " +
                "case \"\$base\" in module.prop|disable|*.sh) continue ;; esac; " +
                "vp=\"/\${f#\$mod/}\"; " +
                "\$TOOL nm_inject \"\$vp\" \"\$f\" >/dev/null 2>&1 && CNT=\$((CNT + 1)); " +
                "done; done; done; " +
                "echo \$CNT"
            val r = RootShell.execRoot(cmd, 30, globalMnt = true)
            val injected = r.stdout.lines().lastOrNull()?.trim()?.toIntOrNull() ?: 0

            if (Natives.loaded) {
                val pm = context.packageManager
                val pkgs = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    .filter { it.packageName != context.packageName && (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                val blockCmds = mutableListOf<String>()
                for (app in pkgs) {
                    val prof = runCatching { Natives.getAppProfile(app.packageName, app.uid) }.getOrNull()
                    if (prof != null && !prof.allowSu && prof.umountModules) {
                        blockCmds.add("$qt nm_block_uid ${app.uid} >/dev/null 2>&1 || true")
                    }
                }
                if (blockCmds.isNotEmpty()) {
                    RootShell.execRoot(blockCmds.joinToString("; "), 15, globalMnt = true)
                }
            }
            return injected
        }
    }
}
