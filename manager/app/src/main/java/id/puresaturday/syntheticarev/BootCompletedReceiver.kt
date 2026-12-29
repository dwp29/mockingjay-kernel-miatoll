package id.puresaturday.syntheticarev

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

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
            }
            val perf = prefs.getString("perf_profile", "Seimbang") ?: "Seimbang"
            MockingjayJsBridge.applyPerfProfileShell(perf)

            if (!prefs.getBoolean("qc_reset_reboot", true)) {
                val watt = prefs.getInt("qc_watt", 33)
                val direct = prefs.getBoolean("qc_direct", false)
                val on = prefs.getBoolean("qc_on", true)
                MockingjayJsBridge.applyFastChargeShell(on, watt, direct)
            }
        }.start()
    }
}
