@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package com.linvpn.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import com.linvpn.app.core.Status
import com.linvpn.app.core.V2rayConfig
import com.linvpn.app.core.VpnState
import com.linvpn.app.data.Profile
import com.linvpn.app.data.ProfileType
import com.linvpn.app.data.Store

@Composable
fun ProfilesScreen(onEdit: (Profile?) -> Unit) {
    val profiles by Store.profiles.collectAsState()
    val settings by Store.settings.collectAsState()
    val status by VpnState.status.collectAsState()
    var deleting by remember { mutableStateOf<Profile?>(null) }
    var importing by remember { mutableStateOf(false) }
    var importingV2ray by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<List<Profile>?>(null) }
    if (importing) ImportDialog { importing = false }
    if (importingV2ray) ImportV2rayDialog { importingV2ray = false }
    exporting?.let { ExportDialog(it) { exporting = null } }

    Box(Modifier.fillMaxSize()) {
        if (profiles.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("Belum ada profil", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Lin Vpn hanya memakai SSH dan V2Ray. Tambahkan akun SSH, atau impor link V2Ray (vmess/vless/trojan/ss).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = { importingV2ray = true }, modifier = Modifier.fillMaxWidth()) { Text("Impor link V2Ray") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { onEdit(Profile(name = "SSH baru")) }, modifier = Modifier.fillMaxWidth()) { Text("Tambah akun SSH") }
                TextButton(onClick = { importing = true }) { Text("Impor dari berkas / tautan lin-vpn") }
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Profil", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "SSH & V2Ray · ${profiles.size} profil",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { importingV2ray = true }) { Text("Impor link V2Ray") }
                            OutlinedButton(onClick = { onEdit(Profile(name = "SSH baru")) }) { Text("+ SSH") }
                            OutlinedButton(onClick = { onEdit(Profile(name = "V2Ray baru", type = ProfileType.V2RAY)) }) { Text("+ V2Ray") }
                            TextButton(onClick = { importing = true }) { Text("Impor berkas") }
                            TextButton(onClick = { exporting = profiles }) { Text("Ekspor semua") }
                        }
                    }
                }
                items(profiles, key = { it.id }) { p ->
                    val selected = (settings.lastProfileId.ifBlank { profiles.first().id }) == p.id
                    ProfileCard(
                        p, selected, status != Status.IDLE && status != Status.FAILED,
                        onSelect = { Store.updateSettings { it.copy(lastProfileId = p.id) } },
                        onEdit = { onEdit(p) },
                        onExport = { exporting = listOf(p) },
                        onDuplicate = { Store.duplicateProfile(p.id) },
                        onDelete = { deleting = p }
                    )
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { onEdit(null) },
            icon = { Icon(Icons.Default.Add, contentDescription = null) },
            text = { Text("Tambah profil") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
        )
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Hapus profil?") },
            text = { Text("\"${p.name}\" akan dihapus permanen.") },
            confirmButton = {
                TextButton(onClick = {
                    Store.deleteProfile(p.id)
                    deleting = null
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Batal") } }
        )
    }
}

@Composable
private fun ProfileCard(
    p: Profile, selected: Boolean, busy: Boolean,
    onSelect: () -> Unit, onEdit: () -> Unit, onExport: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().clickable(enabled = !busy, onClick = onSelect),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = onSelect, enabled = !busy)
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(p.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(p.type.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(p.summary(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Menu") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!p.locked) {
                        DropdownMenuItem(text = { Text("Ubah") }, onClick = { menu = false; onEdit() })
                        DropdownMenuItem(text = { Text("Duplikat") }, onClick = { menu = false; onDuplicate() })
                        DropdownMenuItem(text = { Text("Ekspor…") }, onClick = { menu = false; onExport() })
                    }
                    DropdownMenuItem(text = { Text("Hapus") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

// ---- Editor ------------------------------------------------------------------------------------

private fun validate(p: Profile): String? {
    if (p.name.isBlank()) return "Nama profil wajib diisi"
    if (p.type.isSsh) {
        if (p.username.isBlank()) return "Username SSH wajib diisi"
        if (p.privateKey.isBlank() && p.password.isEmpty()) return "Isi password atau private key"
    }
    if (p.type == ProfileType.SSH_PAYLOAD || p.type == ProfileType.SSH_TLS) {
        if (p.host.isBlank()) return "Host SSH wajib diisi"
        if (p.port !in 1..65535) return "Port SSH tidak valid"
        if ((p.proxyHost.isBlank()) != (p.proxyPort == 0)) return "Proxy: isi host dan port, atau kosongkan keduanya"
    }
    if (p.type.isV2ray) {
        if (p.v2rayConfig.isBlank()) return "Konfigurasi V2Ray kosong"
        try {
            V2rayConfig.prepare(p.v2rayConfig, 1080)
        } catch (e: Exception) {
            return "Konfigurasi V2Ray tidak valid: ${e.message}"
        }
    }
    return null
}

@Composable
fun ProfileEditor(initial: Profile, onClose: () -> Unit) {
    var p by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    var showPass by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    var formMode by remember { mutableStateOf(true) }
    var formVer by remember { mutableStateOf(0) }
    BackHandler(onBack = onClose)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Default.ArrowBack, contentDescription = "Kembali") }
                Text(
                    if (Store.profiles.value.any { it.id == initial.id }) "Ubah profil" else "Profil baru",
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f)
                )
                Button(onClick = {
                    val e = validate(p)
                    if (e != null) {
                        error = e
                    } else {
                        Store.saveProfile(p.copy(host = p.host.trim(), username = p.username.trim()))
                        onClose()
                    }
                }) { Text("Simpan") }
                Spacer(Modifier.padding(4.dp))
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                    SectionCard("Umum") {
                        OutlinedTextField(
                            value = p.name, onValueChange = { p = p.copy(name = it) },
                            label = { Text("Nama profil") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                    }
                    SectionCard("Metode") {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = p.type.isSsh,
                                onClick = { if (!p.type.isSsh) p = p.copy(type = ProfileType.SSH_PAYLOAD, port = if (p.port == 443) 80 else p.port) },
                                label = { Text("SSH") }
                            )
                            FilterChip(
                                selected = p.type.isV2ray,
                                onClick = { if (!p.type.isV2ray) p = p.copy(type = ProfileType.V2RAY) },
                                label = { Text("V2Ray") }
                            )
                        }
                        if (p.type.isSsh) {
                            Text(
                                "Mode SSH",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = p.type == ProfileType.SSH_PAYLOAD,
                                    onClick = {
                                        var np = p.copy(type = ProfileType.SSH_PAYLOAD)
                                        if (p.port == 443) np = np.copy(port = 80)
                                        p = np
                                    },
                                    label = { Text("Payload / WebSocket") }
                                )
                                FilterChip(
                                    selected = p.type == ProfileType.SSH_TLS,
                                    onClick = {
                                        var np = p.copy(type = ProfileType.SSH_TLS)
                                        if (p.port == 80) np = np.copy(port = 443)
                                        p = np
                                    },
                                    label = { Text("TLS") }
                                )
                            }
                        }
                    }

                    if (p.type.isSsh) {
                        SectionCard("Akun SSH") {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = p.host, onValueChange = { p = p.copy(host = it) },
                                    label = { Text("Host / IP server") }, singleLine = true, modifier = Modifier.weight(1f)
                                )
                                NumField("Port", p.port, { p = p.copy(port = it) }, Modifier.weight(0.45f))
                            }
                            OutlinedTextField(
                                value = p.username, onValueChange = { p = p.copy(username = it) },
                                label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = p.password, onValueChange = { p = p.copy(password = it) },
                                label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = { TextButton(onClick = { showPass = !showPass }) { Text(if (showPass) "Sembunyi" else "Lihat") } }
                            )
                            OutlinedTextField(
                                value = p.privateKey, onValueChange = { p = p.copy(privateKey = it) },
                                label = { Text("Private key (opsional)") }, minLines = 2, maxLines = 6,
                                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    if (p.type == ProfileType.SSH_PAYLOAD || p.type == ProfileType.SSH_TLS) {
                        SectionCard(if (p.type == ProfileType.SSH_TLS) "TLS & Payload" else "Payload") {
                            if (p.type == ProfileType.SSH_TLS) {
                                OutlinedTextField(
                                    value = p.sni, onValueChange = { p = p.copy(sni = it) },
                                    label = { Text("SNI (opsional)") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                                )
                            }
                            OutlinedTextField(
                                value = p.payload, onValueChange = { p = p.copy(payload = it) },
                                label = { Text(if (p.type == ProfileType.SSH_TLS) "Payload (opsional)" else "Payload (kosongkan untuk langsung)") },
                                placeholder = { Text("GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]") },
                                minLines = 3, maxLines = 8,
                                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                "Placeholder: [crlf] [host] [port] [host_port] [ua] [rotate=a;b] [split] [delay_split]",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = p.proxyHost, onValueChange = { p = p.copy(proxyHost = it) },
                                    label = { Text("Proxy HTTP (opsional)") }, singleLine = true, modifier = Modifier.weight(1f)
                                )
                                NumField("Port", p.proxyPort, { p = p.copy(proxyPort = it) }, Modifier.weight(0.45f))
                            }
                        }
                    }

                    if (p.type.isV2ray) {
                        SectionCard("Konfigurasi V2Ray") {
                            var linkText by remember { mutableStateOf("") }
                            OutlinedTextField(
                                value = linkText, onValueChange = { linkText = it },
                                label = { Text("Tempel link vmess/vless/trojan/ss") },
                                placeholder = { Text("vless://…  ·  vmess://…  ·  trojan://…  ·  ss://…") },
                                minLines = 1, maxLines = 3, modifier = Modifier.fillMaxWidth()
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    val r = V2rayConfig.importText(linkText)
                                    if (r == null) {
                                        Toast.makeText(ctx, "Link tidak dikenali — periksa vmess/vless/trojan/ss-nya", Toast.LENGTH_LONG).show()
                                    } else {
                                        p = p.copy(v2rayConfig = r.second, name = if (p.name in listOf("Profil baru", "V2Ray baru")) r.first else p.name)
                                        linkText = ""
                                        formVer++
                                        Toast.makeText(ctx, "Link V2Ray terimpor: ${r.first}", Toast.LENGTH_SHORT).show()
                                    }
                                }) { Text("Impor link ini") }
                                OutlinedButton(onClick = { linkText = clip.getText()?.text.orEmpty().trim() }) { Text("Tempel dari clipboard") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = formMode, onClick = { formMode = true; formVer++ }, label = { Text("Formulir") })
                                FilterChip(selected = !formMode, onClick = { formMode = false }, label = { Text("JSON") })
                            }
                            if (formMode) {
                                val parsed = remember(formVer) { V2rayConfig.toForm(p.v2rayConfig) }
                                var form by remember(formVer) { mutableStateOf(parsed ?: V2rayConfig.Form()) }
                                if (parsed == null && p.v2rayConfig.isNotBlank()) {
                                    Text(
                                        "Konfigurasi ini tidak punya outbound vmess/vless/trojan yang bisa dibaca formulir; mengubah isian akan menggantinya. Gunakan mode JSON untuk menyunting apa adanya.",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
                                    )
                                }
                                androidx.compose.runtime.key(formVer) {
                                    V2rayForm(form) { nf ->
                                        form = nf
                                        p = p.copy(v2rayConfig = V2rayConfig.applyForm(p.v2rayConfig, nf))
                                    }
                                }
                            } else OutlinedTextField(
                                value = p.v2rayConfig, onValueChange = { p = p.copy(v2rayConfig = it) },
                                label = { Text("JSON konfigurasi") }, minLines = 10, maxLines = 24,
                                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    val text = clip.getText()?.text ?: ""
                                    val r = V2rayConfig.importText(text)
                                    if (r == null) {
                                        Toast.makeText(ctx, "Clipboard bukan tautan vmess/vless/trojan/ss atau JSON valid", Toast.LENGTH_LONG).show()
                                    } else {
                                        p = p.copy(v2rayConfig = r.second, name = if (p.name == "Profil baru") r.first else p.name)
                                        formVer++
                                    }
                                }) { Text("Impor dari clipboard") }
                                OutlinedButton(onClick = { p = p.copy(v2rayConfig = V2rayConfig.template()); formVer++ }) { Text("Contoh") }
                                OutlinedButton(onClick = {
                                    val r = V2rayConfig.pretty(p.v2rayConfig)
                                    if (r == null) Toast.makeText(ctx, "JSON tidak valid", Toast.LENGTH_SHORT).show() else { p = p.copy(v2rayConfig = r); formVer++ }
                                }) { Text("Rapikan") }
                            }
                            Text(
                                "Inbound SOCKS diatur otomatis. Aturan geoip/geosite dibuang otomatis (berkas geo tidak disertakan agar APK kecil). Saat connect, koneksi diuji nyata — bila server tidak menjawab, status jadi Gagal.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    SectionCard("Catatan") {
                        OutlinedTextField(
                            value = p.note, onValueChange = { p = p.copy(note = it) },
                            label = { Text("Catatan (HTML/CSS)") },
                            supportingText = { Text("Contoh: <b style=\"color:#e91e63\">Promo</b> <span style=\"color:#2e7d32\">aktif</span>") },
                            minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth()
                        )
                        if (p.note.isNotBlank()) HtmlText(p.note, Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(24.dp).navigationBarsPadding())
                }
            }
        }
    }
}

