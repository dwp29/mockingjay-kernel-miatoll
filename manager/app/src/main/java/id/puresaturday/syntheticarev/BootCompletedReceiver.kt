package id.puresaturday.syntheticarev

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rifsxd.ksunext.Natives

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return
        RootShell.init(context)
        val prefs = context.getSharedPreferences(MockingjayJsBridge.PREFS_NAME, Context.MODE_PRIVATE)
        Thread {
            val susfsTool = RootShell.findSusfsTool(context)
            if (susfsTool != null) {
                val qt = RootShell.shQuote(susfsTool)
                if (prefs.getBoolean("susfs_stealth", true)) {
                    RootShell.execRoot("$qt hide_mounts 1; $qt avc_spoof 1; $qt priority_filter 1")
                }
                if (prefs.getBoolean("spoof_uname_515", false)) {
                    RootShell.execRoot(
                        "$qt set_uname ${RootShell.shQuote(MockingjayJsBridge.SPOOF_515_RELEASE)} ${RootShell.shQuote(MockingjayJsBridge.SPOOF_515_VERSION)}"
                    )
                }
                if (prefs.getBoolean("vpn_stealth", false)) {
                    val cmd = listOf("/sys/class/net/tun0", "/sys/class/net/wg0", "/sys/class/net/ppp0", "/sys/class/net/utun0")
                        .joinToString("; ") { "$qt add_sus_path ${RootShell.shQuote(it)} 2>/dev/null || true" }
                    RootShell.execRoot(cmd, 8)
                }
                if (prefs.getBoolean("nomount_sync", false)) {
                    MockingjayJsBridge.syncNoMountRules(context)
                }
            }

            // Auto-hide root/recovery/Manager paths and apply banking shield on boot
            if (prefs.getBoolean("auto_bank_shield", true)) {
                MockingjayJsBridge.applyBankingShieldShell(context)
            }

            // Always ensure ro.boot.* props match locked green state
            MockingjayJsBridge.ensureBootLockedPropsShell(context)

            if (prefs.getBoolean("strict_su_hide", false) && Natives.loaded) {
                runCatching { Natives.setSuEnabled(false) }
            }

            if (prefs.getBoolean("selinux_stealth", false) && Natives.loaded) {
                runCatching {
                    Natives.setSelinuxHideEnabled(true)
                    Natives.setAvcSpoofEnabled(true)
                }
            }

            val disguise = prefs.getString("device_disguise", "Asli ROM") ?: "Asli ROM"
            if (disguise != "Asli ROM" && disguise != "Asli (miatoll)") {
                MockingjayJsBridge.applyDeviceDisguiseShell(context, disguise)
            }

            val perf = prefs.getString("perf_profile", "Seimbang") ?: "Seimbang"
            MockingjayJsBridge.applyPerfProfileShell(perf)

            if (!prefs.getBoolean("qc_reset_reboot", true)) {
                val on = prefs.getBoolean("qc_on", true)
                val watt = prefs.getInt("qc_watt", 33).coerceIn(12, 33)
                val limit = prefs.getInt("qc_limit", 85).coerceIn(70, 100)
                val thermal = prefs.getBoolean("qc_thermal", true)
                val direct = prefs.getBoolean("qc_direct", false)
                MockingjayJsBridge.applyFastChargeShell(on, watt, limit, thermal, direct)
            }
        }.start()
    }
}
