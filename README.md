# dKey

Keyboard terminal **6 baris** bergaya TermKey untuk Android. Satu view kustom digambar penuh ke `Canvas` (bitmap cache offscreen, state pointer di-pool) sehingga ketikan terasa instan — karakter dikirim saat jari menyentuh tombol, bukan saat diangkat.

![dKey layer Shell dengan tema Hijau hacker](docs/screenshot-shell.png)

![dKey layer Code dengan auto-pair kurung](docs/screenshot-code.png)

## Fitur

- **Susunan 6 baris ala TermKey** — baris kontrol `Esc Tab Ctrl Alt ← ↑ ↓ → Fn ⚙`, simbol, huruf dengan legend pojok, `⇧ ⌫`, dan baris bawah `123 🌐 {} ,< Space .> Nav ⏎`.
- **7 layer** — Shell, Code (auto-pair kurung/kutip), Digits, Numpad, Nav, Fn (snippet `ssh`/`git`/`ls`/`sudo`/`npm`), dan Macros.
- **Tema & aksen** — Terang/Gelap/Sistem,6 aksen termasuk **Hijau hacker** `#39FF14` (default), tinggi tombol 34–64 dp, batas tombol, popup, haptic, jeda long-press.
- **Gestur** — flick-down/long-press legend, geser ⌫ = hapus kata, Space ↑ = tempel, Enter ← = Esc, ⇧ → = Ctrl+C, geser kursor di Space, one-shot drag dari `{}`, jeda detent di batas kata saat tombol di-hold.
- **Modifer latch/lock/chord** — tap = latch, dobel-tap = lock, tahan + tombol = chord (Ctrl/Alt/Shift).
- **Ikon launcher otomatis disembunyikan** saat dKey jadi keyboard aktif — bisa ditampilkan lagi dari Pengaturan.

## Unduh

APK signed: [Releases](https://github.com/venomcoeg/devkey/releases)

## Bangun

Build berjalan lewat GitHub Actions (`build-apk.yml`) — push ke `main` atau tag `v*` akan menghasilkan APK otomatis.
