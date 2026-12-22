# Versi yang sudah rilis di JetBrains Marketplace

Plugin: https://plugins.jetbrains.com/plugin/36615-apps-script-environment

| Versi | Tanggal upload | Status (dicek 2026-12-22) |
|---|---|---|
| 1.0.2 | 2026-12-16 | Rilis lama |
| 1.1.0 | 2026-12-17 | **Tayang** |

- **Jangan di-build ulang atau ditimpa.** Versi di `build.gradle.kts` harus lebih tinggi dari versi yang tayang.
- **ID plugin harus tetap `com.internal.appsscript.env`**, sama dengan yang tayang. Build 2.0.0 sampai 2.2.0 memakai ID
  lain dan tidak bisa di-upload sebagai update: lihat [0002](decisions/0002-kembali-ke-id-plugin-lama.md).
- Cek versi yang tayang: `https://plugins.jetbrains.com/api/plugins/36615/updates`.
