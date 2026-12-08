<div align="center">
  <img src="app/src/main/res/drawable-nodpi/rh_logo.webp" width="96" height="96" alt="RH-Reader Logo" />
  <h1>RH-Reader (Android)</h1>
  <p><strong>Ultra-lightweight, zero-dependency document reader for Android with 120 Hz GPU rendering and a C11 + ARM NEON image-preserving Dark Mode kernel.</strong></p>
  <p>
    <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
    <img src="https://img.shields.io/badge/Stack-Kotlin%20%2B%20C11%20NEON-8F0B2F?style=flat-square" alt="Kotlin + C11 NEON" />
    <img src="https://img.shields.io/badge/Runtime%20Deps-Zero-0F172A?style=flat-square" alt="Zero Dependencies" />
    <img src="https://img.shields.io/badge/Version-12.2-6B0825?style=flat-square" alt="Version 12.2" />
    <img src="https://img.shields.io/badge/License-MIT-F3DEC8?style=flat-square" alt="MIT License" />
  </p>
</div>

---

## Why RH-Reader?

| Feature | RH-Reader | Typical Mobile Readers |
| :--- | :--- | :--- |
| **Runtime Dependencies** | **Zero** (pure Android Views + Kotlin stdlib + C11 NEON) | Jetpack Compose, Material3, PDF SDKs, ad & telemetry SDKs |
| **Reading Canvas** | **100% button-free**, auto-fading frosted-glass HUD | Cluttered permanent toolbars & banners |
| **Smart Dark Mode** | **C11 + ARM NEON SIMD (~2–4 ms)**, preserves photos & certificates | Blind RGB inversion that ruins photos and colored slides |
| **Privacy & Network** | **100% offline**, zero internet permission, zero trackers | Cloud sync popups, analytics, ads |
| **External App Flow** | Opens from WhatsApp / Telegram / Files & **returns directly on Back** | Traps you inside a home dashboard |

---

## Key Highlights

- **C11 + ARM NEON Image-Preserving Dark Mode:** Processes locked `ARGB_8888` bitmaps in-place via `AndroidBitmap_lockPixels`. Preserves true photo colors, colored certificates/posters, and already-dark slides while applying hue-preserving HSL lightness inversion to text and vector diagrams. Built with 16 KB ELF page alignment (Android 15/16 ready) and an automatic pure-Kotlin fallback.
- **120 Hz GPU `PdfCanvasView` & Priority-LIFO Renderer:** Priority-LIFO native render scheduling (active page always preempts prefetches), `O(log N)` binary-search page culling, 2-tier contact+ambient sheet shadows, page-locked matte cotton Paper Mode, elastic focal-point pinch-to-zoom (`1.0x–4.5x`), simultaneous 2-finger pinch+pan, double-tap Single-Page Focus Mode with zero jump/resize, edge-zone tap turning, right-edge fast scrubber with live page bubble, and Android 12+ stretch `EdgeEffect`.
- **Liquid-Glass Warm Beige & Sand HUD:** Always opens files in crisp White Mode with a top-right 3-mode Liquid Glass switcher (**White | Paper | Dark** — including an instant GPU archival ivory Paper Mode with subtle cotton-rag fiber texture) that auto-hides after 5 seconds (and reappears on demand when tapping the page pill).
- **Smart On-Demand Jump Card & Library Controls:** Tap the page pill for a frosted bottom dock with **per-document PDF page bookmarks** (with scrubber track markers), **native Find-in-Document** & **A-/A+ text scaling** for Office/Markdown/Text, **1-tap Share**, `Scroll | Single` switching, and `↩ p. X` return hopping. On Home, long-press any file to **Pin** it, filter by format, and set a custom **Save History Limit** (`5 / 10 / 20 / 50 / All`).

---

## Supported Formats

| Format | Engine | Notes |
| :--- | :--- | :--- |
| **PDF** | Native `PdfRenderer` + `PdfCanvasView` | 120 Hz GPU rendering, C11 NEON Dark Mode, unlimited position memory |
| **DOCX** | Pure-Kotlin OOXML parser | Headings, tables, images, links, colors, blockquotes |
| **PPTX / PPT** | Pure-Kotlin slide engine | Proportional `cqw` scaling, layout/master inheritance, double-tap Single-Page swipe |
| **XLSX / XLSM / XLS** | Pure-Kotlin OOXML + BIFF8 parser | Multi-sheet sticky tabs, sticky row-1 headers, dates, percentages, merges |
| **DOC / RTF** | Pure-Kotlin OLE2 & RTF parser | Magic-byte header sniffing for misnamed portal exports |
| **MD / TXT / CSV / TSV** | Pure-Kotlin streaming renderer | GFM tables, task lists, code protection, UTF-16/BOM support |

---

## Gestures

| Gesture | Action |
| :--- | :--- |
| **Single Tap** | Toggle frosted-glass page pill (in Single-Page PDF mode: left/right 20% edge taps turn pages) |
| **Double Tap** | Toggle **Single-Page Focus Mode** (PDF & PPTX/PPT), or smoothly reset zoom if zoomed in |
| **Pinch / 2-Finger Drag** | Elastic focal-point zoom (`1.0x–4.5x`) with simultaneous panning |
| **Tap Page Pill** | Open Jump-to-Page overlay + reveal top-right Light/Dark toggle |
| **Drag Right Edge (8+ page PDF)** | Fast-scrub with live floating page capsule |
| **Long-Press Recent Card** | Pin / Unpin favorite document (protected from history limit) |

---

## Build from Source

Requires **JDK 17** and the **Android SDK** (compileSdk 36, minSdk 26).

```bash
# Run all unit tests and build the Release APK (with C11 + NEON kernel)
./gradlew testDebugUnitTest assembleRelease

# Pure-Kotlin fallback (if local Android NDK / CMake is not installed)
./gradlew testDebugUnitTest assembleRelease -PskipNative=true
```

On Windows, run `build-apk.bat` — it auto-detects your local Android SDK, runs all unit tests, and outputs `RH-Reader.apk`.

---

Created by **Jasim Ashabja**.
