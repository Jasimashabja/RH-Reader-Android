<div align="center">
  <img src="app/src/main/res/drawable-nodpi/rh_logo.webp" width="96" alt="RH-Reader icon" />
  <h1>RH-Reader</h1>
  <p><strong>A quieter, lighter way to read.</strong><br />A fast, offline Android document reader built with native Kotlin Views, Canvas, and a C11 + ARM NEON dark-mode kernel.</p>

  <p>
    <a href="https://github.com/Jasimashabja/RH-Reader-Android/releases/latest"><img src="https://img.shields.io/badge/Download-Latest%20APK-2563EB?style=for-the-badge&logo=android&logoColor=white" alt="Download the latest APK" /></a>
  </p>

  <p>
    <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0 and newer" />
    <img src="https://img.shields.io/badge/Kotlin%20%2B-C11%20NEON-7C3AED?style=flat-square" alt="Kotlin and C11 ARM NEON" />
    <img src="https://img.shields.io/badge/Runtime%20dependencies-zero-0F172A?style=flat-square" alt="Zero runtime dependencies" />
    <img src="https://img.shields.io/badge/Version-4.9-111319?style=flat-square" alt="Version 4.9" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square" alt="MIT License" /></a>
    <a href="https://github.com/Jasimashabja/RH-Reader-Android/actions/workflows/build-apk.yml"><img src="https://img.shields.io/github/actions/workflow/status/Jasimashabja/RH-Reader-Android/build-apk.yml?branch=main&style=flat-square&label=build" alt="GitHub Actions build status" /></a>
  </p>
</div>

---

## Why RH-Reader

Reading should open straight into your document—not into an account prompt, an ad, or a maze of controls. RH-Reader is deliberately small in scope and built directly on Android's platform APIs.

| | RH-Reader | Typical all-in-one readers |
|---|---|---|
| Runtime dependencies | **Zero** — native Android APIs and Kotlin | Often a stack of libraries and services |
| Reader footprint | **About 200 KB** of reader code* | Commonly a larger, broader application |
| Cold start | **Open and read** | May load dashboards, feeds, or onboarding |
| PDF rendering | **Skia GPU Canvas**, designed for 120 Hz | Varies by viewer |
| Network access | **100% offline** | May include online features |
| Ads and trackers | **None** | Varies by app |
| Reading controls | **Zero persistent buttons** | Toolbars often stay visible |

<sub>*Approximate reader-code footprint, not a promise about the final APK size. The installed app also includes Android/Kotlin runtime components and bundled resources.</sub>

## Standout features

### Smart, image-preserving Dark Mode

- A C11 image-processing kernel with ARM NEON SIMD acceleration processes Android bitmaps through `AndroidBitmap_lockPixels`, targeting roughly **2–4 ms** at maximum zoom.
- Photographs retain their original colors instead of being blindly inverted; pages that are already dark are left alone.
- Text, paper, and diagrams use hue-preserving HSL lightness adjustment.
- Native libraries are linked with **16 KB ELF page alignment** for Android 15/16 devices.
- A pure-Kotlin processing path remains available when the native toolchain or library is unavailable.

### 120 Hz PDF canvas

- `PdfCanvasView` draws with Android's hardware-accelerated Skia `Canvas`; visible pages are culled with **O(log N)** binary search.
- Focal-point elastic rubber-band pinch-to-zoom spans **1.0×–4.5×**, with two-finger pan available during a pinch.
- Double-tap toggles Single-Page Focus without resizing or jumping the page; Android 12+ `EdgeEffect` provides stretch feedback.

### A distraction-free reading HUD

- A liquid-glass-style progress pill fades away automatically and can be tapped to scrub or jump to a page.
- WAL-backed SQLite stores reading position and view state per document, with no fixed history limit.
- No persistent buttons compete with the document while reading.

## Supported formats

| Format | Extensions | Reader |
|---|---|---|
| PDF | `.pdf` | Native `PdfRenderer` and `PdfCanvasView` |
| Word / Office Open XML | `.docx`, `.pptx`, `.xlsx`, `.xlsm` | Pure-Kotlin streaming converters |
| Legacy Office | `.doc`, `.ppt` | Kotlin OLE2 and binary extractors |
| Markdown and text | `.md`, `.markdown`, `.txt`, `.log` | Offline streaming converters |
| Data and rich text | `.csv`, `.tsv`, `.rtf` | CSV/TSV and RTF converters |

Open a document in the app, or use Android **Open With** and **Share**. The app sniffs file headers (magic bytes) so it can identify supported documents even when their extensions are misleading.

## Gesture cheat sheet

| Gesture | Result |
|---|---|
| Single tap | Show or hide the floating progress pill |
| Double-tap at 1× | Toggle Single-Page Focus on the tapped page |
| Double-tap while zoomed | Animate back to 1× |
| Pinch | Zoom around the focal point; pan with both fingers |
| Swipe left/right in Single-Page Focus | Turn pages |
| Tap the PDF progress pill | Jump to a page or scrub through the document |

## Architecture

```text
app/src/main/
├── cpp/
│   ├── CMakeLists.txt              # C11 kernel, optimization, 16 KB ELF alignment
│   └── rh_darkmode.c               # Bitmap dark-mode processing and NEON paths
└── kotlin/com/rhreader/app/
    ├── MainActivity.kt             # Native Activity, document entry and routing
    ├── data/
    │   └── ReaderDatabase.kt       # WAL SQLite reading-position persistence
    ├── pdf/
    │   ├── NativeDarkMode.kt       # JNI bridge and native availability
    │   ├── PdfDarkModeProcessor.kt # Pure-Kotlin fallback
    │   └── PdfDocumentController.kt# PDF rendering, cache and recovery
    ├── converter/                  # OOXML, legacy Office, Markdown, CSV, RTF, text
    └── ui/
        ├── PdfCanvasView.kt        # Hardware-accelerated PDF canvas
        ├── ReaderWebView.kt        # Offline document presentation
        ├── ReaderView.kt           # Reading coordination and state
        └── PageHudPillView.kt      # Auto-fading reading progress control
```

The interface uses native Android Views and Canvas—**no Jetpack Compose, AndroidX, or Material3**.

## Build from source

### Requirements

- JDK 17
- Android SDK with platform 36
- Android NDK and CMake 3.22.1+ for the native C11/NEON kernel (optional for a Kotlin-fallback build)

### Windows

Run the included helper:

```bat
build-apk.bat
```

It runs unit tests and builds the release APK. If native NDK/CMake compilation is unavailable, it retries with `-PskipNative=true` and copies the result to `RH-Reader.apk`.

### Linux and macOS

```sh
chmod +x ./gradlew
./gradlew testDebugUnitTest assembleRelease --no-daemon
```

To build without the native kernel:

```sh
./gradlew testDebugUnitTest assembleRelease -PskipNative=true --no-daemon
```

### GitHub Actions

Pushes to `main` and `v*` tags, as well as manual workflow runs, execute the build workflow. It checks the C11 kernel with strict GCC warnings, runs `testDebugUnitTest`, builds the release APK on JDK 17, and uploads `RH-Reader.apk` as an artifact. Tag pushes and manual runs also publish a GitHub Release with generated notes and the APK.

## License

RH-Reader is released under the [MIT License](LICENSE).
