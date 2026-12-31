<h1 align="center">AnaGno</h1>

<p align="center">
  <strong>A modern Android comic reader, built around the art of reading.</strong>
</p>

<p align="center">
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white">
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white">
  <img alt="Development status" src="https://img.shields.io/badge/Status-Active%20Development-64748B?style=flat-square">
</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#reading-experiences">Reading experiences</a> ·
  <a href="#getting-started">Getting started</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#roadmap">Roadmap</a>
</p>

---

AnaGno is a native Android application for reading and organizing your own digital comics, manga, and graphic novels. It combines a cover-focused library, customizable reading gestures, fluid page transitions, and on-device image processing in a single local-first experience.

The goal is simple: **make digital comics feel as natural, immersive, and enjoyable to read as physical ones**, without getting in the way of the artwork.

> **Development status:** AnaGno is actively being developed and tested on real Android devices. This README describes the latest development direction, including work on the `feat/mac-reader-improvements` branch. Experimental features are identified below.

<!--
SCREENSHOTS / DEMO (optional)
Once real screenshots are added to the repository, uncomment and update this block.

<h2 align="center">A closer look</h2>
<p align="center">
  <img src="docs/screenshots/library.png" width="30%" alt="AnaGno library">
  <img src="docs/screenshots/reader.png" width="30%" alt="AnaGno reader">
  <img src="docs/screenshots/settings.png" width="30%" alt="AnaGno reading preferences">
</p>

Use actual screenshots from a current build with artwork you have permission to display.
-->

## Features

### A library built for comics

- Import local **CBZ, CBR, and PDF** files through the Android file picker.
- Browse your collection in a customizable cover grid or list view.
- Search, sort, organize comics into collections, and mark favorites.
- Resume exactly where you left off with persistent reading progress.
- Manage completed comics, rename library entries, and save page bookmarks.
- Access comic details and common actions through a long press on a cover.
- Detect potential duplicate imports and perform quick CBZ integrity checks before adding comics.

### A reader that adapts to you

- Read in standard paged mode or vertical scrolling mode.
- Choose swipe navigation or tap-to-turn screen edges.
- Switch between left-to-right and right-to-left reading.
- Adjust zoom using pinch gestures or animated double taps.
- Use an interactive page slider to navigate through long volumes.
- Open a reading workspace with neighboring page previews and floating controls.
- Keep reading preferences across sessions.

### Thoughtful visual design

- A consistent glass-inspired interface, from the floating navigation dock to reader controls.
- Light and dark themes, with rounded surfaces and subtle depth.
- Animated comic-opening transitions and responsive button feedback.
- Artwork-first layouts that keep reader controls out of the way.
- A shared visual language across the library, settings, and reading experience.

## Reading experiences

| Mode | Experience |
| --- | --- |
| **Standard** | A traditional comic reader with customizable page navigation and responsive zoom. |
| **3D Page Turn** | An OpenGL-powered page curl that simulates turning a physical comic page. |
| **Bubble Zoom** *(experimental)* | On-device detection and magnification of speech balloons to make dialogue easier to read without manually zooming. |

### Adaptive zoom

AnaGno uses a separate high-resolution detail layer when zooming, decoding the relevant region of the source image instead of keeping unnecessary full-resolution bitmaps in memory.

In the latest development build, double-tap zoom can be combined with pinch gestures:

- Double tap to enter zoom at **175%**.
- Spread two fingers to increase magnification up to **500%**.
- Drag to explore the artwork.
- Double tap again to return to fitted page size.

The reader also attempts to recover temporarily missing cached images and retry detail decoding when possible. Standard pinch-to-zoom remains available as an alternative reading preference.

### On-device computer vision

Alongside the conventional reader, AnaGno is exploring intelligent reading tools:

- **Guided View:** panel detection and panel-by-panel reading research.
- **Bubble Zoom:** speech-balloon segmentation, dialogue detection, and region magnification.
- **Background indexing:** resumable analysis of pages with memory-aware scheduling.

These features use on-device inference and are under active refinement. Detection accuracy, reading order, boundaries, and performance can vary depending on the artwork and device.

## Supported formats

| Format | Support |
| --- | --- |
| `.cbz` | ZIP-based comic archives, with on-demand page extraction and quick import integrity checks |
| `.cbr` | RAR-based comic archives via libarchive |
| `.pdf` | PDF documents rendered as readable pages |

Comic files are accessed from user-selected storage locations. AnaGno does not provide or include comic books.

