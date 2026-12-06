<div align="center">
  <img src="app/src/main/res/drawable-nodpi/rh_logo.webp" width="96" height="96" alt="RH-Reader Logo" />
  <h1>RH-Reader (Android)</h1>
  <p><strong>Ultra-lightweight, zero-dependency, distraction-free document reader for Android.</strong><br/>
  Pure Kotlin + Native Android Canvas + C11 ARM NEON SIMD Smart Dark Mode.</p>

  <p>
    <img src="https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
    <img src="https://img.shields.io/badge/Stack-Kotlin%20%2B%20C11%20NEON-DC2626?style=flat-square" alt="Kotlin + C11 NEON" />
    <img src="https://img.shields.io/badge/Runtime%20Deps-Zero-0F172A?style=flat-square" alt="Zero Dependencies" />
    <img src="https://img.shields.io/badge/Version-5.4-111319?style=flat-square" alt="Version 5.4" />
    <img src="https://img.shields.io/badge/100%25%20Offline-No%20Ads%20%2F%20No%20Trackers-1E293B?style=flat-square" alt="100% Offline" />
  </p>

  <p>
    <a href="../../releases/latest">
      <img src="https://img.shields.io/badge/Download-Latest%20APK-DC2626?style=for-the-badge&logo=android&logoColor=white" alt="Download Latest APK" />
    </a>
  </p>
</div>

---

## Why RH-Reader?

Most mobile document readers bundle tens of megabytes of bloated frameworks, ads, and clunky toolbars. **RH-Reader** is engineered from the ground up directly on Android OS primitives (`View`, `Canvas`, `PdfRenderer`, `WebView`, `SQLite`) and a tiny **~14 KB C11 + ARM NEON** native pixel kernel.

| Feature | RH-Reader v5.4 | Typical Reader Apps |
| :--- | :--- | :--- |
| **Runtime Dependencies** | **Zero** (No Compose, AndroidX, or Material3) | Heavy UI & PDF SDKs |
| **Cold Start & Size** | **Instant launch** · Ultra-compact APK | Slow boot · 30–150 MB+ |
| **Reading UI** | **Zero buttons** · Auto-fading liquid-glass HUD | Cluttered toolbars & menus |
| **Dark Mode** | **Image-preserving C11 NEON** (~2–4 ms) | Blindly inverts photos & certificates |
| **Privacy** | **100% Offline** · Zero ads, telemetry, or JS | Analytics & cloud popups |

---

## Highlights

- **Smart Image-Preserving Dark Mode (C11 + ARM NEON):**
  - Locks `Bitmap` memory directly via `AndroidBitmap_lockPixels()` with 16-pixel ARM NEON SIMD vectorization (~2–4 ms at max zoom) and automatic pure-Kotlin fallback.
  - Preserves true photo colors, graphics, certificates, and posters—**no inverted images**.
  - Leaves already-dark slides untouched and applies exact HSL hue-preserving lightness reflection to text, paper, and diagrams.
  - Compliant with **Android 15/16 16 KB ELF page alignment**.
- **120 Hz GPU-Accelerated PDF Engine (`PdfCanvasView`):**
  - Direct Skia `Canvas` rendering with `O(log N)` binary-search page culling, zero per-frame allocations, soft rounded page corners, and 90 ms bitmap cross-fades.
  - Focal-point elastic rubber-band pinch-to-zoom (`1.0x–4.5x`), simultaneous 2-finger pinch+pan, 2D fling inertia, and native Android 12+ `EdgeEffect` overscroll stretch.
  - **Right-Edge Fast Scrubber:** Grab the right edge on long PDFs (`8+` pages) to scrub across hundreds of pages with a live floating page bubble (`142 / 320`).
  - **Single-Page Focus Mode:** Double-tap to toggle with gallery swipe depth, zero page resizing, and left/right 20% edge-zone tap page turning.
- **Distraction-Free Liquid-Glass HUD & Comfort:**
  - Single auto-fading frosted-glass progress pill with tabular numerals (`tnum`) and a `· Single` mode indicator.
  - Keeps the screen awake while actively reading and plays fluid fade + scale transitions when opening or closing documents.
  - WAL-enabled SQLite saves exact page, scroll position, zoom, and view mode per document with unlimited history.
- **Flagship Visual Polish:**
  - 4× supersampled lossless WebP adaptive icon with full-bleed obsidian/crimson studio backdrop, floating emblem, and Android 13+ Material You monochrome layer.

---

## Supported Formats

| Category | Formats | Engine |
| :--- | :--- | :--- |
| **PDF** | `.pdf` | Native `PdfRenderer` + `PdfCanvasView` + C11 NEON Smart Dark Mode |
| **Modern Office** | `.docx`, `.pptx`, `.xlsx`, `.xlsm` | Pure-Kotlin streaming OOXML converters (proportional `cqw` PPTX scaling + Single-Page Mode, sticky glass Excel tabs, zebra rows, merged cells, dates) |
| **Legacy Office** | `.doc`, `.ppt`, `.xls` | Pure-Kotlin OLE2 (FAT/DIFAT/MiniFAT) & BIFF8 binary extractors |
| **Text & Markup** | `.md`, `.markdown`, `.txt`, `.log`, `.csv`, `.tsv`, `.rtf` | Zero-temp-file streaming converters (GFM tables, task lists, RFC-4180 CSV, Windows-1252 RTF) |

