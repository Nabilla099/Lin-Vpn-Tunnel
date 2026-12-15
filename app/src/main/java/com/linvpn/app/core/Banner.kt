package com.linvpn.app.core

/**
 * Log/pesan server SSH (banner akun) hampir selalu HTML mentah, mis.
 * <font color="#00FF00"><b>BUAT AKUN GRATIS</b></font><br>
 * <p style="text-align:center"><font color='red'>NO SPAM</font><br>...
 *
 * Parser kecil ini mengubah HTML itu menjadi baris-baris rapi yang siap
 * dirender berwarna (warna, tebal, miring, garis bawah, link, rata tengah),
 * bukan ditampilkan sebagai tag mentah dan bukan pula dibuang warnanya.
 * Baris hiasan murni (garis ▬▬▬, simbol berulang), script/style, dan baris
 * kosong beruntun dibuang supaya log tidak berantakan.
 * [clean] menghasilkan teks polos rapi untuk salin/bagikan log.
 */
object Banner {

    data class Seg(
        val text: String,
        val color: Int? = null,
        val background: Int? = null,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val href: String? = null
    )

    data class Line(val segs: List<Seg>, val center: Boolean = false) {
        val plain: String get() = segs.joinToString("") { it.text }
    }

    private val tagRe = Regex("""<[^>]*>""")
    private val attrRe = Regex("""(?i)([a-z-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
    private val htmlHint = Regex("""(?i)<\s*/?\s*(font|br|b|strong|i|em|u|a|p|div|span|center|h[1-6]|li|hr)\b""")
    private val spaces = Regex("[ \\t\\u00A0\\u2000-\\u200B]+")

    fun hasHtml(raw: String): Boolean = htmlHint.containsMatchIn(raw)

    fun clean(raw: String): String =
        parse(raw).joinToString("\n") { it.plain }.trim().take(4000)

    fun links(raw: String): List<String> =
        parse(raw).flatMap { it.segs }.mapNotNull { it.href }.distinct()

    fun parse(raw: String): List<Line> {
        val lines = ArrayList<Line>()
        var cur = ArrayList<Seg>()
        var curCenter = false
        val colors = ArrayList<Int?>()
        val backgrounds = ArrayList<Int?>()
        val hrefs = ArrayList<String?>()
        var bold = 0
        var italic = 0
        var underline = 0
        var strike = 0
        var centerDepth = 0
        var skipTag: String? = null

        fun flush() {
            val segs = trimSegs(cur)
            if (segs.isNotEmpty()) {
                val plain = segs.joinToString("") { it.text }
                if (keepLine(plain)) lines.add(Line(segs, curCenter || centerDepth > 0))
            }
            cur = ArrayList()
            curCenter = centerDepth > 0
        }

        fun addText(chunk: String) {
            val decoded = decodeEntities(chunk)
            val parts = decoded.split('\n')
            for ((i, part) in parts.withIndex()) {
                if (i > 0) flush()
                val t = spaces.replace(part.replace("\r", ""), " ")
                if (t.isEmpty()) continue
                if (cur.isEmpty() && t.isBlank()) continue
                cur.add(
                    Seg(
                        text = t,
                        color = colors.lastOrNull { it != null },
                        background = backgrounds.lastOrNull { it != null },
                        bold = bold > 0,
                        italic = italic > 0,
                        underline = underline > 0,
                        strike = strike > 0,
                        href = hrefs.lastOrNull { it != null }
                    )
                )
            }
        }

        var pos = 0
        for (m in tagRe.findAll(raw)) {
            if (m.range.first > pos && skipTag == null) addText(raw.substring(pos, m.range.first))
            pos = m.range.last + 1
            val inside = m.value.removePrefix("<").removeSuffix(">").trim()
            val closing = inside.startsWith("/")
            val name = inside.removePrefix("/").takeWhile { it.isLetterOrDigit() }.lowercase()
            if (name.isEmpty()) continue
            if (skipTag != null) {
                if (closing && name == skipTag) skipTag = null
                continue
            }
            val attrs = HashMap<String, String>()
            for (a in attrRe.findAll(inside)) {
                attrs[a.groupValues[1].lowercase()] =
                    a.groupValues[2].ifEmpty { a.groupValues[3].ifEmpty { a.groupValues[4] } }
            }
            val style = attrs["style"]?.lowercase().orEmpty()
            fun styleVal(key: String): String? =
                Regex("""$key\s*:\s*([^;]+)""").find(style)?.groupValues?.get(1)?.trim()

            when (name) {
                "script", "style", "iframe", "object", "embed" -> if (!closing) skipTag = name
                "br", "hr" -> flush()
                "p", "div", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote" -> {
                    flush()
                    if (!closing && (style.contains("text-align:center") || style.contains("text-align: center") ||
                            attrs["align"]?.lowercase() == "center")
                    ) curCenter = true
                }
                "li" -> {
                    flush()
                    if (!closing) addText("• ")
                }
                "center" -> {
                    if (closing) {
                        flush(); if (centerDepth > 0) centerDepth--
                    } else {
                        flush(); centerDepth++; curCenter = true
                    }
                }
                "font", "span" -> {
                    if (closing) {
                        if (colors.isNotEmpty()) colors.removeAt(colors.lastIndex)
                        if (backgrounds.isNotEmpty()) backgrounds.removeAt(backgrounds.lastIndex)
                    } else {
                        colors.add(parseColor(attrs["color"] ?: styleVal("color")))
                        backgrounds.add(parseColor(attrs["bgcolor"] ?: styleVal("background-color") ?: styleVal("background")))
                        if (style.contains("font-weight:bold") || style.contains("font-weight: bold")) bold++
                        if (style.contains("font-style:italic") || style.contains("font-style: italic")) italic++
                    }
                }
                "b", "strong" -> bold = if (closing) maxOf(0, bold - 1) else bold + 1
                "i", "em" -> italic = if (closing) maxOf(0, italic - 1) else italic + 1
                "u" -> underline = if (closing) maxOf(0, underline - 1) else underline + 1
                "s", "strike", "del" -> strike = if (closing) maxOf(0, strike - 1) else strike + 1
                "a" -> {
                    if (closing) {
                        if (hrefs.isNotEmpty()) hrefs.removeAt(hrefs.lastIndex)
                    } else {
                        val href = attrs["href"]?.trim()
                        hrefs.add(
                            href?.takeIf {
                                it.startsWith("http://", true) || it.startsWith("https://", true)
                            }
                        )
                    }
                }
                "img" -> if (!closing) attrs["alt"]?.takeIf { it.isNotBlank() }?.let { addText(it) }
            }
        }
        if (pos < raw.length && skipTag == null) addText(raw.substring(pos))
        flush()
        return lines.take(80).map { line ->
            if (line.plain.length <= 300) line
            else Line(listOf(Seg(line.plain.take(300) + "…")), line.center)
        }
    }

    private fun trimSegs(segs: List<Seg>): List<Seg> {
        val out = segs.toMutableList()
        while (out.isNotEmpty()) {
            val t = out.first().text.trimStart()
            if (t.isEmpty()) out.removeAt(0) else { out[0] = out.first().copy(text = t); break }
        }
        while (out.isNotEmpty()) {
            val t = out.last().text.trimEnd()
            if (t.isEmpty()) out.removeAt(out.lastIndex) else { out[out.lastIndex] = out.last().copy(text = t); break }
        }
        return out.filter { it.text.isNotEmpty() }
    }

    private fun keepLine(plain: String): Boolean {
        val t = plain.trim()
        if (t.isEmpty()) return false
        val alnum = t.count { it.isLetterOrDigit() }
        if (alnum == 0) return false
        if (t.length > 12 && alnum * 3 < t.length) return false
        return true
    }

    private fun decodeEntities(s: String): String {
        var t = s
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&#39;", "'").replace("&copy;", "©").replace("&reg;", "®")
            .replace("&trade;", "™").replace("&hellip;", "…").replace("&mdash;", "—")
            .replace("&ndash;", "–").replace("&bull;", "•")
        t = Regex("""&#(\d+);""").replace(t) { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it in 32..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: ""
        }
        t = Regex("""&#[xX]([0-9a-fA-F]+);""").replace(t) { m ->
            m.groupValues[1].toIntOrNull(16)?.takeIf { it in 32..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: ""
        }
        return t
    }

