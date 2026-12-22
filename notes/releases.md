# Versi yang sudah rilis di JetBrains Marketplace

Plugin: https://plugins.jetbrains.com/plugin/36615-apps-script-environment

| Versi | Tanggal upload | Status (dicek 2026-12-22) |
|---|---|---|
| 1.0.2 | 2026-12-16 | Rilis lama |
| 1.1.0 | 2026-12-17 | **Tayang** |

- **Jangan di-build ulang atau ditimpa.** Versi di `build.gradle.kts` harus lebih tinggi dari versi yang tayang.
- **ID plugin berbeda:** yang tayang memakai `com.internal.appsscript.env`, sedangkan repo ini memakai
  `com.jundfauz.appscript-environment` sejak `b92051b` (2.x). Marketplace mengenali plugin dari ID-nya, jadi build 2.x
  tidak bisa di-upload sebagai update plugin 36615. Belum diputuskan: kembali ke ID lama atau terbit sebagai plugin baru.
- Cek versi yang tayang: `https://plugins.jetbrains.com/api/plugins/36615/updates`.
