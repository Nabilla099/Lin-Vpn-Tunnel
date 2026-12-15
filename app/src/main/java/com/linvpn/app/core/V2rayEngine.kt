package com.linvpn.app.core

import android.content.Context
import com.linvpn.app.data.Profile
import java.io.File
import java.io.IOException

/**
 * V2Ray (Xray) sebagai proses dengan inbound SOCKS lokal.
 * "Terhubung" hanya dinyatakan setelah uji lalu lintas NYATA lewat SOCKS berhasil —
 * Xray yang prosesnya hidup tapi server/akunnya mati tidak lagi dianggap terhubung.
 */
class V2rayEngine(
    private val ctx: Context,
    private val profile: Profile,
    private val socksPort: Int
) : Engine {
    private var proc: NativeProcess? = null
    private var cfgFile: File? = null

    @Volatile
    private var stopped = false

    override fun start() {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libxray.so")
        if (!bin.exists()) throw IOException("libxray.so tidak ada di APK (build native belum dijalankan?)")
        if (profile.v2rayConfig.isBlank()) throw IOException("Konfigurasi V2Ray kosong — impor link vmess/vless/trojan/ss dulu")

        val cfg = try {
            V2rayConfig.prepare(profile.v2rayConfig, socksPort)
        } catch (e: Exception) {
            throw IOException("Konfigurasi V2Ray tidak valid: ${e.message}")
        }
        val f = File(ctx.filesDir, "xray.json")
        f.writeText(cfg)
        cfgFile = f

        LogBus.add("Memulai V2Ray (Xray)…")
        val env = mapOf(
            "XRAY_LOCATION_ASSET" to ctx.filesDir.absolutePath,
            "xray.location.asset" to ctx.filesDir.absolutePath,
            "GOMEMLIMIT" to "96MiB",
            "GOGC" to "50",
            "GOMAXPROCS" to "2",
            "GODEBUG" to "madvdontneed=1"
        )
        val np = NativeProcess("xray", listOf(bin.absolutePath, "run", "-c", f.absolutePath), env) {
            !it.contains("unsupported flags DT_FLAGS_1")
        }
        proc = np
        np.start()
        if (!Net.waitPort(socksPort, 15000) { np.isAlive() }) {
            val tail = np.tail()
            stop()
            throw IOException("Xray gagal berjalan" + if (tail.isNotBlank()) " — $tail" else " (periksa konfigurasi)")
        }
        LogBus.add("Xray aktif di 127.0.0.1:$socksPort, menguji koneksi ke server…")
        verifyTunnel(np)
        LogBus.add("V2Ray terhubung ✓ (uji lalu lintas berhasil)")
    }

    /** Uji HTTP nyata lewat SOCKS; beberapa host dicoba agar satu host yang diblokir tidak menggagalkan. */
    private fun verifyTunnel(np: NativeProcess) {
        val targets = listOf(
            "connectivitycheck.gstatic.com" to "/generate_204",
            "captive.apple.com" to "/hotspot-detect.html",
            "example.com" to "/"
        )
        val deadline = System.currentTimeMillis() + 30_000
        var attempt = 0
        while (!stopped && np.isAlive() && System.currentTimeMillis() < deadline) {
            attempt++
            for ((host, path) in targets) {
                if (stopped || !np.isAlive()) break
                if (NetInfo.probeThroughSocks(socksPort, host, path, 8_000)) return
            }
            if (System.currentTimeMillis() < deadline && !stopped) {
                LogBus.add("Server V2Ray belum menjawab (percobaan ke-$attempt), mencoba lagi…")
                Thread.sleep(700)
            }
        }
        if (stopped) throw IOException("Dibatalkan")
        val tail = np.tail()
        stop()
        throw IOException(
            "V2Ray tidak terhubung: Xray jalan tapi server tidak menjawab uji lalu lintas. " +
                "Periksa link/akun (UUID/password, host, port, transport, SNI) dan masa aktif akun." +
                if (tail.isNotBlank()) " Log Xray: $tail" else ""
        )
    }

    override fun isAlive(): Boolean = proc?.isAlive() == true

    override fun stop() {
        stopped = true
        proc?.stop()
        proc = null
        cfgFile?.delete()
        cfgFile = null
    }
}