    private val named = mapOf(
        "black" to 0xFF000000.toInt(), "white" to 0xFFFFFFFF.toInt(),
        "red" to 0xFFFF0000.toInt(), "green" to 0xFF008000.toInt(),
        "lime" to 0xFF00FF00.toInt(), "blue" to 0xFF0000FF.toInt(),
        "yellow" to 0xFFFFFF00.toInt(), "cyan" to 0xFF00FFFF.toInt(),
        "aqua" to 0xFF00FFFF.toInt(), "magenta" to 0xFFFF00FF.toInt(),
        "fuchsia" to 0xFFFF00FF.toInt(), "orange" to 0xFFFFA500.toInt(),
        "pink" to 0xFFFFC0CB.toInt(), "purple" to 0xFF800080.toInt(),
        "gray" to 0xFF808080.toInt(), "grey" to 0xFF808080.toInt(),
        "silver" to 0xFFC0C0C0.toInt(), "gold" to 0xFFFFD700.toInt(),
        "brown" to 0xFFA52A2A.toInt(), "navy" to 0xFF000080.toInt(),
        "teal" to 0xFF008080.toInt(), "maroon" to 0xFF800000.toInt(),
        "olive" to 0xFF808000.toInt()
    )

    fun parseColor(v: String?): Int? {
        val s = v?.trim()?.lowercase() ?: return null
        named[s]?.let { return it }
        if (s.startsWith("#")) {
            val hex = s.removePrefix("#")
            return try {
                when (hex.length) {
                    3 -> {
                        val r = hex[0].digitToInt(16) * 17
                        val g = hex[1].digitToInt(16) * 17
                        val b = hex[2].digitToInt(16) * 17
                        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    6 -> (0xFF shl 24) or hex.toInt(16)
                    8 -> hex.toLong(16).toInt()
                    else -> null
                }
            } catch (_: Exception) { null }
        }
        val rgb = Regex("""rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)""").find(s)
        if (rgb != null) {
            val (r, g, b) = rgb.destructured
            return (0xFF shl 24) or (r.toInt().coerceIn(0, 255) shl 16) or
                (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
        }
        return null
    }
}
