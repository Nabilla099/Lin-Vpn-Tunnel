package com.linvpn.app.core

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Impor tautan (vmess/vless/trojan/ss) dan penyiapan konfigurasi Xray untuk dijalankan. */
object V2rayConfig {

    private val proxyProtocols = setOf("vmess", "vless", "trojan", "shadowsocks", "socks", "http")

    fun template(): String = importLink(
        "vless://11111111-2222-3333-4444-555555555555@example.com:443" +
            "?encryption=none&security=tls&sni=example.com&type=ws&host=example.com&path=%2F#contoh"
    )!!.second

    /** Memformat ulang JSON; null bila bukan JSON valid. */
    fun pretty(json: String): String? = try {
        JSONObject(json).toString(2)
    } catch (e: Exception) {
        null
    }

    /** Teks bisa berupa tautan atau JSON lengkap. Hasil: (nama, konfigurasi JSON). */
    fun importText(text: String): Pair<String, String>? = importLinks(text).firstOrNull()

    /**
     * Impor BANYAK tautan sekaligus (satu per baris, boleh tercampur teks lain):
     * vmess:// vless:// trojan:// ss:// — juga JSON lengkap dan base64 berisi daftar tautan
     * (format langganan/subscription yang umum). Hasil daftar (nama, konfigurasi JSON).
     */
    fun importLinks(text: String): List<Pair<String, String>> {
        val t = text.trim()
        if (t.startsWith("{")) {
            return try {
                JSONObject(t)
                listOf("V2Ray" to JSONObject(t).toString(2))
            } catch (e: Exception) {
                emptyList()
            }
        }
        val out = mutableListOf<Pair<String, String>>()
        fun scan(src: String) {
            for (m in Regex("""(vmess|vless|trojan|ss)://\S+""", RegexOption.IGNORE_CASE).findAll(src)) {
                importLink(m.value.trim().trimEnd(',', ';'))?.let { out.add(it) }
            }
        }
        scan(t)
        if (out.isEmpty() && t.length > 40 && !t.contains("://")) {
            // Mungkin base64 subscription: dekode lalu pindai lagi.
            runCatching { scan(b64(t.replace("\n", "").replace("\r", ""))) }
        }
        return out
    }

