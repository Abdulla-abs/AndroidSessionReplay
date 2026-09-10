This is a Kotlin Multiplatform project targeting Android, iOS, Desktop (JVM).

* [/iosApp](./iosApp/iosApp) contains an iOS application. Even if you’re sharing your UI with Compose Multiplatform,
  you need this entry point for your iOS app. This is also where you should add SwiftUI code for your project.

* [/shared](./shared/src) is for code that will be shared across your Compose Multiplatform applications.
  It contains several subfolders:
  - [commonMain](./shared/src/commonMain/kotlin) is for code that’s common for all targets.
  - Other folders are for Kotlin code that will be compiled for only the platform indicated in the folder name.
    For example, if you want to use Apple’s CoreCrypto for the iOS part of your Kotlin app,
    the [iosMain](./shared/src/iosMain/kotlin) folder would be the right place for such calls.
    Similarly, if you want to edit the Desktop (JVM) specific part, the [jvmMain](./shared/src/jvmMain/kotlin)
    folder is the appropriate location.

### Running the apps

Use the run configurations provided by the run widget in your IDE's toolbar. You can also use these commands and options:

- Android app: `./gradlew :androidApp:assembleDebug`
- Desktop app:
  - Hot reload: `./gradlew :desktopApp:hotRun --auto`
  - Standard run: `./gradlew :desktopApp:run`
- iOS app: open the [/iosApp](./iosApp) directory in Xcode and run it from there.

### Running tests

Use the run button in your IDE's editor gutter, or run tests using Gradle tasks:

- Android tests: `./gradlew :shared:testAndroidHostTest`
- Desktop tests: `./gradlew :shared:jvmTest`
- iOS tests: `./gradlew :shared:iosSimulatorArm64Test`

---

Learn more about [Kotlin Multiplatform](https://www.jetbrains.com/help/kotlin-multiplatform-dev/get-started.html)…
# SessionReplayPlayer

Kotlin Multiplatform session replay player for visual replay files produced by Android Session Replay Recorder.

## Project scope

This project performs Visual Replay. It reconstructs recorded UI states according to the original timeline; it does not re-run business logic, network requests, ViewModels, or user actions.

## Modules

- `shared`: replay model, file decoding, diff application, timeline and coordinate transformation.
- `androidApp`: Android player entry point.
- `desktopApp`: Desktop player entry point and primary development target.
- `iosApp`: iOS host application.

## Documentation

- [Product requirements](docs/PRODUCT_REQUIREMENTS.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Replay file format](docs/REPLAY_FORMAT.md)
- [Frozen Replay Format v1](docs/REPLAY_FORMAT_V1.md)
- [Format compatibility policy](docs/FORMAT_COMPATIBILITY.md)
- [Player specification](docs/PLAYER_SPEC.md)
- [Rendering model](docs/RENDERING_MODEL.md)
- [Test plan](docs/TEST_PLAN.md)
- [Player UI implementation](docs/IMPLEMENTATION_PLAYER_UI.md)
- [Diff, resources and screenshot implementation](docs/IMPLEMENTATION_DIFF_RESOURCES_SCREENSHOT.md)
- [PixelCopy screenshot and pixel privacy implementation (deferred)](docs/IMPLEMENTATION_SCREENSHOT_PIXEL_PRIVACY.md)
- [Portable replay encryption and local access-control implementation](docs/IMPLEMENTATION_PORTABLE_REPLAY_ENCRYPTION.md)
- [Binary Protobuf format (M3 / `.replay.pb`)](docs/IMPLEMENTATION_BINARY_PROTOBUF.md)
- [Architecture decisions](docs/ADR/)

## Initial implementation order

1. Define and test `replay-core` models.
2. Implement JSON decoder and Full Snapshot playback.
3. Implement Compose timeline controls.
4. Add Diff Frame support.
5. Add screenshot keyframes and node inspector.
