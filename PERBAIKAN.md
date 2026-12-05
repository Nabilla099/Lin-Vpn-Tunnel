# Perbaikan Lin Vpn — kenapa "sudah terkoneksi" tapi tidak jalan

## Diagnosis (dari log 2026-12-05 11:18 WIB)

Log menunjukkan urutan ini:

1. `Resolver: 45.90.28.34` — resolver kustom (NextDNS), UDP.
2. `Uji DNS 45.90.28.34:53: tidak ada balasan dalam 5 dtk` — **uji pra-penerbangan
   aplikasi sendiri sudah membuktikan resolver itu tidak menjawab dari jaringan ini**
   (UDP 53 ke resolver pihak ketiga kemungkinan diblokir/dijatuhkan operator, atau
   resolvernya memang tidak terjangkau). Ini bukan sekadar "lambat".
3. Aplikasi tetap memulai dnstt di atas jalur mati itu (`begin session` hanya berarti
   objek sesi dibuat — **bukan** berarti jabat tangan Noise berhasil; jabat tangan
   baru terjadi saat koneksi TCP pertama masuk, yaitu saat Xray mulai).
4. Xray jalan, SOCKS 127.0.0.1:10808 aktif, dan `accepted tcp:connectivitycheck...`
   berarti Xray menerima probe — lalu **hening**. Jabat tangan Noise + VMess + WS + TLS
   harus menempuh DNS (MTU 125) lewat resolver yang tidak menjawab, jadi tidak pernah
   selesai.
5. Yang terlihat "sudah terkoneksi" itu hanya bagian lokal (sesi dnstt + proxy Xray
   sudah naik). Terowongan ujung-ke-ujungnya belum pernah tersambung — makanya status
   aplikasi mentok di "Menguji terowongan SlowDNS…" lalu gagal dan mengulang kandidat
   berikutnya, begitu terus.

Dua cacat kode yang memperparah:

- **A. Uji DNS yang gagal diabaikan.** `SlowDnsClient.probe()` hanya mencatat
  "terowongan tetap dicoba". Tiap kandidat lalu membakar 60–100 detik untuk jabat
  tangan di jalur mati.
- **B. Uji terowongan V2Ray terlalu pendek dan mengulang dari nol.** Tiap
  `probeThroughSocks` cuma diberi 20 detik, padahal jabat tangan pertama lewat DNS
  butuh puluhan detik; tiap percobaan gagal membuka koneksi TCP baru yang mengulang
  jabat tangan dari nol. Jalur SSH+SlowDNS tidak punya masalah ini karena memberi
  60–100 detik untuk satu `connect()` — V2Ray tidak.

## Yang diperbaiki (3 file)

### 1. `core/SlowDnsRunner.kt` — gerbang resolver
Sebelum mencoba kandidat apa pun, tiap resolver (khusus UDP) diuji dulu dengan kueri
TXT (2 percobaan × 3 detik). Resolver yang tidak menjawab **dilewati**, dengan log
yang jelas. Bila semua resolver mati, tetap coba yang pertama sebagai upaya terakhir
(uji bisa salah negatif), tapi log memberi tahu langkah selanjutnya: kosongkan
Resolver (pakai DNS operator), ganti ke 8.8.8.8 / 1.1.1.1, atau ubah transport DNS
ke DoH/DoT.

### 2. `core/SlowDnsClient.kt` — uji DNS jadi fungsi bersama
`probe()` lama (1× 5 dtk, hasil dibuang) dipecah jadi `udpProbe()` di companion
object (2× 3 dtk, mengembalikan ada/tidak ada balasan — balasan apa pun, termasuk
NXDOMAIN/SERVFAIL, membuktikan jalur UDP 53 hidup) dan `effectiveUdpTarget()` yang
menyelesaikan alamat resolver efektif (null = ikuti profil). `probe()` tetap mencatat
baris log "Uji DNS ..." yang sama seperti sebelumnya.

### 3. `core/V2rayEngine.kt` — percobaan pertama diberi 60 detik
`attempt()` kini memberi percobaan pertama timeout 60 detik (percobaan berikutnya
tetap 20 detik) supaya SATU jabat tangan Noise+VMess+WS+TLS sempat selesai, dan
mencatat tiap percobaan gagal ke log (`Terowongan belum merespons (percobaan ke-N),
mencoba lagi…`) supaya log tidak lagi hening tanpa penjelasan.

## Yang TIDAK diubah (sengaja)

- **Transport WebSocket tidak diganti ke XHTTP.** Xray 26.11.9 memang memperingatkan
  WS sudah deprecated, tapi XHTTP butuh dukungan di sisi server — menggantinya sepihak
  bisa memutus server yang masih WS saja. Itu peringatan, bukan penyebab macet.
- Perilaku fallback resolver tidak diubah selain gerbang di atas: resolver kustom yang
  diisi pengguna tetap dihormati, hanya kini gagalnya cepat dan jelas.

## Cara build

Push isi zip ini ke repo GitHub (branch main/master) — workflow `.github/workflows/
build.yml` akan membangun APK release (arm64-v8a / armeabi-v7a / universal) dan
mengunggahnya sebagai artifact. Tidak ada perubahan native, jadi cache
`natives-v1` tetap terpakai.

## Catatan jujur

- Perbaikan ini **tidak sempat di-compile di VM ini** (tidak ada JDK/Android SDK) —
  hanya dicek keseimbangan kurung dan bacaan ulang logika. Bukti sesungguhnya adalah
  build GitHub Actions yang hijau + uji konek di HP.
- Bila setelah perbaikan log tetap menunjukkan "Semua resolver tidak menjawab",
  masalahnya ada di jaringan (UDP 53 diblokir operator): ganti transport DNS profil
  ke DoH/DoT, atau kosongkan Resolver.
