package com.linvpn.app.core

import android.content.Context
import com.linvpn.app.data.DnsRecordType
import com.linvpn.app.data.DnsTransport
import com.linvpn.app.data.Profile
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Menjalankan klien DNS-tunnel lokal yang membuka 127.0.0.1:port dan meneruskan TCP
 * lewat kueri DNS ke server SlowDNS (NS + public key).
 *  - TXT  -> dnstt-client standar (libdnstt.so)
 *  - lain -> vaydns-client dengan -record-type (libvaydns.so)
 */
class SlowDnsClient(
    private val ctx: Context,
    private val p: Profile,
    private val cand: Candidate,
    val port: Int,
    private val resolver: String? = null
) {
    enum class Bin(val lib: String) { DNSTT("libdnstt.so"), VAYDNS("libvaydns.so") }

    data class Candidate(
        val bin: Bin, val record: String?, val compat: Boolean = false,
        val preset: String? = null, val qnameLen: Int = 0,
        val workers: Int = 0, val timeoutMs: Int = 0
    ) {
        val label: String
            get() {
                val base = when {
                    bin == Bin.DNSTT -> "TXT (dnstt)"
                    compat -> "TXT (VayDNS kompatibel dnstt)"
                    else -> (record ?: "txt").uppercase() + " (VayDNS)"
                }
                return if (preset == null) base else "$preset → $base"
            }
    }

    private var proc: NativeProcess? = null

    /** Berapa kali jabat tangan Noise ke server habis waktu (resolver tidak meneruskan jawaban). */
    @Volatile var handshakeFails = 0
        private set

    private val forgedRe = Regex("total=(\\d+), SERVFAIL=(\\d+), NXDOMAIN=(\\d+), other=(\\d+)")

    private fun onLine(line: String): Boolean {
        // Peringatan linker Android lama tidak berbahaya; jangan menuhi log.
        if (line.contains("unsupported flags DT_FLAGS_1")) return false
        if (line.contains("noise handshake") && line.contains("timeout")) {
            handshakeFails++
            LogBus.add("Jabat tangan SlowDNS lambat: resolver belum meneruskan jawaban server (dicoba ulang otomatis)")
        }
        if (line.contains("forged DNS responses")) {
            val m = forgedRe.find(line)
            if (m == null) {
                LogBus.add("Resolver mengirim jawaban palsu (server SlowDNS mungkin tidak terjangkau lewat resolver ini).")
            } else {
                val (tot, sf, nx) = m.destructured
                val total = tot.toInt(); val servfail = sf.toInt(); val nxd = nx.toInt()
                val msg = when {
                    servfail > 0 && servfail >= nxd ->
                        "Resolver membalas SERVFAIL ($servfail dari $total kueri): resolver gagal menghubungi server NS. " +
                            "Periksa delegasi NS, UDP 53 di VPS, atau coba resolver lain."
                    nxd > 0 ->
                        "Resolver membalas NXDOMAIN ($nxd dari $total kueri): domain NS belum terdelegasi ke server SlowDNS, atau jawaban dipalsukan operator."
                    else -> "Resolver mengirim $total jawaban palsu."
                }
                LogBus.add(msg + if (handshakeFails == 0) "" else " Terowongan bisa tetap berjalan tapi lambat.")
            }
        }
        return true
    }

    fun start() {
        validate(p)
        val lib = File(ctx.applicationInfo.nativeLibraryDir, cand.bin.lib)
        if (!lib.exists()) throw IOException("${cand.bin.lib} tidak ada di APK (build native belum dijalankan?)")
        val key = p.pubKey.trim().lowercase()
        val ns = p.nsDomain.trim().trim('.')
        val (flag, target) = transport()

        val args = ArrayList<String>()
        args += lib.absolutePath
        args += flag
        args += target
        args += listOf("-pubkey", key)
        LogBus.add("NS ${p.nsDomain.trim()} · kunci ${key.take(8)}…${key.takeLast(8)} (${key.length} karakter)")
        if (cand.bin == Bin.DNSTT) {
            // dnstt-client [flags] DOMAIN LOCALADDR
            args += ns
            args += "127.0.0.1:$port"
        } else {
            args += listOf("-domain", ns, "-listen", "127.0.0.1:$port")
            if (cand.compat) args += "-dnstt-compat" else cand.record?.let { args += listOf("-record-type", it) }
            // Bawaan VayDNS hanya menunggu 500 ms untuk jawaban asli; lewat resolver seluler yang harus meneruskan
            // ke server (bisa >1 detik) jawaban sah sering terbuang. Beri waktu lebih longgar.
            if (p.dnsTransport == DnsTransport.UDP) {
                val tmo = if (cand.timeoutMs > 0) cand.timeoutMs else p.sdTimeoutMs
                val wrk = if (cand.workers > 0) cand.workers else p.sdWorkers
                args += listOf("-udp-timeout", "${tmo.coerceIn(200, 20000)}ms", "-udp-workers", "${wrk.coerceIn(4, 200)}")
            }
            val qlen = if (cand.qnameLen in 50..253) cand.qnameLen else p.sdQnameLen
            if (qlen in 50..253) args += listOf("-max-qname-len", qlen.toString())
            if (p.sdLabels > 0) args += listOf("-max-num-labels", p.sdLabels.toString())
            if (p.sdIdleSec > 0) args += listOf("-idle-timeout", "${p.sdIdleSec}s")
            if (p.sdKeepaliveSec > 0) args += listOf("-keepalive", "${p.sdKeepaliveSec}s")
            if (p.sdRps > 0) args += listOf("-rps", p.sdRps.toString())
        }
        if (p.dnsTransport == DnsTransport.UDP) probe(target, ns)
        LogBus.add("SlowDNS ${cand.label} · ${p.dnsTransport.name} → $target · NS $ns")

        val env = mapOf("GOMEMLIMIT" to "48MiB", "GOGC" to "40", "GOMAXPROCS" to "2", "GODEBUG" to "madvdontneed=1")
        val np = NativeProcess("slowdns", args, env) { line -> onLine(line) }
        proc = np
        np.start()
        if (!Net.waitPort(port, 15000) { np.isAlive() }) {
            stop()
            throw IOException("Klien SlowDNS gagal berjalan (cek NS, public key, atau resolver DNS)")
        }
    }

    /** Uji cepat: kirim kueri TXT ke server DNS lalu catat balasannya (membantu diagnosa jaringan). */
    private fun probe(target: String, ns: String) {
        val host = target.substringBeforeLast(':')
        val port = target.substringAfterLast(':').toIntOrNull() ?: 53
        val addr = try {
            InetAddress.getByName(host)
        } catch (e: Exception) {
            LogBus.add("Uji DNS: nama $host tidak bisa di-resolve"); return
        }
        val t0 = System.currentTimeMillis()
        val res = udpProbe(target, ns)
        val dt = System.currentTimeMillis() - t0
        if (res != null) {
            val (rcode, an, len) = res
            LogBus.add("Uji DNS ${addr.hostAddress}:$port: balasan $len byte, RCODE=$rcode, jawaban=$an, $dt ms")
        } else {
            LogBus.add("Uji DNS ${addr.hostAddress}:$port: tidak ada balasan dalam 6 dtk (bisa sekadar lambat, terowongan tetap dicoba)")
        }
    }

    fun isAlive(): Boolean = proc?.isAlive() == true

    fun stop() {
        proc?.stop()
        proc = null
    }

    private fun transport(): Pair<String, String> {
        if (p.sdHcMode) {
            val ip = hcResolver(ctx, p) ?: throw IOException(
                "Mode HC: host ${hostOnly(p.host)} tidak bisa di-resolve ke IP. " +
                    "Coba isi Host:Port dengan IP langsung, mis. 1.2.3.4:22"
            )
            LogBus.add("Mode SlowDNS HC: kueri DNS langsung ke IP host $ip:53 (tanpa resolver publik)")
            LogBus.add("Port 53 = pintu SlowDNS; SSH ${p.host.trim()} berada di dalam terowongan (upstream server), bukan koneksi langsung ke port SSH")
            return "-udp" to if (ip.contains(':')) "[$ip]:53" else "$ip:53"
        }
        var s = resolver?.trim().orEmpty().ifEmpty { p.dnsServer.trim() }
        if (resolver != null && resolver.isNotBlank()) LogBus.add("Resolver: ${resolver.trim()}")
        if (s.isEmpty() && p.dnsTransport == DnsTransport.UDP) {
            val sys = systemDns(ctx)
            if (sys.isEmpty()) throw IOException("DNS jaringan tidak ditemukan; isi Resolver DNS secara manual")
            s = sys.first()
            LogBus.add("Resolver: DNS jaringan ${lastDnsNet.ifEmpty { "" }} ($s)".replace("  ", " "))
        }
        return when (p.dnsTransport) {
            DnsTransport.UDP -> "-udp" to (if (s.contains(':')) s else "$s:53")
            DnsTransport.DOT -> "-dot" to (if (s.contains(':')) s else "$s:853")
            DnsTransport.DOH -> "-doh" to (if (s.startsWith("http")) s else "https://$s/dns-query")
        }
    }

    companion object {
        /** Jenis jaringan yang DNS-nya dipakai terakhir kali (untuk log). */
        @Volatile var lastDnsNet: String = ""

        /**
         * Satu kueri TXT acak ke resolver. Mengembalikan Triple(RCODE, jumlah jawaban, panjang paket)
         * bila ADA balasan apa pun, atau null bila tidak ada balasan sama sekali (timeout).
         * Balasan apa pun — termasuk NXDOMAIN/SERVFAIL — membuktikan jalur UDP 53 ke resolver
         * itu hidup. Dipakai juga oleh SlowDnsRunner sebagai gerbang: resolver yang tidak
         * menjawab jangan dicoba, karena jabat tangan SlowDNS tidak akan pernah selesai
         * lewat jalur itu (menghemat 60–100 dtk per kandidat yang pasti gagal).
         * Dua percobaan supaya satu paket yang hilang tidak langsung memvonis resolver.
         */
        fun udpProbe(target: String, ns: String, tries: Int = 2, timeoutMs: Int = 3000): Triple<Int, Int, Int>? {
            try {
                val host = target.substringBeforeLast(':')
                val port = target.substringAfterLast(':').toIntOrNull() ?: 53
                val addr = InetAddress.getByName(host)
                repeat(tries) {
                    val id = (Math.random() * 65535).toInt()
                    val q = ByteArrayOutputStream()
                    q.write(id shr 8); q.write(id and 255)
                    q.write(byteArrayOf(1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                    for (label in ("t" + (Math.random() * 99999).toInt() + "." + ns).split('.')) {
                        val b = label.toByteArray(); q.write(b.size); q.write(b)
                    }
                    q.write(0); q.write(byteArrayOf(0, 16, 0, 1))
                    val data = q.toByteArray()
                    DatagramSocket().use { sock ->
                        sock.soTimeout = timeoutMs
                        sock.send(DatagramPacket(data, data.size, addr, port))
                        val buf = ByteArray(2048)
                        val pk = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(pk)
                            val rcode = buf[3].toInt() and 15
                            val an = ((buf[6].toInt() and 255) shl 8) or (buf[7].toInt() and 255)
                            return Triple(rcode, an, pk.length)
                        } catch (_: java.net.SocketTimeoutException) {
                            // coba sekali lagi
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return null
        }

        /** Alamat "host:port" UDP yang benar-benar dipakai untuk satu entri resolver (null = ikuti profil). */
        fun effectiveUdpTarget(ctx: Context, p: Profile, resolver: String?): String? {
            if (p.sdHcMode) {
                val ip = hcResolver(ctx, p) ?: return null
                return if (ip.contains(':')) "[$ip]:53" else "$ip:53"
            }
            var s = resolver?.trim().orEmpty().ifEmpty { p.dnsServer.trim() }
            if (s.isEmpty()) {
                val sys = systemDns(ctx)
                if (sys.isEmpty()) return null
                s = sys.first()
            }
            return if (s.contains(':')) s else "$s:53"
        }

        /** Server DNS (IPv4) milik jaringan non-VPN; jaringan aktif (yang dipakai internet sekarang) didahulukan. */
        fun systemDns(ctx: Context): List<String> = try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val out = LinkedHashSet<String>()
            val active = try { cm.activeNetwork } catch (_: Throwable) { null }
            val nets = cm.allNetworks.sortedBy { if (it == active) 0 else 1 }
            lastDnsNet = ""
            for (n in nets) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                val before = out.size
                cm.getLinkProperties(n)?.dnsServers?.forEach { a ->
                    if (a is Inet4Address && !a.isLoopbackAddress) a.hostAddress?.let { out += it }
                }
                if (lastDnsNet.isEmpty() && out.size > before) {
                    lastDnsNet = when {
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Seluler"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                        else -> "Lainnya"
                    }
                }
            }
            out.toList()
        } catch (_: Throwable) {
            emptyList()
        }

        /**
         * Daftar resolver yang dicoba berurutan. Bila pengguna mengisi resolver sendiri (atau memakai DoH/DoT)
         * hanya itu yang dipakai (null = ikuti profil). Jika kosong: DNS jaringan dulu, lalu satu DNS publik
         * sebagai cadangan (resolver operator sering SERVFAIL).
         */
        fun resolvers(ctx: Context, p: Profile): List<String?> {
            if (p.sdHcMode) return listOf(null)
            if (p.dnsTransport != DnsTransport.UDP || p.dnsServer.isNotBlank()) return listOf(null)
            val sys = systemDns(ctx)
            val out = LinkedHashSet<String>()
            sys.firstOrNull()?.let { out += it }
            out += if (sys.firstOrNull() == "8.8.8.8") "1.1.1.1" else "8.8.8.8"
            return out.toList()
        }

        fun validate(p: Profile) {
            require(p.nsDomain.isNotBlank()) { "Name Server (NS) belum diisi" }
            require(p.sdHcMode || p.dnsTransport == DnsTransport.UDP || p.dnsServer.isNotBlank()) { "Resolver DNS belum diisi" }
            require(p.pubKey.trim().matches(Regex("[0-9a-fA-F]{64}"))) { "Public key harus 64 karakter hex" }
            require(!p.sdHcMode || p.host.isNotBlank()) { "Mode HC: Host/IP belum diisi" }
        }

        /**
         * Nama host saja dari kolom "SSH Host:Port" (mis. pro.example.net:22 -> pro.example.net).
         * Kolom itu memang berisi host:port, jadi port WAJIB dibuang sebelum resolve —
         * InetAddress.getAllByName("pro.example.net:22") selalu gagal — itulah yang membuat
         * Mode HC tidak pernah bisa jalan selama kolom host berisi host:port (nama maupun IP).
         * IPv6 dalam kurung siku [::1]:22 dan IPv6 polos juga ditangani.
         */
        fun hostOnly(raw: String): String {
            var h = raw.trim()
            if (h.startsWith("[")) {
                val end = h.indexOf(']')
                if (end > 0) return h.substring(1, end)
            }
            // Satu titik dua + angka di belakangnya = port; banyak titik dua = IPv6 polos.
            if (h.count { it == ':' } == 1) {
                val suffix = h.substringAfterLast(':')
                if (suffix.isNotEmpty() && suffix.all { it.isDigit() }) h = h.substringBeforeLast(':')
            }
            return h.trim().trimEnd('.')
        }

        /** Cache hasil resolve host HC supaya gerbang + tiap kandidat tidak mengulang kueri DNS. */
        @Volatile private var hcCache: Pair<String, String>? = null

        /**
         * IP host untuk mode HC (IPv4 didahulukan); null bila host tidak ter-resolve.
         * Urutan: IP literal -> DNS sistem -> kueri A langsung via UDP ke resolver yang diisi
         * pengguna (bila ada), DNS jaringan, lalu 8.8.8.8 / 1.1.1.1. Jalur langsung ini penting
         * saat kuota habis / DNS sistem tidak menjawab padahal UDP 53 masih terbuka — persis
         * situasi pemakaian SlowDNS. Pengaturan Resolver/auto DNS memang diabaikan untuk
         * terowongannya di Mode HC, tapi tetap dipakai di sini hanya untuk mencari IP host.
         */
        fun hcResolver(ctx: Context, p: Profile): String? {
            val host = hostOnly(p.host)
            if (host.isEmpty()) return null
            hcCache?.let { if (it.first == host) return it.second }
            val ip = resolveHost(ctx, p, host) ?: return null
            hcCache = host to ip
            return ip
        }

        private fun resolveHost(ctx: Context, p: Profile, host: String): String? {
            // IP literal tidak butuh DNS sama sekali.
            if (host.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) || host.contains(':')) return host
            try {
                val addrs = InetAddress.getAllByName(host).toList()
                (addrs.firstOrNull { it is Inet4Address } ?: addrs.firstOrNull())?.hostAddress?.let { return it }
            } catch (_: Throwable) {
            }
            val servers = LinkedHashSet<String>()
            p.dnsServer.trim().takeIf { it.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?")) }
                ?.let { servers += it.substringBefore(':') }
            servers += systemDns(ctx)
            servers += "8.8.8.8"
            servers += "1.1.1.1"
            for (srv in servers) {
                queryA(srv, host)?.let { return it }
            }
            return null
        }

        /** Satu kueri A langsung ke server DNS via UDP; mengembalikan IPv4 pertama atau null. */
        private fun queryA(server: String, host: String): String? = try {
            val id = (Math.random() * 65535).toInt()
            val q = ByteArrayOutputStream()
            q.write(id shr 8); q.write(id and 255)
            q.write(byteArrayOf(1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            for (label in host.split('.')) {
                val b = label.toByteArray(); q.write(b.size); q.write(b)
            }
            q.write(0); q.write(byteArrayOf(0, 1, 0, 1))
            val data = q.toByteArray()
            DatagramSocket().use { sock ->
                sock.soTimeout = 3000
                sock.send(DatagramPacket(data, data.size, InetAddress.getByName(server), 53))
                val buf = ByteArray(2048)
                val pk = DatagramPacket(buf, buf.size)
                sock.receive(pk)
                val len = pk.length
                if (len < 12) return null
                val qd = ((buf[4].toInt() and 255) shl 8) or (buf[5].toInt() and 255)
                val an = ((buf[6].toInt() and 255) shl 8) or (buf[7].toInt() and 255)
                var pos = 12
                fun skipName(): Boolean {
                    while (pos < len) {
                        val n = buf[pos].toInt() and 255
                        if (n == 0) { pos++; return true }
                        if (n and 0xC0 == 0xC0) { pos += 2; return true }
                        pos += n + 1
                    }
                    return false
                }
                repeat(qd) { if (!skipName()) return null; pos += 4 }
                repeat(an) {
                    if (!skipName() || pos + 10 > len) return null
                    val type = ((buf[pos].toInt() and 255) shl 8) or (buf[pos + 1].toInt() and 255)
                    val rdlen = ((buf[pos + 8].toInt() and 255) shl 8) or (buf[pos + 9].toInt() and 255)
                    pos += 10
                    if (type == 1 && rdlen == 4 && pos + 4 <= len) {
                        return (0..3).joinToString(".") { (buf[pos + it].toInt() and 255).toString() }
                    }
                    pos += rdlen
                }
                null
            }
        } catch (_: Throwable) {
            null
        }

        /** Urutan percobaan menurut tipe koneksi yang dipilih. */
        fun candidates(p: Profile): List<Candidate> = when {
            // Otomatis mencoba SEMUA tipe yang didukung klien dnstt/VayDNS.
            // Mode HC (langsung ke IP server) mendahulukan TXT/NULL ala HC,
            // lalu tipe lain sebagai cadangan bila server mendukungnya.
            p.sdHcMode && p.dnsRecord == DnsRecordType.AUTO -> listOf(
                Candidate(Bin.DNSTT, null),
                Candidate(Bin.VAYDNS, "null"),
                Candidate(Bin.VAYDNS, "txt", compat = true),
                Candidate(Bin.VAYDNS, "txt"),
                Candidate(Bin.VAYDNS, "cname"),
                Candidate(Bin.VAYDNS, "aaaa"),
                Candidate(Bin.VAYDNS, "a"),
                Candidate(Bin.VAYDNS, "mx"),
                Candidate(Bin.VAYDNS, "ns"),
                Candidate(Bin.VAYDNS, "srv"),
                Candidate(Bin.VAYDNS, "caa")
            )
            else -> when (p.dnsRecord) {
            DnsRecordType.AUTO -> listOf(
                Candidate(Bin.VAYDNS, "aaaa"),
                Candidate(Bin.VAYDNS, "null"),
                Candidate(Bin.DNSTT, null),
                Candidate(Bin.VAYDNS, "txt", compat = true),
                Candidate(Bin.VAYDNS, "txt"),
                Candidate(Bin.VAYDNS, "cname"),
                Candidate(Bin.VAYDNS, "a"),
                Candidate(Bin.VAYDNS, "mx"),
                Candidate(Bin.VAYDNS, "ns"),
                Candidate(Bin.VAYDNS, "srv"),
                Candidate(Bin.VAYDNS, "caa")
            )
            DnsRecordType.TXT -> listOf(Candidate(Bin.DNSTT, null))
            DnsRecordType.TXT_VAYDNS -> listOf(Candidate(Bin.VAYDNS, "txt"))
            DnsRecordType.TXT_COMPAT -> listOf(Candidate(Bin.VAYDNS, "txt", compat = true))
            // Preset HC eksperimental: urutan transport nyata yang berbeda-beda.
            DnsRecordType.ST -> listOf(
                Candidate(Bin.DNSTT, null, preset = "ST"),
                Candidate(Bin.VAYDNS, "null", preset = "ST"),
                Candidate(Bin.VAYDNS, "txt", compat = true, preset = "ST"))
            DnsRecordType.HC -> listOf(
                Candidate(Bin.VAYDNS, "null", preset = "HC"),
                Candidate(Bin.DNSTT, null, preset = "HC"),
                Candidate(Bin.VAYDNS, "txt", preset = "HC"))
            DnsRecordType.FT -> listOf(
                Candidate(Bin.VAYDNS, "txt", preset = "FT", qnameLen = 253, workers = 128, timeoutMs = 2000),
                Candidate(Bin.VAYDNS, "null", preset = "FT", workers = 128, timeoutMs = 2000),
                Candidate(Bin.DNSTT, null, preset = "FT"))
            DnsRecordType.RX -> listOf(
                Candidate(Bin.VAYDNS, "null", preset = "RX", workers = 96),
                Candidate(Bin.VAYDNS, "cname", preset = "RX"),
                Candidate(Bin.VAYDNS, "txt", compat = true, preset = "RX"))
            DnsRecordType.VX -> listOf(
                Candidate(Bin.VAYDNS, "txt", preset = "VX", qnameLen = 200),
                Candidate(Bin.VAYDNS, "aaaa", preset = "VX"),
                Candidate(Bin.VAYDNS, "caa", preset = "VX"))
            DnsRecordType.TU -> listOf(
                Candidate(Bin.DNSTT, null, preset = "TU"),
                Candidate(Bin.VAYDNS, "txt", compat = true, preset = "TU"),
                Candidate(Bin.VAYDNS, "txt", preset = "TU"))
            DnsRecordType.BX -> listOf(
                Candidate(Bin.VAYDNS, "txt", preset = "BX", qnameLen = 253, workers = 96),
                Candidate(Bin.VAYDNS, "caa", preset = "BX"),
                Candidate(Bin.VAYDNS, "null", preset = "BX"))
            DnsRecordType.LC -> listOf(
                Candidate(Bin.VAYDNS, "aaaa", preset = "LC", qnameLen = 100, workers = 32),
                Candidate(Bin.VAYDNS, "a", preset = "LC", qnameLen = 100, workers = 32),
                Candidate(Bin.VAYDNS, "cname", preset = "LC"),
                Candidate(Bin.VAYDNS, "mx", preset = "LC"))
                else -> listOf(Candidate(Bin.VAYDNS, p.dnsRecord.arg))
            }
        }
    }
}
