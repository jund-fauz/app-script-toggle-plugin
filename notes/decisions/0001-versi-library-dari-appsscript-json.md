# 0001: Versi library mengikuti `appsscript.json`, diunduh dengan clasp

- Tanggal: 2026-12-22
- Status: Berlaku

## Konteks

Satu library (mis. `MASTER`) dipakai banyak proyek dengan versi berbeda (47, 53, 57, 60, HEAD). Plugin memakai satu folder lokal untuk semuanya, jadi autocomplete, tipe, dan inspeksi mengikuti kode terbaru, bukan kode yang dijalankan Apps Script.

## Keputusan

- Sumber versi adalah `appsscript.json` proyek. Pencocokan: `userSymbol` = nama library di plugin. Tidak ada setelan versi terpisah di IDE.
- Kode sebuah versi diunduh dengan `clasp pull --versionNumber` ke folder system IDE (`apps-script-env/versions/<scriptId>/<versi>`), sekali saja, dan dipakai bersama semua proyek. Versi Apps Script tidak bisa berubah, jadi tidak perlu diperbarui.
- Setiap versi menjadi library JavaScript sendiri bernama `MASTER@57`; tiap proyek diasosiasikan dengan satu saja. Versi yang dipakai disimpan di workspace proyek (`LibraryPin`).
- `developmentMode: true`, versi 0, atau library yang tidak ada di manifest memakai file lokal library.
- File `.d.ts` di folder lokal tetap diikutkan, karena clasp tidak menyimpannya di Apps Script. Isinya mengikuti folder lokal, bukan versi.
- Memilih versi lain di IDE mengubah `appsscript.json` (bisa di-undo).
- Kalau clasp gagal, file lokal dipakai dan ada notifikasi. Dialog "Set Up clasp" menjelaskan instalasi dan login.
- Minimal clasp 3, karena memakai `list-versions` dan `--json`.

## Alternatif yang ditolak

- Setelan versi per proyek di IDE: bisa berbeda dari versi yang dijalankan Apps Script.
- Git tag di repo library: versi Apps Script tidak selalu punya tag, dan library orang lain tidak punya repo lokal.
- Memanggil Apps Script API langsung: plugin harus mengurus login Google sendiri.

## Konsekuensi

- Pertama kali memakai sebuah versi butuh clasp yang sudah login dan internet; sesudahnya tidak.
- Daftar library JavaScript WebStorm berisi entri `NAMA@versi` yang dikelola plugin.

## Dampak SemVer

Fitur baru yang kompatibel: 2.1.9 menjadi 2.2.0.