    fun importLink(link: String): Pair<String, String>? = try {
        when {
            link.startsWith("vmess://", true) -> vmess(link)
            link.startsWith("vless://", true) -> vless(link)
            link.startsWith("trojan://", true) -> trojan(link)
            link.startsWith("ss://", true) -> shadowsocks(link)
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /** Menyiapkan konfigurasi akhir: inbound SOCKS lokal + sniffing, aturan geo dibuang. */
    fun prepare(json: String, socksPort: Int): String {
        val root = JSONObject(json)
        val inbound = JSONObject()
            .put("tag", "socks-in")
            .put("listen", "127.0.0.1")
            .put("port", socksPort)
            .put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
            .put(
                "sniffing", JSONObject().put("enabled", true)
                    .put("destOverride", JSONArray(listOf("http", "tls", "quic")))
                    .put("routeOnly", false)
            )
        root.put("inbounds", JSONArray().put(inbound))
        root.put("log", JSONObject().put("loglevel", "warning"))
        val outs = root.optJSONArray("outbounds")
            ?: throw IllegalArgumentException("Konfigurasi tidak memiliki 'outbounds'")
        if ((0 until outs.length()).none { outs.getJSONObject(it).optString("protocol") in proxyProtocols })
            throw IllegalArgumentException("Tidak ada outbound vmess/vless/trojan/shadowsocks")
        // Outbound PERTAMA adalah jalur bawaan Xray: pastikan itu proxy, bukan
        // freedom/direct (config impor kadang menaruh direct di depan sehingga
        // lalu lintas lolos langsung / tidak lewat server sama sekali).
        val firstProxy = (0 until outs.length()).first {
            outs.getJSONObject(it).optString("protocol") in proxyProtocols
        }
        if (firstProxy > 0) {
            val rebuilt = JSONArray().put(outs.getJSONObject(firstProxy))
            for (i in 0 until outs.length()) if (i != firstProxy) rebuilt.put(outs.get(i))
            root.put("outbounds", rebuilt)
        }
        // DNS bawaan config yang menyebut geoip/geosite membuat Xray gagal start
        // (berkas geo tidak disertakan): buang seksi dns seperti itu.
        root.optJSONObject("dns")?.let { dns ->
            val txt = dns.toString()
            if (txt.contains("geoip:") || txt.contains("geosite:")) {
                root.remove("dns")
                LogBus.add("DNS geoip/geosite dari config dibuang — berkas geo tidak disertakan agar APK kecil")
            }
        }
        stripGeoRules(root)
        return root.toString()
    }

    /** Berkas geoip/geosite tidak disertakan (ukuran kecil): aturan yang memakainya membuat Xray gagal start, jadi dibuang. */
    private fun stripGeoRules(root: JSONObject) {
        val routing = root.optJSONObject("routing") ?: return
        val rules = routing.optJSONArray("rules") ?: return
        val kept = JSONArray()
        var dropped = 0
        for (i in 0 until rules.length()) {
            val r = rules.optJSONObject(i)
            val txt = r?.toString().orEmpty()
            if (txt.contains("geoip:") || txt.contains("geosite:") || txt.contains("\"geoip\"") || txt.contains("\"geosite\"")) dropped++
            else if (r != null) kept.put(r)
        }
        if (dropped > 0) {
            routing.put("rules", kept)
            LogBus.add("Aturan geoip/geosite dibuang ($dropped) — berkas geo tidak disertakan agar APK kecil")
        }
    }

    // ---- Editor formulir ---------------------------------------------------------------------

    data class Form(
        val proto: String = "vless", val address: String = "", val port: Int = 443, val id: String = "",
        val net: String = "ws", val sec: String = "tls", val sni: String = "", val path: String = "/",
        val host: String = "", val insecure: Boolean = false, val alpn: String = "", val fp: String = "",
        val alterId: Int = 0, val cipher: String = "auto"
    )

    private val formProtocols = setOf("vmess", "vless", "trojan")

    private fun firstProxyIndex(outs: JSONArray?): Int {
        if (outs == null) return -1
        for (i in 0 until outs.length()) if (outs.getJSONObject(i).optString("protocol") in formProtocols) return i
        return -1
    }

    /** Membaca outbound proxy pertama (vmess/vless/trojan) menjadi isian formulir; null bila tidak ada/tidak didukung. */
    fun toForm(json: String): Form? = try {
        val outs = JSONObject(json).optJSONArray("outbounds")
        val ob = outs!!.getJSONObject(firstProxyIndex(outs).also { if (it < 0) throw IllegalStateException() })
        val proto = ob.getString("protocol")
        val settings = ob.getJSONObject("settings")
        var f = Form(proto = proto)
        if (proto == "trojan") {
            val sv = settings.getJSONArray("servers").getJSONObject(0)
            f = f.copy(address = sv.optString("address"), port = sv.optInt("port", 443), id = sv.optString("password"))
        } else {
            val sv = settings.getJSONArray("vnext").getJSONObject(0)
            val u = sv.getJSONArray("users").getJSONObject(0)
            f = f.copy(
                address = sv.optString("address"), port = sv.optInt("port", 443), id = u.optString("id"),
                alterId = u.optInt("alterId", 0), cipher = u.optString("security", "auto").ifEmpty { "auto" }
            )
        }
        val ss = ob.optJSONObject("streamSettings") ?: JSONObject()
        val net = ss.optString("network", "tcp").ifEmpty { "tcp" }
        var path = ""
        var host = ""
        when (net) {
            "ws" -> ss.optJSONObject("wsSettings")?.let { path = it.optString("path"); host = it.optJSONObject("headers")?.optString("Host").orEmpty() }
            "grpc" -> path = ss.optJSONObject("grpcSettings")?.optString("serviceName").orEmpty()
            "httpupgrade" -> ss.optJSONObject("httpupgradeSettings")?.let { path = it.optString("path"); host = it.optString("host") }
            "xhttp" -> ss.optJSONObject("xhttpSettings")?.let { path = it.optString("path"); host = it.optString("host") }
            "http" -> ss.optJSONObject("httpSettings")?.let { path = it.optString("path"); host = it.optJSONArray("host")?.optString(0).orEmpty() }
        }
        val sec = ss.optString("security", "none").ifEmpty { "none" }
        val tls = ss.optJSONObject("tlsSettings")
        f.copy(
            net = net, path = path, host = host, sec = sec,
            sni = tls?.optString("serverName").orEmpty(),
            insecure = tls?.optBoolean("allowInsecure", false) ?: false,
            alpn = tls?.optJSONArray("alpn")?.let { a -> (0 until a.length()).joinToString(",") { a.getString(it) } }.orEmpty(),
            fp = tls?.optString("fingerprint").orEmpty()
        )
    } catch (e: Exception) {
        null
    }

    /** Menulis isian formulir ke outbound proxy pertama; bagian lain JSON (routing, dns, dll) dipertahankan. */
    fun applyForm(json: String, f: Form): String {
        val root = try { JSONObject(json) } catch (e: Exception) { JSONObject(wrap(JSONObject().put("protocol", "freedom"))) }
        val outs = root.optJSONArray("outbounds") ?: JSONArray().also { root.put("outbounds", it) }
        val idx = firstProxyIndex(outs)
        val old = if (idx >= 0) outs.getJSONObject(idx) else null
        val oldUser = old?.optJSONObject("settings")?.optJSONArray("vnext")?.optJSONObject(0)?.optJSONArray("users")?.optJSONObject(0)
        val ob = JSONObject().put("tag", old?.optString("tag")?.ifEmpty { "proxy" } ?: "proxy").put("protocol", f.proto)
        if (f.proto == "trojan") {
            val server = JSONObject().put("address", f.address).put("port", f.port).put("password", f.id)
            ob.put("settings", JSONObject().put("servers", JSONArray().put(server)))
        } else {
            val user = JSONObject().put("id", f.id)
            if (f.proto == "vmess") {
                user.put("alterId", f.alterId).put("security", f.cipher.ifEmpty { "auto" })
            } else {
                user.put("encryption", "none")
                oldUser?.optString("flow")?.takeIf { it.isNotEmpty() }?.let { user.put("flow", it) }
            }
            ob.put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(JSONObject().put("address", f.address).put("port", f.port).put("users", JSONArray().put(user)))
                )
            )
        }
        if (f.sec == "reality" && old?.optJSONObject("streamSettings") != null) {
            // Reality tidak bisa diedit lewat formulir; pertahankan pengaturan aslinya
            ob.put("streamSettings", old.getJSONObject("streamSettings"))
        } else {
            val ss = stream(f.net, f.sec, f.host, f.path, f.sni, f.alpn, f.fp, "", emptyMap(), f.address)
            if (f.insecure) ss.optJSONObject("tlsSettings")?.put("allowInsecure", true)
            ob.put("streamSettings", ss)
        }
        if (idx >= 0) outs.put(idx, ob) else {
            val rebuilt = JSONArray().put(ob)
            for (i in 0 until outs.length()) rebuilt.put(outs.get(i))
            root.put("outbounds", rebuilt)
        }
        return root.toString(2)
    }