/** Dialog impor link V2Ray: tempel satu/banyak link (vmess/vless/trojan/ss) atau JSON/subscription base64. */
@Composable
fun ImportV2rayDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Impor link V2Ray") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Tempel link vmess://, vless://, trojan://, atau ss:// — boleh banyak sekaligus (satu per baris), JSON lengkap, atau teks subscription base64.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text, onValueChange = { text = it; error = null },
                    label = { Text("Link V2Ray") }, minLines = 3, maxLines = 8,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(onClick = { text = clip.getText()?.text.orEmpty().trim(); error = null }) {
                    Text("Tempel dari clipboard")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(enabled = text.isNotBlank(), onClick = {
                val list = V2rayConfig.importLinks(text)
                if (list.isEmpty()) {
                    error = "Tidak ada link vmess/vless/trojan/ss yang valid di teks itu."
                } else {
                    val profiles = list.map { (name, cfg) ->
                        Profile(name = name.ifBlank { "V2Ray" }, type = ProfileType.V2RAY, v2rayConfig = cfg)
                    }
                    Store.importList(profiles)
                    Store.profiles.value.lastOrNull()?.let { last ->
                        Store.updateSettings { it.copy(lastProfileId = last.id) }
                    }
                    Toast.makeText(ctx, "${profiles.size} profil V2Ray diimpor", Toast.LENGTH_SHORT).show()
                    onDismiss()
                }
            }) { Text("Impor") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}
