# MultiSlot for Muse — Unofficial

**Aplikasi tidak resmi. Tidak berafiliasi dengan Meta.**
Muse adalah merek milik Meta. Proyek ini bukan produk Meta dan
tidak didukung oleh Meta.

MultiSlot membuka [muse.ai](https://muse.ai) di profil
WebView Android yang terpisah, tanpa batas jumlah slot
(tombol **+** untuk menambah akun, 50+ bisa), sehingga tiap slot menyimpan sesi
loginnya sendiri. Login dilakukan manual oleh pengguna langsung di
halaman resmi Muse/Meta.

## Fitur

- Slot tanpa batas jumlah (50+ bisa) dengan sesi login
  terisolasi (AndroidX WebKit Multi-Profile); tombol **+**
  untuk menambah akun
- Halaman depan Pilih Akun: grid kartu berwarna, kolom cari,
  tombol **⌂ Depan** untuk kembali dari dalam akun
- Proxy opsional per slot (HTTP/HTTPS/SOCKS5 milik pengguna
  sendiri; password proxy tidak disimpan)
- Tombol **Cek IP** di halaman depan (IP publik + kota/negara
  via ipapi.co, cadangan ipify.org)
- Menu ⋮ per slot, termasuk shortcut shifter.io/web-proxy
  (proxy web pihak ketiga — jangan login akun apa pun lewat sana)
- Ganti nama, warna, catatan, dan urutan slot (tekan lama tombol
  slot)
- Hapus data satu slot, atau hapus slot permanen, tanpa
  memengaruhi slot lain
- Kunci aplikasi opsional (PIN 4–6 digit + biometrik, default mati)
- Upload file, serta izin kamera/mikrofon hanya saat halaman Muse
  memintanya

## Yang TIDAK dilakukan aplikasi ini

- Tidak mengumpulkan, menyimpan, atau mengirim password pengguna
- Tidak punya server, analitik, atau pelacakan sendiri
- Tidak menyuntikkan script ke halaman Muse
- Tidak mengubah fingerprint perangkat; proxy hanya yang
  pengguna isi sendiri per slot
- Tidak membuat akun otomatis dan tidak mengakali kuota, limit,
  captcha, atau verifikasi Meta

## Risiko — baca sebelum memakai

- Meta dapat meminta verifikasi tambahan, membatasi, atau menutup
  akun sesuai ketentuan mereka. Gunakan hanya akun milik Anda
  sendiri dan patuhi Ketentuan Layanan Meta/Muse.
- Pembuat aplikasi tidak bertanggung jawab atas pembatasan akun,
  kehilangan akses, atau kerugian lain dari penggunaan aplikasi ini.
- Hanya pasang APK dari rilis resmi repo ini dan cocokkan SHA-256
  di `SHA256SUMS.txt`. APK modifikasi dari pihak lain bukan
  tanggung jawab pembuat.
- Android/Play Protect mungkin memperingatkan aplikasi sideload
  yang tidak dikenal. Itu wajar untuk APK di luar Play Store;
  keputusan memasang ada di tangan Anda.

Lihat [PRIVACY.md](PRIVACY.md) untuk kebijakan privasi.

## Unduh

APK resmi ada di halaman **Releases** repo ini:
`multislot-muse-unofficial-v1.7.apk`

## Bangun dari sumber

Butuh JDK 17, Android SDK 35, Gradle 8.9, AGP 8.7.3, Kotlin 2.0.21.

```bash
gradle assembleDebug
```

Catatan: APK rilis ditandatangani kunci maintainer. Build Anda
sendiri akan memakai kunci debug lokal Anda, jadi tanda tangannya
berbeda dan tidak bisa menimpa APK rilis (dan sebaliknya).

## Lisensi

Kode sumber diterbitkan untuk transparansi dan audit keamanan.
Hak cipta tetap pada pembuat; tidak ada lisensi untuk
mendistribusikan ulang build modifikasi atas nama proyek ini.