    // ---- Importer -------------------------------------------------------------------------

    private fun b64(s: String): String {
        var t = s.trim().replace('-', '+').replace('_', '/').replace("\n", "").replace("\r", "")
        while (t.length % 4 != 0) t += "="
        return String(Base64.decode(t, Base64.DEFAULT), Charsets.UTF_8)
    }

    private fun dec(s: String): String = try {
        java.net.URLDecoder.decode(s, "UTF-8")
    } catch (e: Exception) {
        s
    }

    private fun wrap(proxy: JSONObject): String = JSONObject()
        .put("log", JSONObject().put("loglevel", "warning"))
        .put("inbounds", JSONArray())
        .put(
            "outbounds",
            JSONArray()
                .put(proxy)
                .put(JSONObject().put("protocol", "freedom").put("tag", "direct"))
                .put(JSONObject().put("protocol", "blackhole").put("tag", "block"))
        )
        .toString(2)

    private fun stream(
        net: String, sec: String, host: String, path: String, sni: String,
        alpn: String, fp: String, headerType: String, extra: Map<String, String>, address: String
    ): JSONObject {
        val n = when (net) {
            "", "tcp" -> "tcp"
            "h2", "http" -> "http"
            "splithttp", "xhttp" -> "xhttp"
            else -> net
        }
        val ss = JSONObject().put("network", n)
        val p = path.ifEmpty { "/" }
        when (n) {
            "ws" -> {
                val ws = JSONObject().put("path", p)
                if (host.isNotEmpty()) ws.put("headers", JSONObject().put("Host", host))
                ss.put("wsSettings", ws)
            }
            "grpc" -> ss.put("grpcSettings", JSONObject().put("serviceName", path).apply {
                    extra["authority"]?.takeIf { it.isNotEmpty() }?.let { put("authority", it) }
                    if (extra["mode"] == "multi") put("multiMode", true)
                })
            "httpupgrade" -> ss.put("httpupgradeSettings", JSONObject().put("path", p).put("host", host))
            "xhttp" -> ss.put("xhttpSettings", JSONObject().put("path", p).put("host", host))
            "http" -> ss.put(
                "httpSettings",
                JSONObject().put("path", p).put("host", JSONArray().also { if (host.isNotEmpty()) it.put(host) })
            )
            "tcp" -> if (headerType == "http") {
                val req = JSONObject()
                    .put("path", JSONArray().put(p))
                    .put("headers", JSONObject().put("Host", JSONArray().put(host)))
                ss.put("tcpSettings", JSONObject().put("header", JSONObject().put("type", "http").put("request", req)))
            }
        }
        when (sec) {
            "tls" -> {
                val tls = JSONObject()
                    .put("serverName", sni.ifEmpty { host.ifEmpty { address } })
                // allowInsecure hanya ditulis bila memang diminta link (Xray baru
                // memperingatkan/menolak field ini; false tidak perlu ditulis).
                if (extra["allowInsecure"] == "1" || extra["allowInsecure"] == "true" || extra["insecure"] == "1") {
                    tls.put("allowInsecure", true)
                }
                if (alpn.isNotEmpty()) tls.put("alpn", JSONArray(alpn.split(',')))
                if (fp.isNotEmpty()) tls.put("fingerprint", fp)
                ss.put("security", "tls").put("tlsSettings", tls)
            }
            "reality" -> {
                val r = JSONObject()
                    .put("serverName", sni)
                    .put("fingerprint", fp.ifEmpty { "chrome" })
                    .put("publicKey", extra["pbk"] ?: "")
                    .put("shortId", extra["sid"] ?: "")
                    .put("spiderX", extra["spx"] ?: "")
                ss.put("security", "reality").put("realitySettings", r)
            }
        }
        return ss
    }

