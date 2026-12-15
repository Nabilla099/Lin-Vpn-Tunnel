package com.linvpn.app.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Log aplikasi. Pesan dikumpulkan dulu lalu digabung per ~120 ms supaya UI
 * tidak di-recompose ratusan kali per detik saat log ramai.
 */
object LogBus {
    /** html != null = log server SSH: dirender berwarna sebagai satu kartu, text = versi bersihnya. */
    data class Line(val time: String, val text: String, val html: String? = null)

    private val _lines = MutableStateFlow<List<Line>>(emptyList())
    val lines: StateFlow<List<Line>> = _lines.asStateFlow()

    @Volatile
    var maxLines = 500

    private val queue = Channel<Line>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val fmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    }

    init {
        scope.launch {
            while (true) {
                val first = queue.receive()
                delay(120)
                val batch = ArrayList<Line>()
                batch.add(first)
                while (true) {
                    val n = queue.tryReceive().getOrNull() ?: break
                    batch.add(n)
                }
                _lines.update { old ->
                    val merged = old + batch
                    val cap = maxLines.coerceAtLeast(50)
                    if (merged.size > cap) merged.subList(merged.size - cap, merged.size).toList() else merged
                }
            }
        }
    }

    @Volatile private var lastServerClean: String = ""
    @Volatile private var lastServerAt: Long = 0

    fun add(msg: String) {
        // Pesan server yang berisi HTML jangan dipecah jadi tag mentah per baris.
        if (Banner.hasHtml(msg)) { addServer(msg); return }
        val t = fmt.get()!!.format(Date())
        for (raw in msg.split('\n')) {
            val s = raw.trimEnd('\r')
            if (s.isNotBlank()) queue.trySend(Line(t, s))
        }
    }

    /** Log server dari akun SSH: satu entri kartu HTML rapi, bukan belasan baris tag. */
    fun addServer(rawHtml: String) {
        val clean = Banner.clean(rawHtml)
        if (clean.isBlank()) return
        val now = System.currentTimeMillis()
        // Banner yang sama dikirim ulang server (auth + keyboard-interactive) cukup sekali.
        if (clean == lastServerClean && now - lastServerAt < 15_000) return
        lastServerClean = clean; lastServerAt = now
        val t = fmt.get()!!.format(Date())
        queue.trySend(Line(t, "Pesan dari server:\n$clean", rawHtml.trim()))
    }

    fun clear() {
        _lines.value = emptyList()
        lastServerClean = ""; lastServerAt = 0
    }

    /** Salin/bagikan: selalu teks bersih tanpa HTML mentah. */
    fun asText(): String = _lines.value.joinToString("\n") { l ->
        if (l.html != null) "[${l.time}] " + l.text.replace("\n", "\n  ")
        else "[${l.time}] ${l.text}"
    }
}
