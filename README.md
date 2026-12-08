# RH-Reader

Offline document reader for Android (API 26–36) built with Android framework Views, WAL SQLite, and a C11 ARM NEON native library. No Jetpack Compose, Material libraries, third-party PDF SDKs, or network permissions.

## Supported Formats

| Type | Extensions | Engine |
| :--- | :--- | :--- |
| PDF | `pdf` | `PdfRenderer` + custom `PdfCanvasView` + C11 NEON Dark/Paper filter |
| Documents | `docx`, `doc`, `rtf` | Pure-Kotlin OOXML, OLE2 piece-table, and RTF parsers |
| Presentations | `pptx`, `ppt`, `odp`, `otp`, `ppsx`, `potx`, `pptm`, `pps` | Proportional `cqw` slide renderer with single-slide mode |
| Spreadsheets | `xlsx`, `xlsm`, `xls`, `csv`, `tsv` | OOXML, BIFF8, and RFC-4180 parsers with sheet tabs and sticky headers |
| Notes & Text | `md`, `markdown`, `txt`, `log` | Streaming GFM Markdown and UTF-8/UTF-16 plain text |

Unsupported files (videos, images, archives, APKs, etc.) are checked by extension and magic bytes before opening or saving to Recents, with a bottom sheet to hand them off via Android's **Open With** chooser.

## Details

- **No network access:** `AndroidManifest.xml` does not request `INTERNET`. Office and text files render in a local `WebView` under `https://rh.local/` with JavaScript, DOM storage, and file/content URL access disabled; any external subresource returns `403 Offline`.
- **Dark & Paper modes (`rh_darkmode.c`):** Locks `ARGB_8888` bitmaps in-place via `AndroidBitmap_lockPixels` to invert text and linework while keeping embedded photos and already-dark slides untouched. Compiles to ~51 KB per ABI with 16 KB ELF alignment (`W^X`), with a Kotlin fallback on non-ARM targets.
- **PDF viewer:** Priority-LIFO page rendering, binary-search culling, focal-point pinch zoom (`1.0x–4.5x`), single-page focus mode, optional Paper Mode margin auto-trim, bookmarks, and a right-edge fast scrubber.
- **Library & scanner:** Persists page, scroll offset, zoom, reading mode, stars, and bookmarks in WAL SQLite. Scans internal storage, Downloads, WhatsApp/Telegram (`Android/media`), and user-linked SAF folders while skipping `Android/data` and `Android/obb`.
- **Settings:** Light (`Paper`), Dark (`Espresso`), or System theme; default reading mode and Auto-Dark at night; global haptic feedback toggle; Office text scaling (`90%–130%`); and a built-in diagnostics sheet.

## Gestures

- **Single tap:** Show or hide the page pill (left/right edge taps turn pages in single-page PDF mode)
- **Double tap:** Toggle single-page focus (PDF/Slides), or reset zoom to `1.0x`
- **Pinch / 2-finger drag:** Zoom (`1.0x–4.5x`) and pan
- **Swipe left / right:** Next or previous page/slide in single-page mode at `1.0x` zoom
- **Tap page pill:** Open Jump-to-Page, Bookmarks, Find, Share, and Reading Mode switcher
- **Drag right edge (8+ page PDF):** Fast-scrub with floating page counter
- **Long-press item (Home / Files):** Star, share, inspect details, or remove

## Building

Requires JDK 17 and Android SDK (`compileSdk = 36`, `minSdk = 26`). Android NDK + CMake 3.22.1+ are optional.

```bash
# Run all 84 unit tests and build the release APK (with C11 NEON kernel)
./gradlew testDebugUnitTest assembleRelease

# Build without NDK/CMake (uses Kotlin fallback)
./gradlew testDebugUnitTest assembleRelease -PskipNative=true
```

On Windows, `build-apk.bat` runs the tests, builds the release APK (falling back to Kotlin if NDK is not installed), and copies the output to `RH-Reader.apk`.

### Release Signing

Copy `keystore.properties.example` to `keystore.properties` (git-ignored) and fill in `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`. For CI, set `RH_KEYSTORE_FILE`, `RH_KEYSTORE_PASSWORD`, `RH_KEY_ALIAS`, and `RH_KEY_PASSWORD` instead.

## License

MIT License. Copyright (c) 2026 Jasim Ashabja. See [LICENSE](LICENSE).