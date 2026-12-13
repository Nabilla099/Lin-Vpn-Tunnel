package com.linvpn.app.core

import android.content.Context
import com.linvpn.app.data.DnsTransport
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
        val allResolvers = SlowDnsClient.resolvers(ctx, p)
        var last: Throwable? = null
        // Gerbang resolver (hanya UDP): resolver yang tidak menjawab kueri DNS sama sekali
        // tidak akan bisa membawa jabat tangan SlowDNS — sebelumnya kode tetap memulai
        // dnstt di atas jalur mati itu, lalu tiap kandidat membakar 60–100 dtk untuk
        // jabat tangan yang tidak pernah selesai. Resolver mati dilewati; bila semuanya
        // mati, tetap coba yang pertama sebagai upaya terakhir (uji bisa salah negatif
        // di jaringan yang tidak stabil).
        var resolvers = allResolvers
        if (p.dnsTransport == DnsTransport.UDP) {
            val ns = p.nsDomain.trim().trim('.')
            val alive = ArrayList<String?>()
            for (res in allResolvers) {
                val target = SlowDnsClient.effectiveUdpTarget(ctx, p, res)
                if (target != null && SlowDnsClient.udpProbe(target, ns) != null) {
                    alive += res
                } else if (p.sdHcMode && target == null) {
                    // Mode HC tanpa target berarti host-nya yang gagal di-resolve, bukan resolver mati.
                    LogBus.add("Mode HC: host ${SlowDnsClient.hostOnly(p.host)} tidak bisa di-resolve ke IP (pengaturan Resolver/auto DNS diabaikan di Mode HC)")
                } else {
                    LogBus.add("Resolver ${target ?: res ?: "?"} tidak menjawab kueri DNS (UDP 53 kemungkinan diblokir), lewati")
                }
            }
            if (alive.isNotEmpty()) {
                resolvers = alive
            } else if (p.sdHcMode) {
                val target = SlowDnsClient.effectiveUdpTarget(ctx, p, null)
                if (target != null) {
                    LogBus.add("Mode HC: IP host $target tidak menjawab uji DNS — tetap dicoba sebagai upaya terakhir (server HC bisa saja hanya menjawab kueri SlowDNS).")
                }
            } else {
                val first = allResolvers.firstOrNull()
                val target = first?.let { SlowDnsClient.effectiveUdpTarget(ctx, p, it) }
                LogBus.add("Semua resolver tidak menjawab kueri DNS — tetap mencoba ${target ?: first ?: "?"} sebagai upaya terakhir. Bila gagal, coba kosongkan Resolver (pakai DNS operator), ganti ke 8.8.8.8 / 1.1.1.1, atau ubah transport DNS ke DoH/DoT.")
            }
        }
        for ((ri, res) in resolvers.withIndex()) {
            for ((ci, cand) in cands.withIndex()) {
                if (aborted()) throw IOException("Dibatalkan")
                val isLast = ri == resolvers.size - 1 && ci == cands.size - 1
                // Otomatis kini mencoba banyak tipe: batasi tiap percobaan agar tidak
                // menunggu 60 dtk x 11 tipe. Mode HC langsung ke IP server, jadi
                // jabat tangan yang sehat jauh lebih cepat daripada lewat resolver.
                val trySec = when {
                    isLast -> if (p.sdHcMode) 60 else LAST_SEC
                    p.sdHcMode -> 25
                    cands.size > 5 -> 35
                    else -> TRY_SEC
                }
                val c = SlowDnsClient(ctx, p, cand, Net.freePort(), res)
                publish(c)
                try {
                    c.start()
                    return body(c, trySec)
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
