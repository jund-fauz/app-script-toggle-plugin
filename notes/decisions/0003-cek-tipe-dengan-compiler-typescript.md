# 0003: Kode Apps Script dicek dengan compiler TypeScript asli

- Tanggal: 2026-12-23
- Status: Berlaku

## Konteks

Pengguna ingin WebStorm memperlakukan Apps Script sebagai bahasa bertipe statis, seperti compiler TypeScript. Inspeksi tipe bawaan WebStorm untuk JavaScript longgar: banyak kesalahan tidak dilaporkan atau hanya weak warning. Proyek Apps Script tidak punya `tsconfig.json`.

## Keputusan

- Plugin menjalankan `typescript.js` bawaan WebStorm lewat satu proses Node.js per proyek (`checker.cjs`), dan menampilkan hasilnya sebagai error `TSxxxx` lewat `ExternalAnnotator`. Tidak ada file yang ditulis ke proyek.
- Yang dicek bersama adalah semua file di folder `appsscript.json`, karena berbagi satu scope global.
- Library (mis. `MASTER`) diubah menjadi deklarasi dan dibungkus `declare namespace MASTER`. Nilai yang terlihat hanya `function` dan `var`, sama seperti di Apps Script. Class dan typedef hanya terlihat sebagai tipe, juga dengan nama polosnya untuk JSDoc.
- Teks yang dibaca compiler disesuaikan dulu, lalu posisi error dipetakan balik: `@param {T}` pada `...rest` adalah tipe tiap argumen (dan menerima array kalau fungsinya memanggil `flat`/`lazyFlat`), `var` global yang tidak pernah diubah dianggap konstanta, dan `@template` setelah `@typedef` di komentar yang sama tetap milik class.
- Enum string JSDoc (`{MergeAll|MergeVertically}`) menjadi literal string.
- `lib` ES2025, karena runtime Apps Script punya API-nya.
- Setelan: Off, On (default), Strict (`strict: true`). Default bukan Strict karena di proyek nyata itu menambah puluhan error `any` implisit dan `null`.
- Selama compiler aktif, `JSValidateTypes`, `JSCheckFunctionSignatures`, dan `AppsScriptJSDocStringEnum` dimatikan supaya error tidak dobel.

## Alternatif yang ditolak

- Membuat `tsconfig.json`/`jsconfig.json` dengan `checkJs`: menambah file ke proyek, library bentrok dengan global proyek (`const { log } = MASTER`), dan aturan JSDoc khusus di atas tidak bisa dipakai.
- Memperketat inspeksi tipe WebStorm: mesin tipenya bukan compiler TypeScript.

## Konsekuensi

- Butuh Node.js (interpreter proyek, atau dari PATH). Kalau tidak ada, muncul satu notifikasi dan fitur ini mati.
- Butuh `@types/google-apps-script`. Tanpa itu tidak ada pengecekan.
- Anotasi JSDoc library yang tidak tepat menjadi error di proyek pemakainya.

## Dampak SemVer

Fitur baru yang kompatibel: 2.3.0 menjadi 2.4.0.
