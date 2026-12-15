package com.linvpn.app.core

/**
 * Membersihkan banner server SSH yang sering berisi HTML mentah
 * (<font color=...><b>...</b></font><br> dst) menjadi teks polos yang enak dibaca di log.
 * Popup tetap memakai HTML asli agar warnanya tampil (HtmlText).
 */
object Banner {
    private val br = Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>")
    private val tag = Regex("<[^>]+>")
    private val spaces = Regex("[ \\t\\u00A0]+")

    fun clean(raw: String): String {
        var t = raw.replace(br, "\n").replace(tag, "")
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        val lines = t.lineSequence()
            .map { spaces.replace(it, " ").trim() }
            // Buang baris hiasan murni (garis ▬▬▬, simbol berulang) dan baris kosong beruntun
            .filter { line -> line.isNotEmpty() && line.count { it.isLetterOrDigit() } >= 3 && line.count { it.isLetterOrDigit() } * 3 >= line.length }
            .toList()
        return lines.joinToString("\n").take(1200)
    }
}