*Supports the in-app picker, **Open With** (`ACTION_VIEW`), and **Share** (`ACTION_SEND`) from file managers, WhatsApp, Telegram, and browsers, with magic-byte header sniffing for misnamed files.*

---

## Reading Gestures

| Gesture | Action |
| :--- | :--- |
| **Single Tap** *(center)* | Toggle the floating liquid-glass progress pill |
| **Double Tap** *(at `1x`)* | Toggle **Single-Page Focus Mode** (PDF & PPTX) |
| **Double Tap** *(zoomed)* | Smoothly animate zoom back to `1.0x` |
| **Pinch** | Focal-point zoom (`1.0x–4.5x`) with simultaneous 2-finger pan |
| **Swipe Left / Right** *(Single-Page)* | Turn pages with subtle depth scaling and haptic tick |
| **Tap Left / Right 20%** *(PDF Single-Page at `1x`)* | Glide to previous / next page |
| **Drag Right Edge** *(PDF `8+` pages)* | Fast-scrub with live floating page bubble |
| **Tap Progress Pill** *(PDF)* | Open Jump-to-Page overlay with numeric input & touch scrubber |

---

## Architecture

```text
app/src/main/
├── cpp/
│   ├── CMakeLists.txt           # C11, -O3, 16 KB ELF page alignment (Android 15/16)
│   └── rh_darkmode.c            # Zero-copy RGBA_8888 ARM NEON Smart Dark Mode kernel
└── kotlin/com/rhreader/app/
    ├── MainActivity.kt          # Pure android.app.Activity, edge-to-edge, predictive back, magic-byte sniffer
    ├── data/
    │   └── ReaderDatabase.kt    # WAL SQLite + single-thread FIFO executor
    ├── pdf/
    │   ├── NativeDarkMode.kt    # JNI bridge with safe JVM/non-NDK fallback
    │   ├── PdfDarkModeProcessor.kt # Pure-Kotlin 64-row strip fallback
    │   └── PdfDocumentController.kt # Multi-core pipelined renderer + LRU cache + OOM recovery
    ├── converter/
    │   ├── DocxToHtml.kt        # OOXML Word converter
    │   ├── PptxToHtml.kt        # OOXML PowerPoint converter (cqw scaling & Single-Page Mode)
    │   ├── XlsxToHtml.kt        # OOXML Excel converter (sticky tabs, dates, merges, zebra rows)
    │   ├── LegacyOfficeToHtml.kt # OLE2 .doc/.ppt/.xls (BIFF8), Markdown, CSV/TSV, RTF, TXT
    │   └── OoxmlHelper.kt       # Shared ZIP/XML helpers & WCAG dark-mode accent lifting
    └── ui/
        ├── PdfCanvasView.kt     # Custom 120 Hz GPU PDF view + fast-scrubber + edge-tap turning
        ├── ReaderWebView.kt     # Offline hardened WebView (JS disabled, horizontal/vertical tracking)
        ├── ReaderView.kt        # Parallel open coordinator, keep-screen-awake & state persistence
        ├── QuickOpenView.kt     # Minimal Home screen with color-coded recents & search
        ├── PageHudPillView.kt   # Frosted-glass auto-fading status pill
        ├── JumpToPageOverlayView.kt # Numeric + touch-scrubbable page jumper
        └── UiKit.kt             # Programmatic drawables, glass panels, vector icons, skeleton loader
```

---

## Building from Source

### Requirements
- **JDK 17**
- **Android SDK** (`compileSdk = 36`, `minSdk = 26`)
- *(Optional)* **Android NDK + CMake 3.22.1+** for the C11 + NEON native kernel (automatically falls back to pure Kotlin if NDK is not installed locally)

### Local Build (Windows)
```bat
build-apk.bat
```
Runs all JUnit suites, builds the R8-minified release APK (automatically retrying with `-PskipNative=true` if NDK/CMake is absent), and outputs `RH-Reader.apk`.

### Local Build (Linux / macOS)
```bash
chmod +x ./gradlew
./gradlew testDebugUnitTest assembleRelease
```
To build without the NDK:
```bash
./gradlew testDebugUnitTest assembleRelease -PskipNative=true
```

### GitHub Actions CI
Pushing to `main` (or triggering **Actions → Build RH-Reader APK**) automatically:
1. Verifies `rh_darkmode.c` under `gcc -std=c11 -O3 -Wall -Wextra -Werror -Wpedantic -Wconversion`.
2. Runs all 4 JUnit test suites (`LegacyConverterTest`, `OoxmlHelperTest`, `PdfDarkModeProcessorTest`, `XlsxToHtmlTest`).
3. Builds the native C11 + NEON release APK and uploads `RH-Reader.apk`.

Pushing a `v*` tag also runs this build and publishes a GitHub Release with `RH-Reader.apk`.