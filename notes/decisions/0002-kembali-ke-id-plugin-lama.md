# 0002: Kembali ke ID plugin `com.internal.appsscript.env`

- Tanggal: 2026-12-22
- Status: Berlaku

## Konteks

Plugin tayang di JetBrains Marketplace (36615, versi 1.1.0) dengan ID `com.internal.appsscript.env`. Versi 2.0.0 (`b92051b`)
mengganti ID menjadi `com.jundfauz.appscript-environment`. Marketplace mengenali plugin dari ID, jadi build 2.x tidak bisa
di-upload sebagai update.

## Keputusan

ID kembali ke `com.internal.appsscript.env` di `plugin.xml` dan `build.gradle.kts` (keputusan pengguna). Nama package Kotlin
dan `group` Gradle tidak diubah, karena tidak memengaruhi ID.

## Alternatif yang ditolak

- Menerbitkan plugin baru dengan ID baru: pengguna 1.1.0 tidak mendapat update otomatis.

## Konsekuensi

- Versi berikutnya bisa di-upload sebagai update plugin 36615.
- Yang memasang build lokal 2.0.0 sampai 2.2.0 harus meng-uninstall-nya dulu, karena WebStorm menganggapnya plugin lain.
  Setelan tetap ada: nama penyimpanannya tidak berubah.

## Versi

2.2.0 menjadi 2.2.1: tidak ada fitur baru, dan ID kembali sama dengan versi yang tayang.
