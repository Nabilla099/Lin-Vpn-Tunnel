package com.linvpn.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.linvpn.app.core.Banner
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale

fun fmtBytes(b: Long): String {
    val u = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = b.toDouble()
    var i = 0
    while (v >= 1024 && i < u.size - 1) {
        v /= 1024
        i++
    }
    return if (i == 0) "$b B" else String.format(Locale.US, "%.1f %s", v, u[i])
}

fun fmtSpeed(bps: Long): String = fmtBytes(bps) + "/s"

fun fmtDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
fun <T> DropdownField(
    label: String,
    valueLabel: String,
    options: List<Pair<String, T>>,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedTextField(
            value = valueLabel,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
            modifier = Modifier.fillMaxWidth()
        )
        Box(Modifier.matchParentSize().clickable { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (text, value) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    }
                )
            }
        }
    }
}

@Composable
fun NumField(label: String, value: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    var t by remember { mutableStateOf(if (value == 0) "" else value.toString()) }
    OutlinedTextField(
        value = t,
        onValueChange = { s ->
            val d = s.filter { it.isDigit() }.take(6)
            t = d
            onChange(d.toIntOrNull() ?: 0)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier
    )
}

// ---- Baris pengaturan -----------------------------------------------------------------------

@Composable
fun SettingSwitch(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun SettingItem(title: String, value: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (value.isNotEmpty()) {
            Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun SettingGroup(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        Card(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) { Column { content() } }
    }
}

@Composable
fun SettingDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

@Composable
fun NumberDialog(
    title: String, hint: String, value: Int, min: Int, max: Int,
    onDismiss: () -> Unit, onConfirm: (Int) -> Unit
) {
    var t by remember { mutableStateOf(value.toString()) }
    val n = t.toIntOrNull()
    val ok = n != null && n in min..max
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = t,
                    onValueChange = { t = it.filter { c -> c.isDigit() }.take(6) },
                    singleLine = true,
                    isError = !ok,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = { Text(if (hint.isEmpty()) "Rentang $min–$max" else "$hint (rentang $min–$max)") }
                )
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { onConfirm(n!!) }) { Text("Simpan") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}

@Composable
fun TextDialog(
    title: String, value: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit
) {
    var t by remember { mutableStateOf(value) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = t, onValueChange = { t = it }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onConfirm(t.trim()) }) { Text("Simpan") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}

@Composable
fun ChoiceDialog(
    title: String, options: List<String>, selected: Int, onDismiss: () -> Unit, onSelect: (Int) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEachIndexed { i, o ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(i) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.RadioButton(selected = i == selected, onClick = { onSelect(i) })
                        Spacer(Modifier.height(0.dp))
                        Text(o, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Tutup") } }
    )
}


/**
 * Render HTML log server SSH / catatan penyedia dengan rapi:
 * warna <font color>, <b>/<i>/<u>, link <a href> bisa diklik, <br>/<p> jadi
 * baris baru, text-align:center dihormati, garis hias dibuang.
 * Warna server yang terlalu gelap di tema gelap (atau terlalu terang di tema
 * terang) disesuaikan supaya tetap terbaca, hue-nya dipertahankan.
 */
private fun readableColor(argb: Int, dark: Boolean): Color {
    var r = (argb shr 16) and 0xFF
    var g = (argb shr 8) and 0xFF
    var b = argb and 0xFF
    val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    if (dark && lum < 0.38) {
        val f = (0.38 - lum) / (1.0 - lum) * 0.85
        r += ((255 - r) * f).toInt(); g += ((255 - g) * f).toInt(); b += ((255 - b) * f).toInt()
    } else if (!dark && lum > 0.78) {
        val f = (lum - 0.78) / lum * 0.8
        r -= (r * f).toInt(); g -= (g * f).toInt(); b -= (b * f).toInt()
    }
    return Color(0xFF000000.toInt() or (r shl 16) or (g shl 8) or b)
}

fun htmlToAnnotated(html: String, dark: Boolean = false): androidx.compose.ui.text.AnnotatedString {
    val lines = Banner.parse(html)
    return buildAnnotatedString {
        lines.forEachIndexed { li, line ->
            val para = if (line.center) ParagraphStyle(textAlign = TextAlign.Center)
                       else ParagraphStyle(textAlign = TextAlign.Start)
            withStyle(para) {
                for (seg in line.segs) {
                    val style = SpanStyle(
                        color = seg.color?.let { readableColor(it, dark) } ?: Color.Unspecified,
                        background = seg.background?.let { Color(it) } ?: Color.Unspecified,
                        fontWeight = if (seg.bold) FontWeight.Bold else null,
                        fontStyle = if (seg.italic) FontStyle.Italic else null,
                        textDecoration = when {
                            seg.underline && seg.strike ->
                                TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                            seg.underline || seg.href != null -> TextDecoration.Underline
                            seg.strike -> TextDecoration.LineThrough
                            else -> null
                        }
                    )
                    if (seg.href != null) {
                        withLink(LinkAnnotation.Url(seg.href, TextLinkStyles(style = style))) {
                            append(seg.text)
                        }
                    } else {
                        withStyle(style) { append(seg.text) }
                    }
                }
                if (li < lines.lastIndex) append("\n")
            }
        }
    }
}

@Composable
fun HtmlText(
    html: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    fontSizeSp: Int = 14
) {
    val dark = isSystemInDarkTheme()
    val a = remember(html, dark) { htmlToAnnotated(html, dark) }
    Text(
        a,
        modifier,
        style = MaterialTheme.typography.bodyMedium.copy(
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp + 6).sp
        ),
        maxLines = maxLines
    )
}