    private fun vmess(link: String): Pair<String, String> {
        val j = JSONObject(b64(link.substring(8)))
        val add = j.optString("add")
        val port = j.optString("port").toInt()
        val user = JSONObject()
            .put("id", j.optString("id"))
            .put("alterId", j.optString("aid", "0").toIntOrNull() ?: 0)
            .put("security", j.optString("scy").ifEmpty { "auto" })
        val ob = JSONObject()
            .put("tag", "proxy")
            .put("protocol", "vmess")
            .put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(JSONObject().put("address", add).put("port", port).put("users", JSONArray().put(user)))
                )
            )
            .put(
                "streamSettings",
                stream(
                    j.optString("net"), j.optString("tls"), j.optString("host"), j.optString("path"),
                    j.optString("sni"), j.optString("alpn"), j.optString("fp"), j.optString("type"),
                    mapOf("allowInsecure" to j.optString("allowInsecure")), add
                )
            )
        return j.optString("ps", "vmess").ifEmpty { "vmess" } to wrap(ob)
    }

    private fun queryMap(u: Uri): Map<String, String> =
        u.queryParameterNames.associateWith { u.getQueryParameter(it) ?: "" }

    private fun vless(link: String): Pair<String, String> {
        val u = Uri.parse(link)
        val q = queryMap(u)
        val host = u.host ?: throw IllegalArgumentException("host kosong")
        val port = if (u.port > 0) u.port else 443
        val user = JSONObject()
            .put("id", u.userInfo ?: "")
            .put("encryption", q["encryption"] ?: "none")
        q["flow"]?.takeIf { it.isNotEmpty() }?.let { user.put("flow", it) }
        val ob = JSONObject()
            .put("tag", "proxy")
            .put("protocol", "vless")
            .put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(JSONObject().put("address", host).put("port", port).put("users", JSONArray().put(user)))
                )
            )
            .put(
                "streamSettings",
                stream(
                    q["type"] ?: "tcp", q["security"] ?: "none", q["host"] ?: "", q["path"] ?: q["serviceName"] ?: "",
                    q["sni"] ?: "", q["alpn"] ?: "", q["fp"] ?: "", q["headerType"] ?: "", q, host
                )
            )
        return dec(u.fragment ?: "vless").ifBlank { "vless" } to wrap(ob)
    }

    private fun trojan(link: String): Pair<String, String> {
        val u = Uri.parse(link)
        val q = queryMap(u)
        val host = u.host ?: throw IllegalArgumentException("host kosong")
        val port = if (u.port > 0) u.port else 443
        val server = JSONObject().put("address", host).put("port", port).put("password", u.userInfo ?: "")
        val ob = JSONObject()
            .put("tag", "proxy")
            .put("protocol", "trojan")
            .put("settings", JSONObject().put("servers", JSONArray().put(server)))
            .put(
                "streamSettings",
                stream(
                    q["type"] ?: "tcp", q["security"] ?: "tls", q["host"] ?: "", q["path"] ?: q["serviceName"] ?: "",
                    q["sni"] ?: "", q["alpn"] ?: "", q["fp"] ?: "", q["headerType"] ?: "", q, host
                )
            )
        return dec(u.fragment ?: "trojan").ifBlank { "trojan" } to wrap(ob)
    }

    private fun shadowsocks(link: String): Pair<String, String> {
        val name = dec(link.substringAfter('#', "ss")).ifBlank { "ss" }
        val body = link.substring(5).substringBefore('#')
        val (userInfo, hostPort) = if (body.contains('@')) {
            body.substringBeforeLast('@') to body.substringAfterLast('@')
        } else {
            val d = b64(body)
            d.substringBeforeLast('@') to d.substringAfterLast('@')
        }
        val creds = if (userInfo.contains(':')) dec(userInfo) else b64(dec(userInfo))
        val hp = hostPort.substringBefore('/').substringBefore('?')
        val host = hp.substringBeforeLast(':').trim('[', ']')
        val port = hp.substringAfterLast(':').toInt()
        val server = JSONObject()
            .put("address", host).put("port", port)
            .put("method", creds.substringBefore(':')).put("password", creds.substringAfter(':'))
        val ob = JSONObject()
            .put("tag", "proxy")
            .put("protocol", "shadowsocks")
            .put("settings", JSONObject().put("servers", JSONArray().put(server)))
        return name to wrap(ob)
    }
}
