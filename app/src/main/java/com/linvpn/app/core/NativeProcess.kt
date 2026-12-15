package com.linvpn.app.core

import android.os.Build
import java.io.File
import java.io.FileInputStream

/** Menjalankan binary native (xray) sebagai proses anak dan meneruskan lognya. */
class NativeProcess(
    private val tag: String,
    private val cmd: List<String>,
    private val env: Map<String, String> = emptyMap(),
    private val keep: (String) -> Boolean = { true }
) {
    private var proc: Process? = null
    private val tailBuf = java.util.Collections.synchronizedList(mutableListOf<String>())

    /** Baris log terakhir proses (untuk pesan error yang jelas). */
    fun tail(n: Int = 3): String = synchronized(tailBuf) { tailBuf.takeLast(n).joinToString(" · ") }

    fun start() {
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment().putAll(env)
        val p = pb.start()
        proc = p
        Thread({
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    if (line.isNotBlank()) synchronized(tailBuf) { tailBuf.add(line.trim()); while (tailBuf.size > 20) tailBuf.removeAt(0) }
                    if (keep(line)) LogBus.add("[$tag] $line")
                }
            } catch (_: Exception) {
            }
        }, "$tag-log").apply { isDaemon = true }.start()
    }

    fun isAlive(): Boolean {
        val p = proc ?: return false
        return try {
            p.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }

    fun stop() {
        val p = proc ?: return
        try {
            p.destroy()
            if (Build.VERSION.SDK_INT >= 26) {
                if (!p.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
            }
        } catch (_: Exception) {
        }
        proc = null
    }

    companion object {
        private val names = listOf("libxray.so", "libdnstt.so", "libvaydns.so") // dnstt/vaydns: sisa versi lama

        /** Membunuh proses sisa (mis. setelah aplikasi di-kill) yang masih memegang port. */
        fun killStale() {
            val me = android.os.Process.myPid()
            File("/proc").listFiles()?.forEach { d ->
                val pid = d.name.toIntOrNull() ?: return@forEach
                if (pid == me) return@forEach
                try {
                    val cmdline = FileInputStream(File(d, "cmdline")).use { it.readBytes() }.toString(Charsets.ISO_8859_1)
                    if (names.any { cmdline.contains(it) }) android.os.Process.killProcess(pid)
                } catch (_: Exception) {
                }
            }
        }
    }
}
