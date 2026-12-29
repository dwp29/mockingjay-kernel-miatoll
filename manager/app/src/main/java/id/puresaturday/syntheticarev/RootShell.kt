package id.puresaturday.syntheticarev

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

object RootShell {
    data class Result(val exitCode: Int, val stdout: String, val stderr: String) {
        val ok: Boolean get() = exitCode == 0
    }

    @Volatile
    private var nativeLibDir: String? = null

    fun init(context: Context) {
        nativeLibDir = context.applicationInfo.nativeLibraryDir
    }

    fun findKsud(context: Context? = null): String? {
        val dir = context?.applicationInfo?.nativeLibraryDir ?: nativeLibDir
        if (dir != null) {
            val native = File(dir, "libksud.so")
            if (native.isFile && native.canExecute()) return native.absolutePath
        }
        val dataAdb = File("/data/adb/ksud")
        if (dataAdb.exists()) return dataAdb.absolutePath
        return null
    }

    fun findSusfsTool(context: Context? = null): String? {
        val dir = context?.applicationInfo?.nativeLibraryDir ?: nativeLibDir
        if (dir != null) {
            val native = File(dir, "libmjsusfs.so")
            if (native.isFile) return native.absolutePath
        }
        return null
    }

    private fun runProcess(
        argv: List<String>,
        stdinPayload: String?,
        timeoutSec: Long,
    ): Result {
        val proc = ProcessBuilder(argv)
            .redirectErrorStream(false)
            .start()
        if (stdinPayload != null) {
            try {
                proc.outputStream.use { out ->
                    out.write(stdinPayload.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            } catch (_: Throwable) {
                // process exited early before consuming stdin
            }
        }
        val outBuf = StringBuilder()
        val errBuf = StringBuilder()
        val tOut = Thread {
            proc.inputStream.bufferedReader().use { r ->
                var line: String?
                while (r.readLine().also { line = it } != null && outBuf.length < 65536) {
                    outBuf.append(line).append('\n')
                }
            }
        }
        val tErr = Thread {
            proc.errorStream.bufferedReader().use { r ->
                var line: String?
                while (r.readLine().also { line = it } != null && errBuf.length < 16384) {
                    errBuf.append(line).append('\n')
                }
            }
        }
        tOut.start()
        tErr.start()
        val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            return Result(-124, outBuf.toString().trim(), "timeout")
        }
        tOut.join(2000)
        tErr.join(2000)
        return Result(proc.exitValue(), outBuf.toString().trim(), errBuf.toString().trim())
    }

    fun execRoot(command: String, timeoutSec: Long = 20L, globalMnt: Boolean = false): Result {
        // 1. Primary channel: bundled libksud.so debug su [--global-mnt] via stdin.
        // Matches kernel's ksu_install_manager_exec_fd(".../libksud.so") and keeps working
        // even when su_compat is disabled for third-party apps.
        val ksudPath = nativeLibDir?.let { File(it, "libksud.so") }?.takeIf { it.isFile }?.absolutePath
        if (ksudPath != null) {
            val argv = mutableListOf(ksudPath, "debug", "su")
            if (globalMnt) argv.add("--global-mnt")
            try {
                val res = runProcess(argv, "$command\nexit\n", timeoutSec)
                val errLower = res.stderr.lowercase()
                val ksudFailedToElevate =
                    res.exitCode == 126 ||
                    res.exitCode == 127 ||
                    errLower.contains("unrecognized") ||
                    errLower.contains("permission denied") ||
                    errLower.contains("operation not permitted") ||
                    errLower.contains("not allowed") ||
                    errLower.contains("ksu_driver") ||
                    (res.exitCode != 0 && res.stdout.isEmpty() && errLower.contains("error:"))
                if (!ksudFailedToElevate) {
                    return res
                }
            } catch (_: Throwable) {
                // fall through to su candidates
            }
        }

        // 2. Fallback channel: standard su binaries
        val suCandidates = listOfNotNull(
            if (globalMnt) listOf("su", "--mount-master", "-c", command) else null,
            listOf("su", "-c", command),
            listOf("/system/bin/su", "-c", command),
            listOf("/data/adb/ksu/bin/su", "-c", command),
        )
        for (argv in suCandidates) {
            try {
                val res = runProcess(argv, null, timeoutSec)
                if (res.exitCode != 127) {
                    return res
                }
            } catch (_: Throwable) {
                // try next candidate
            }
        }
        return Result(-1, "", "Root shell unavailable")
    }

    fun execUnprivileged(command: String, timeoutSec: Long = 5L): Result {
        return try {
            runProcess(listOf("/system/bin/sh", "-c", command), null, timeoutSec)
        } catch (t: Throwable) {
            Result(-1, "", t.message ?: "exec failed")
        }
    }

    fun shQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
}
