package com.linvpn.app.core

import android.content.Context
import com.linvpn.app.data.DnsRecordType
import com.linvpn.app.data.Profile
import com.linvpn.app.data.ProfileType
import java.io.File
import java.io.IOException

/** V2Ray / V2Ray + SlowDNS: menjalankan Xray sebagai proses dengan inbound SOCKS lokal. */
class V2rayEngine(
    private val ctx: Context,
    private val profile: Profile,
    private val socksPort: Int
) : Engine {
    private var proc: NativeProcess? = null
    private var dns: SlowDnsClient? = null
    private var cfgFile: File? = null

    @Volatile
    private var stopped = false

    override fun start() {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libxray.so")
        if (!bin.exists()) throw IOException("libxray.so tidak ada di APK (build native belum dijalankan?)")
        if (profile.v2rayConfig.isBlank()) throw IOException("Konfigurasi V2Ray kosong")

        if (profile.type != ProfileType.V2RAY_SLOWDNS) {
            launchXray(bin, null)
            return
        }
        // V2Ray + SlowDNS: coba tiap resolver/tipe DNS sampai terowongan benar-benar membawa lalu lintas.
        SlowDnsRunner.run(ctx, profile, { stopped }, { dns = it }) { c, sec ->
            try {
                attempt(bin, c, sec * 1000)
            } catch (e: Exception) {
                teardownAttempt()
                throw e
            }
        }
    }

    private fun attempt(bin: File, c: SlowDnsClient, probeMs: Int) {
        if (stopped) throw IOException("Dibatalkan")
        launchXray(bin, "127.0.0.1" to c.port)
        LogBus.add("Menguji terowongan SlowDNS…")
        var ok = false
        var tries = 0
        val deadline = System.currentTimeMillis() + probeMs
        while (!stopped && !ok && System.currentTimeMillis() < deadline && proc?.isAlive() == true) {
            tries++
            // Percobaan pertama boleh lama (60 dtk): jabat tangan Noise + VMess + WS + TLS
            // di atas DNS (MTU 125) butuh puluhan detik SEKALI — tiap percobaan membuka
            // koneksi TCP baru yang mengulang jabat tangan dari nol, jadi 20 dtk tidak
            // pernah cukup untuk koneksi pertama (jalur SSH memberi 60–100 dtk untuk
            // hal yang sama). Tanpa ini, terowongan yang sebenarnya sehat selalu
            // divonis "tidak merespons" lalu kandidat berikutnya mengulang sia-sia.
            val timeout = if (tries == 1) 60_000 else 20_000
            ok = NetInfo.probeThroughSocks(socksPort, "connectivitycheck.gstatic.com", "/generate_204", timeout)
            if (!ok && System.currentTimeMillis() < deadline) {
                LogBus.add("Terowongan belum merespons (percobaan ke-$tries), mencoba lagi…")
                Thread.sleep(500)
            }
        }
        if (!ok) throw IOException("Terowongan SlowDNS tidak merespons (jabat tangan belum selesai). Periksa NS, public key, dan tipe SlowDNS")
        LogBus.add("Terowongan SlowDNS aktif")
    }

    private fun teardownAttempt() {
        proc?.stop(); proc = null
        dns?.stop(); dns = null
    }

    private fun launchXray(bin: File, override: Pair<String, Int>?) {
        val cfg = try {
            V2rayConfig.prepare(profile.v2rayConfig, socksPort, override)
        } catch (e: Exception) {
            throw IOException("Konfigurasi V2Ray tidak valid: ${e.message}")
        }
        val f = File(ctx.filesDir, "xray.json")
        f.writeText(cfg)
        cfgFile = f

        LogBus.add("Memulai V2Ray (Xray)")
        val env = mapOf(
            "XRAY_LOCATION_ASSET" to ctx.filesDir.absolutePath,
            "xray.location.asset" to ctx.filesDir.absolutePath,
            "GOMEMLIMIT" to "96MiB",
            "GOGC" to "50",
            "GOMAXPROCS" to "2",
            "GODEBUG" to "madvdontneed=1"
        )
        val np = NativeProcess("xray", listOf(bin.absolutePath, "run", "-c", f.absolutePath), env) { !it.contains("unsupported flags DT_FLAGS_1") }
        proc = np
        np.start()
        if (!Net.waitPort(socksPort, 15000) { np.isAlive() }) {
            stop()
            throw IOException("Xray gagal berjalan, periksa konfigurasi (lihat log)")
        }
        LogBus.add("V2Ray aktif di 127.0.0.1:$socksPort")
    }

    override fun isAlive(): Boolean = proc?.isAlive() == true && (dns?.isAlive() ?: true)

    override fun stop() {
        stopped = true
        proc?.stop()
        proc = null
        dns?.stop()
        dns = null
        cfgFile?.delete()
        cfgFile = null
    }
}
