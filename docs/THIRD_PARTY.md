# Third-party components

| Component | Version | Licence | Source | Used for |
|---|---|---|---|---|
| MuPDF (`com.artifex.mupdf:fitz`) | 1.28.5 | AGPL-3.0 | https://mupdf.com, Maven `maven.ghostscript.com` | PDF engine (pdf-app) |
| AndroidX / Compose / Kotlin | see `gradle/libs.versions.toml` | Apache-2.0 | https://developer.android.com | UI and platform |
| kotlinx.coroutines | 1.10.2 | Apache-2.0 | https://github.com/Kotlin/kotlinx.coroutines | Background work (pdf-engine, pdf-app) |
| Reorderable (technique only, no code copied, not a dependency) | read at 3.1.0 | Apache-2.0 | https://github.com/Calvin-LL/Reorderable | Keeping a lazy list still while rows trade places (`pdf-app` NotePanel) |
| Material Icons (classic, 24 px) | eight path strings hand-written into `pdf-app/.../ui/Icons.kt` (`classic(...)`: bookmark, edit, folder move, checkbox, unfold) | Apache-2.0 | https://fonts.google.com/icons | Outline / bookmarks screen icons (pdf-app) |
| Material Symbols (rounded) | path data copied into `pdf-app/.../ui/Icons.kt` | Apache-2.0 | https://fonts.google.com/icons | UI icons (pdf-app) |

The app icon (`pdf-app/src/main/res/drawable/ic_launcher_*.xml`) is original artwork.
