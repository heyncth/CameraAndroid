# MijickCamera (Android)

Android port of the iOS **Camera** Swift package: a Compose camera screen with photo/video
capture, an in-camera gallery, and a dual-photo (front + back) mode alongside Photo and Video.

## Demo

<table>
    <thead>
        <tr>
            <th>Camera Position</th>
            <th>Media Capturing</th>
            <th>Gestures</th>
            <th>Filters</th>
        </tr>
    </thead>
    <tbody>
        <tr>
            <td><img src="https://raw.githubusercontent.com/Mijick/Assets/main/Camera/Gifs/Camera-1.gif"/></td>
            <td><img src="https://raw.githubusercontent.com/Mijick/Assets/main/Camera/Gifs/Camera-2.gif"/></td>
            <td><img src="https://raw.githubusercontent.com/Mijick/Assets/main/Camera/Gifs/Camera-3.gif"/></td>
            <td><img src="https://raw.githubusercontent.com/Mijick/Assets/main/Camera/Gifs/Camera-4.gif"/></td>
        </tr>
    </tbody>
</table>

GIFs show the upstream iOS package they were recorded from; the Android port mirrors its screens
and gestures. They are served from `Mijick/Assets`, not stored in this repository.

## Modules

| Module         | Contents                                                                 |
| -------------- | ------------------------------------------------------------------------ |
| `mijickcamera` | The library: `MCamera` composable, `MCameraConfig`, gallery, dual photo.  |
| `app`          | Demo host: permission handling, saving captures, launching each screen.   |

## Requirements

- Android Studio / AGP with `compileSdk 37`, `minSdk 24`, JDK 17.
- CameraX + Compose (versions pinned in `gradle/libs.versions.toml`).

## Usage

`MCamera` is hosted by an `androidx.lifecycle.ViewModel` (`CameraManager`), so a configuration
change does not tear the session down. The host asks for the camera + microphone permissions and
supplies config as an immutable data class used with `copy()`:

```kotlin
MCamera(
    config = MCameraConfig(
        onImageCaptured = { bitmap, controller ->
            // Persist off the main thread, then:
            controller.refreshGallery()
            controller.reopenCameraScreen()
        },
        onVideoCaptured = { uri, controller -> /* … */ },
        gallery = MCameraGalleryConfig(source = FileDirectoryMediaSource(capturesDir)),
    ),
)
```

A gallery needs a `GalleryMediaSource`: `FileDirectoryMediaSource` scans an app-owned directory
(no storage permission), `MediaStoreMediaSource` reads the shared library (the host declares the
read permissions). See `docs/gallery.md`.

The library declares **no** permissions in its own manifest — that is the host app's job.

## Docs

- `docs/gallery.md` — gallery contract, sources, permissions.
- `docs/dual_photo.md` — dual capture as the third camera mode, capability detection, AUTO/MANUAL.
- `docs/mode_selector_and_zoom.md` — mode row and lens-backed zoom presets.
- `docs/flip_while_recording.md` — persistent recording across a lens flip.

## Build and test

```bash
./gradlew :mijickcamera:assembleDebug          # build the library
./gradlew :app:assembleDebug                   # build the demo
./gradlew :mijickcamera:testDebugUnitTest       # JVM unit tests
```

Unit tests cover the pure decision helpers (`CameraClamps`, `ZoomPresets`, `GalleryGrouping`,
`DualGeometry`, exposure request building). Anything that needs `Bitmap`, `Uri` or a real camera
requires an instrumented test or Robolectric, which this project does not set up.

## Known gaps

- Preview colour filters need API 31+ (TextureView + `RenderEffect`); captured photos are always
  filtered.
- `MediaStoreMediaSource` reports `DATE_TAKEN` with a `DATE_ADDED` fallback, which can order
  re-downloaded media differently from the system gallery.

## License

Apache License 2.0 — same as the upstream [Mijick/Camera](https://github.com/Mijick/Camera)
package this is a port of. See `LICENSE`.