The quick CBZ scan is intended to catch structural problems and selected integrity errors; it is not a guarantee that every page in an archive is undamaged.

## Getting started

AnaGno targets Android 8.0 (API 26) and newer.

### Build from source

**Requirements**

- Android Studio
- Android SDK 34
- JDK 17-compatible Android development environment
- An Android device or emulator
- Python 3 for the optional validation and evaluation tooling

Clone and open the project in Android Studio:

```bash
git clone https://github.com/NotDewey/AnaGno.git
cd AnaGno
```

To try the latest reader improvements before they are merged into the default branch:

```bash
git switch feat/mac-reader-improvements
```

Build a debug APK using the Gradle wrapper:

```bash
./gradlew :app:assembleDebug
```

Or connect a device with USB debugging enabled and install the debug build:

```bash
./gradlew :app:installDebug
```

On Windows, use `gradlew.bat` in place of `./gradlew`.

The debug build uses a separate application ID (`com.comicreader.app.evaluation`), so it can coexist with the main app. A release APK can be built with `./gradlew :app:assembleRelease` and must be signed before installation.

## Architecture

AnaGno is built with Kotlin and a native Android stack. Its architecture separates UI, state management, local persistence, comic extraction, and reader-specific rendering.

| Technology | Role |
| --- | --- |
| Kotlin & Jetpack Compose | Native UI and declarative application state |
| Material 3 | Theming and component foundations |
| ViewModel, Coroutines & Flow | Reactive state and asynchronous operations |
| Hilt | Dependency injection |
| Room & DataStore | Local library data, reading progress, bookmarks, and preferences |
| Coil | Image loading and bitmap caching |
| OpenGL ES | Real-time 3D page-turn rendering |
| Apache Commons Compress & libarchive | CBZ and CBR archive handling |
| Android PdfRenderer | PDF page rendering |
| LiteRT, ONNX Runtime & ML Kit | On-device panel analysis, balloon segmentation, and text recognition |
| WorkManager | Resumable background page analysis |

### Project structure

```text
app/src/main/java/com/comicreader/app/
├── data/
│   ├── comic/            # Format abstraction and duplicate detection
│   ├── cbz/              # ZIP archive handling
│   ├── cbr/              # RAR archive handling
│   ├── pdf/              # PDF page rendering
│   ├── local/            # Room database and DAOs
│   ├── preference/       # Persistent reader settings
│   ├── repository/       # Library and reader operations
│   ├── panel/            # Panel detection and background analysis
│   └── bubble/           # Speech-balloon detection
├── domain/               # Comic, bookmark, collection, and region models
├── di/                   # Dependency injection
└── ui/
    ├── library/          # Comic library and continue reading
    ├── collections/      # Collection management
    ├── reader/           # Reader, workspace, adaptive zoom
    │   └── pagecurl/     # OpenGL page-turn engine
    ├── settings/         # Persistent customization
    ├── ratings/          # Personal ratings (under development)
    ├── components/       # Shared interface components
    └── navigation/       # App routing and opening transitions
```

## Performance and reliability

AnaGno is designed to remain responsive while reading large volumes, including on more memory-constrained Android hardware.

The current implementation emphasizes:

- On-demand page extraction and bounded caches rather than loading an entire comic into memory.
- Viewport-based high-resolution detail rendering.
- Background indexing that yields to foreground reading and comic-opening transitions.
- Recovery and retry paths for page-decoding failures.
- Archive integrity checks and duplicate detection during imports.

Performance, image clarity, and long reading sessions continue to be evaluated on physical Android devices, including the Samsung Galaxy A16.

## Roadmap

- [x] Native Android comic library, local import, and persistent reading progress
- [x] Standard reading, configurable navigation, and reading direction
- [x] 3D page-turn engine and reader workspace
- [x] Adaptive zoom and saved reading preferences
- [x] Glass-inspired light and dark interface
- [x] Initial duplicate detection and import integrity checks
- [ ] Further refine panel detection and Bubble Zoom accuracy
- [ ] Complete and polish the personal ratings experience
- [ ] Expand device testing, long-session reliability, and performance tuning
- [ ] Prepare release documentation and distribution

## Acknowledgments

AnaGno is developed by [NotDewey](https://github.com/NotDewey), combining a passion for comics with Android development, real-time rendering, and applied computer vision.

The project builds on the Android and open-source ecosystem, including the [DeepPanel](https://github.com/pedrovgs/DeepPanel) project's trained panel-detection model.

---

<p align="center">
  <strong>Made for the love of comics.</strong>
</p>
