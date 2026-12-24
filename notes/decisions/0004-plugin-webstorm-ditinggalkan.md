# 0004: Plugin WebStorm ditinggalkan

- Tanggal: 2026-12-24
- Status: Berlaku

## Konteks

Pengguna sudah tidak memakai plugin ini. Pengembangan berjalan di plugin OpenIDEA (`jund-fauz/openidea-apps-script-plugin`).

## Keputusan

- Plugin WebStorm tidak dikembangkan lagi. Developer fokus ke plugin untuk OpenIDEA.
- 2.5.0 dan 2.6.0 di-revert. Versi terakhir di repo ini 2.4.1.
- Repo GitHub diarsipkan, dengan pemberitahuan di `README.md`.

## Konsekuensi

- `checker.cjs` tidak lagi disamakan dengan plugin OpenIDEA.
- Versi yang tayang di JetBrains Marketplace tidak berubah.

## Dampak SemVer

Tidak ada rilis baru.
