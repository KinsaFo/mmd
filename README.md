# MikuMikuAndroid

MMD-style viewer for Android. Kotlin, Jetpack Compose, OpenGL ES 3.x (raw GLES30), Hilt, single module.

## Build & install
1. Open this folder in **Android Studio** (Koala or newer, JDK 17). Let Gradle sync (it downloads Gradle 8.7).
2. Plug in a device (Android 8.0+, OpenGL ES 3.2) and press **Run**.
   CLI alternative: `gradle wrapper --gradle-version 8.7` once, then `./gradlew installDebug`
   (APK: `app/build/outputs/apk/debug/app-debug.apk`).
3. Unit tests: `./gradlew test`

## Using it
- **+ Model → Sample**: loads the bundled sample model + dance + camera (press Play).
- **+ Model → Folder / ZIP**: pick a folder or .zip containing a `.pmx` **or `.pmd`** and its textures (bmp/png/jpg/tga/sph/spa).
- **Motion**: pick a `.vmd` (bones, morphs, camera) or `.vpd` (pose). Applies to the model selected in **Models**.
- Timeline (Physics chip toggles the Verlet physics; VMD IK on/off keys are honoured): play/pause, loop, scrub. One finger orbits, two fingers pan + pinch zoom.
  If the VMD has camera keys, **Cam: motion** plays them; touching the screen switches back to free camera.

## Layout
parser/ (PMX, VMD/VPD) · model/ (data classes) · anim/ (interpolation, skeleton, IK, morphs) ·
physics/ (Verlet) · engine/ (SceneState, 60 Hz loop, import) · render/ (GLES30) · ui/ (Compose, ViewModel)

Data flow: UI -> ViewModel -> SceneStore (SceneState) <- game-loop thread -> immutable pose snapshots -> GL thread.

## Controls
Top bar: + Model, Motion, Music (synced to the timeline), Models, Face (expression sliders), Settings (loop, outline, physics, ground shadow, speed, light, FOV, reset physics), Photo (saves a PNG to Pictures/MikuMikuAndroid).
Timeline: Play/Pause, -1/+1 frame, scrub, camera mode.

## Tests
`./gradlew test` (sample files are in `app/src/main/assets/samples`). To verify the real MMD PMD models:
`MMD_DIR=/path/to/MikuMikuDanceE_v932x64 ./gradlew test`
