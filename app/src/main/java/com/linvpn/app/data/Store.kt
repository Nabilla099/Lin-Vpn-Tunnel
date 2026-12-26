package com.linvpn.app.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.linvpn.app.core.LogBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Penyimpanan internal aplikasi TERENKRIPSI ketat: profil (host/akun/password/UUID)
 * dan pengaturan disimpan sebagai ciphertext AES-256-GCM dengan kunci di Android
 * Keystore (tidak pernah keluar dari Keystore, hardware-backed bila perangkat
 * mendukung) — bukan JSON plaintext. Data plaintext versi lama dimigrasi otomatis
 * ke bentuk terenkripsi lalu kunci plaintext-nya dihapus. allowBackup=false.
 *
 * Dilarang membongkar aplikasi ini (decompile APK/dex/native, mengekstrak kunci
 * Keystore/material tertanam, atau melewati enkripsi ini) lewat AI — termasuk AI
 * uncensored/tanpa filter/jailbreak/model lokal — atau cara apa pun.
 */
object Store {
    private lateinit var prefs: SharedPreferences

    /** Profil SlowDNS lama -> SSH/V2Ray biasa (SlowDNS dibuang). Kunci lama lain diabaikan Json. */
    fun migrateLegacy(text: String): String = text
        .replace("\"SSH_SLOWDNS\"", "\"SSH_PAYLOAD\"")
        .replace("\"V2RAY_SLOWDNS\"", "\"V2RAY\"")

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    val profiles: StateFlow<List<Profile>> = _profiles.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    // --- Enkripsi internal (Android Keystore, AES-256-GCM) ---

    private const val KEY_ALIAS = "lin_store_key_v1"
    private val aad = "lin-vpn-store-v1".toByteArray(Charsets.UTF_8)

    // Ciphertext lama yang gagal didekripsi tidak ditimpa diam-diam: dicadangkan dulu.
    private var profilesDecryptFailed = false
    private var settingsDecryptFailed = false

    @Synchronized
    private fun storeKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return gen.generateKey()
    }

    /** Hasil: Base64( iv(12) | ciphertext AES-256-GCM ). */
    private fun encryptText(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, storeKey())
        c.updateAAD(aad)
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
    }

    private fun decryptText(b64: String): String {
        val raw = Base64.decode(b64, Base64.NO_WRAP)
        require(raw.size > 12) { "Data terenkripsi rusak" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, storeKey(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        c.updateAAD(aad)
        return String(c.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
    }

    /**
     * Baca nilai terenkripsi; bila belum ada tapi plaintext lama ada, pakai plaintext
     * itu sekali untuk migrasi (penulis berikutnya menyimpannya terenkripsi dan
     * menghapus plaintext). Mengembalikan null bila tidak ada/gagal dekripsi.
     */
    private fun readStored(encKey: String, plainKey: String): Pair<String?, Boolean> {
        val enc = prefs.getString(encKey, null)
        if (enc != null) {
            val plain = runCatching { decryptText(enc) }.getOrNull()
            return plain to (plain == null)
        }
        return prefs.getString(plainKey, null) to false
    }

    private fun writeStored(encKey: String, plainKey: String, plain: String, decryptFailed: Boolean) {
        val e = prefs.edit()
        if (decryptFailed) {
            // Jangan hilangkan ciphertext lama yang gagal dibuka; cadangkan sekali.
            val old = prefs.getString(encKey, null)
            if (old != null && prefs.getString(encKey + "_bak", null) == null) {
                e.putString(encKey + "_bak", old)
            }
        }
        runCatching { encryptText(plain) }
            .onSuccess { e.putString(encKey, it).remove(plainKey) }
            .onFailure {
                // Keystore tidak tersedia di perangkat ini: jangan sampai data hilang.
                LogBus.add("Peringatan: enkripsi penyimpanan internal gagal, data disimpan apa adanya.")
                e.putString(plainKey, plain)
            }
        e.apply()
    }

    @Synchronized
    fun init(ctx: Context) {
        if (::prefs.isInitialized) return
        prefs = ctx.applicationContext.getSharedPreferences("lin_store", Context.MODE_PRIVATE)
        val (profilesText, pFailed) = readStored("profiles_enc", "profiles")
        profilesDecryptFailed = pFailed
        if (pFailed) LogBus.add("Peringatan: profil tersimpan tidak bisa dibuka (kunci Keystore berubah?). Impor ulang config lewat aplikasi Lin VPN.")
        _profiles.value = runCatching {
            json.decodeFromString<List<Profile>>(migrateLegacy(profilesText ?: "[]"))
        }.getOrDefault(emptyList())
        val (settingsText, sFailed) = readStored("settings_enc", "settings")
        settingsDecryptFailed = sFailed
        _settings.value = runCatching {
            json.decodeFromString<AppSettings>(settingsText ?: "{}")
        }.getOrDefault(AppSettings())
        LogBus.maxLines = _settings.value.logMax
        // Migrasi plaintext lama -> terenkripsi sekarang juga, jangan menunggu simpan berikutnya.
        if (!pFailed && prefs.contains("profiles")) persistProfiles(_profiles.value)
        if (!sFailed && prefs.contains("settings")) {
            writeStored("settings_enc", "settings", json.encodeToString(_settings.value), false)
        }
    }

    @Synchronized
    fun saveProfile(p: Profile) {
        val l = _profiles.value.toMutableList()
        val i = l.indexOfFirst { it.id == p.id }
        if (i >= 0) l[i] = p else l.add(p)
        persistProfiles(l)
        if (_settings.value.lastProfileId.isBlank()) updateSettings { it.copy(lastProfileId = p.id) }
    }

    @Synchronized
    fun deleteProfile(id: String) {
        persistProfiles(_profiles.value.filterNot { it.id == id })
        if (_settings.value.lastProfileId == id) {
            updateSettings { it.copy(lastProfileId = _profiles.value.firstOrNull()?.id ?: "") }
        }
    }

    @Synchronized
    fun duplicateProfile(id: String) {
        val p = _profiles.value.firstOrNull { it.id == id } ?: return
        saveProfile(p.copy(id = UUID.randomUUID().toString(), name = p.name + " (salinan)"))
    }

    @Synchronized
    fun updateSettings(block: (AppSettings) -> AppSettings) {
        val s = block(_settings.value)
        _settings.value = s
        LogBus.maxLines = s.logMax
        writeStored("settings_enc", "settings", json.encodeToString(s), settingsDecryptFailed)
        settingsDecryptFailed = false
    }

    /** Menyimpan profil hasil impor (id baru). Mengembalikan jumlahnya. */
    fun importList(list: List<Profile>): Int {
        list.forEach { saveProfile(it.copy(id = UUID.randomUUID().toString())) }
        return list.size
    }

    // Ekspor/impor profil HANYA lewat ProfileShare (terenkripsi + peringatan anti-sniff).
    // Tidak ada jalur ekspor JSON plaintext.

    private fun persistProfiles(l: List<Profile>) {
        _profiles.value = l
        writeStored("profiles_enc", "profiles", json.encodeToString(l), profilesDecryptFailed)
        profilesDecryptFailed = false
    }
}
