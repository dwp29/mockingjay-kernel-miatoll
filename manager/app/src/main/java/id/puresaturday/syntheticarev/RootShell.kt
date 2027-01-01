package id.puresaturday.syntheticarev

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object RootShell {
    data class Result(val exitCode: Int, val stdout: String, val stderr: String) {
        val ok: Boolean get() = exitCode == 0
    }

    @Volatile
    private var nativeLibDir: String? = null

    private val warmLock = Any()
    private var warmProc: Process? = null
    private var warmIn: BufferedWriter? = null
    private var warmOut: BufferedReader? = null
    private var warmFailed = AtomicBoolean(false)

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

    private fun closeWarmLocked() {
        runCatching { warmIn?.close() }
        runCatching { warmOut?.close() }
        runCatching { warmProc?.destroyForcibly() }
        warmIn = null
        warmOut = null
        warmProc = null
    }

    fun closeWarmSession() {
        synchronized(warmLock) { closeWarmLocked() }
    }

    private fun ensureWarmLocked(): Boolean {
        val cur = warmProc
        if (cur != null && cur.isAlive && warmIn != null && warmOut != null) {
            return true
        }
        closeWarmLocked()
        val ksudPath = nativeLibDir?.let { File(it, "libksud.so") }?.takeIf { it.isFile }?.absolutePath
            ?: return false
        return try {
            val p = ProcessBuilder(listOf(ksudPath, "debug", "su", "--global-mnt"))
                .redirectErrorStream(true)
                .start()
            val w = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
            val r = BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
            val token = "__MJ_INIT_${UUID.randomUUID().toString().replace("-", "").take(8)}__"
            w.write("echo $token\n")
            w.flush()
            val deadline = System.currentTimeMillis() + 5000L
            var ready = false
            while (System.currentTimeMillis() < deadline) {
                if (r.ready()) {
                    val line = r.readLine() ?: break
                    if (line.trim() == token) {
                        ready = true
                        break
                    }
                    val lower = line.lowercase()
                    if (lower.contains("permission denied") || lower.contains("not allowed") || lower.contains("ksu_driver")) {
                        break
                    }
                } else {
                    if (!p.isAlive) break
                    Thread.sleep(15)
                }
            }
            if (ready) {
                warmProc = p
                warmIn = w
                warmOut = r
                warmFailed.set(false)
                true
            } else {
                runCatching { p.destroyForcibly() }
                false
            }
        } catch (_: Throwable) {
            closeWarmLocked()
            false
        }
    }

    private fun execWarm(command: String, timeoutSec: Long): Result? {
        synchronized(warmLock) {
            if (!ensureWarmLocked()) return null
            val w = warmIn ?: return null
            val r = warmOut ?: return null
            val token = "__MJ_EOF_${UUID.randomUUID().toString().replace("-", "").take(10)}__"
            return try {
                w.write("(\n$command\n) 2>&1\necho \"${token}_\$?\"\n")
                w.flush()
                val outBuf = StringBuilder()
                val deadline = System.currentTimeMillis() + timeoutSec * 1000L
                while (System.currentTimeMillis() < deadline) {
                    if (r.ready()) {
                        val line = r.readLine() ?: run {
                            closeWarmLocked()
                            return null
                        }
                        if (line.startsWith("${token}_")) {
                            val code = line.removePrefix("${token}_").trim().toIntOrNull() ?: 0
                            return Result(code, outBuf.toString().trim(), "")
                        }
                        if (outBuf.length < 65536) {
                            outBuf.append(line).append('\n')
                        }
                    } else {
                        val p = warmProc
                        if (p == null || !p.isAlive) {
                            closeWarmLocked()
                            return null
                        }
                        Thread.sleep(8)
                    }
                }
                // Timed out waiting for sentinel; reset session cleanly
                closeWarmLocked()
                Result(-124, outBuf.toString().trim(), "timeout")
            } catch (_: Throwable) {
                closeWarmLocked()
                null
            }
        }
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
        // Fast path: persistent warm global-mnt root session (<10ms per toggle)
        if (!warmFailed.get() && timeoutSec <= 30L) {
            val warmRes = execWarm(command, timeoutSec)
            if (warmRes != null && warmRes.exitCode != -124) {
                return warmRes
            }
            if (warmRes == null) {
                warmFailed.set(true)
            } else {
                return warmRes
            }
        }

        // Fallback cold-spawn channel 1: bundled libksud.so debug su [--global-mnt]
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

        // Fallback channel 2: standard su binaries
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

    fun execRootStreaming(
        command: String,
        timeoutSec: Long = 120L,
        globalMnt: Boolean = true,
        onLine: (String) -> Unit,
    ): Result {
        val ksudPath = nativeLibDir?.let { File(it, "libksud.so") }?.takeIf { it.isFile }?.absolutePath
        val argv = if (ksudPath != null) {
            mutableListOf(ksudPath, "debug", "su").apply { if (globalMnt) add("--global-mnt") }
        } else {
            if (globalMnt) listOf("su", "--mount-master", "-c", command) else listOf("su", "-c", command)
        }
        return try {
            val proc = ProcessBuilder(argv).redirectErrorStream(true).start()
            if (ksudPath != null) {
                try {
                    proc.outputStream.use { out ->
                        out.write("$command\nexit\n".toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                } catch (_: Throwable) {
                    // exited early
                }
            }
            val outBuf = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().use { r ->
                        var line: String?
                        while (r.readLine().also { line = it } != null) {
                            val ln = line ?: continue
                            if (outBuf.length < 65536) outBuf.append(ln).append('\n')
                            onLine(ln)
                        }
                    }
                }
            }
            readerThread.start()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                onLine("[TIMEOUT] Perintah melewati batas ${timeoutSec}s.")
                return Result(-124, outBuf.toString().trim(), "timeout")
            }
            readerThread.join(2500)
            Result(proc.exitValue(), outBuf.toString().trim(), "")
        } catch (t: Throwable) {
            onLine("[ERR] ${t.message ?: "exec failed"}")
            Result(-1, "", t.message ?: "exec failed")
        }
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
