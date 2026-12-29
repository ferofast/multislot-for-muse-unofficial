# Kebijakan Privasi — MultiSlot for Muse (Unofficial)

Terakhir diperbarui: 29 Desember 2026

Aplikasi ini tidak resmi dan tidak berafiliasi dengan Meta.

## Data yang dikumpulkan pembuat aplikasi

Tidak ada. Aplikasi ini tidak punya server, analitik, iklan, atau
pelacakan. Pembuat aplikasi tidak menerima data apa pun dari
perangkat Anda.

## Data yang tersimpan di perangkat Anda

- Sesi login muse.ai per slot, disimpan oleh WebView Android di
  profil terpisah untuk tiap slot.
- Nama, warna, catatan, urutan, dan alamat proxy (host:port)
  tiap slot. Password proxy tidak pernah disimpan.
- Jika kunci aplikasi diaktifkan: hash PIN tersalt (PBKDF2), bukan
  PIN asli.

Semua data di atas hanya ada di perangkat Anda dan terhapus jika
Anda menghapus data slot, menghapus data aplikasi, atau
meng-uninstall aplikasi. Backup Android dimatikan
(`allowBackup=false`).

## Jaringan

Aplikasi membuka muse.ai dan domain autentikasi resmi yang
dibutuhkan alur login (Meta/Facebook/Instagram/Google/Apple/
Microsoft/captcha). Navigasi ke domain HTTPS lain meminta
persetujuan Anda dulu; HTTP diblokir. Jika Anda mengisi proxy
per slot, lalu lintas slot itu melewati proxy pilihan Anda.
Tombol Cek IP menghubungi ipapi.co (cadangan ipify.org) yang
melihat IP publik Anda untuk menampilkan IP/kota/negara.
Shortcut shifter.io membuka proxy web pihak ketiga atas pilihan
Anda — jangan login akun apa pun lewat sana. Data yang Anda masukkan di
halaman Muse (termasuk password saat login) dikirim langsung ke
Meta sesuai kebijakan privasi Meta, bukan ke pembuat aplikasi.

## Izin

- Internet & status jaringan: memuat muse.ai.
- Kamera & mikrofon: hanya diminta saat halaman Muse memintanya
  (fitur foto/suara). Anda bisa menolak.
- Biometrik: hanya untuk kunci aplikasi opsional.

## Kontak

Laporkan masalah lewat Issues di repo GitHub ini. Jangan pernah
mengirim password atau kode login ke siapa pun, termasuk pembuat
aplikasi ini.
