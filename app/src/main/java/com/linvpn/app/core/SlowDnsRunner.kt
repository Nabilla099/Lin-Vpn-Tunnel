package com.linvpn.app.core

import android.content.Context
import com.linvpn.app.data.Profile
import java.io.IOException

/**
 * Menjalankan klien SlowDNS dengan strategi percobaan bersama (SSH dan V2Ray):
 * tiap kombinasi resolver x tipe record dicoba berurutan, dengan batas waktu yang cukup longgar.
 *
 * Jabat tangan Noise ke server baru terjadi saat koneksi TCP pertama masuk ke port lokal dan
 * bisa makan >15 dtk di resolver seluler (dicoba ulang otomatis oleh klien), jadi batas waktu
 * 20 dtk per tipe seperti sebelumnya hampir pasti memutus terowongan yang sebenarnya hampir jadi.
 */
object SlowDnsRunner {
    /** Kegagalan yang tidak akan membaik dengan mengganti tipe/resolver (mis. password SSH salah). */
    class Fatal(msg: String, cause: Throwable? = null) : IOException(msg, cause)

    /** Batas waktu per percobaan (detik): yang bukan terakhir lebih pendek agar fallback tidak kelamaan. */
    const val TRY_SEC = 60
    const val LAST_SEC = 100

    /**
     * [body] dipanggil setelah klien SlowDNS berjalan. Ia harus melempar exception bila gagal
     * (dan membersihkan sumber dayanya sendiri). [publish] menerima klien aktif (atau null)
     * agar engine bisa menghentikannya dari luar.
     */
    fun <T> run(
        ctx: Context,
        p: Profile,
        aborted: () -> Boolean,
        publish: (SlowDnsClient?) -> Unit,
        body: (client: SlowDnsClient, timeoutSec: Int) -> T
    ): T {
        val cands = SlowDnsClient.candidates(p)
        val resolvers = SlowDnsClient.resolvers(ctx, p)
        var last: Throwable? = null
        for ((ri, res) in resolvers.withIndex()) {
            for ((ci, cand) in cands.withIndex()) {
                if (aborted()) throw IOException("Dibatalkan")
                val isLast = ri == resolvers.size - 1 && ci == cands.size - 1
                val c = SlowDnsClient(ctx, p, cand, Net.freePort(), res)
                publish(c)
                try {
                    c.start()
                    return body(c, if (isLast) LAST_SEC else TRY_SEC)
                } catch (e: Throwable) {
                    c.stop()
                    publish(null)
                    if (aborted() || e is InterruptedException) throw IOException("Dibatalkan")
                    if (e is Fatal) throw e
                    val diag = if (c.handshakeFails > 0) " · jabat tangan SlowDNS gagal ${c.handshakeFails}x" else ""
                    last = IOException((e.message ?: e.javaClass.simpleName) + diag, e)
                    if (!isLast) {
                        val where = res?.let { " via $it" } ?: ""
                        LogBus.add("${cand.label}$where belum berhasil (${last.message}); mencoba berikutnya")
                    }
                }
            }
        }
        throw (last ?: IOException("SlowDNS gagal"))
    }
}
