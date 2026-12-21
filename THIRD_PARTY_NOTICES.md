# Third-party notices

Luna Chime is licensed under [GPL-3.0-only](LICENSE). The APK packages that text at `assets/licenses/luna-license.txt`. **Settings → About → Open source licenses** also displays the [dependency inventory](app/src/main/assets/third-party-notices.txt) and the [Apache License 2.0](app/src/main/assets/licenses/Apache-2.0.txt).

## Release dependencies

The inventory lists exact Maven coordinates, including transitive modules, platform artifacts and bills of materials. R8 can remove unused code.

| Component | License | Source |
| --- | --- | --- |
| AndroidX, including Activity, Core, Lifecycle, Jetpack Compose, Material 3, Emoji2 and Graphics Path | Apache-2.0 | [AndroidX](https://android.googlesource.com/platform/frameworks/support/) |
| Material icons supplied by Compose | Apache-2.0 | [Material Design Icons](https://github.com/google/material-design-icons) |
| Kotlin standard library | Apache-2.0 | [Kotlin](https://github.com/JetBrains/kotlin) |
| Kotlin coroutines and serialization | Apache-2.0 | [Coroutines](https://github.com/Kotlin/kotlinx.coroutines), [serialization](https://github.com/Kotlin/kotlinx.serialization) |
| JetBrains annotations | Apache-2.0 | [Java annotations](https://github.com/JetBrains/java-annotations) |
| Guava ListenableFuture | Apache-2.0 | [ListenableFuture](https://repo.maven.apache.org/maven2/com/google/guava/listenablefuture/1.0/) |
| JSpecify annotations | Apache-2.0 | [JSpecify](https://github.com/jspecify/jspecify) |

For version-specific sources, look up the coordinates in [Google Maven](https://maven.google.com/) for AndroidX and [Maven Central](https://repo.maven.apache.org/maven2/) for other libraries. Use the corresponding source archives where available.

## App assets and tooling

The launcher artwork and synthesized alarm chime are part of Luna Chime. The app uses system fonts. The screenshots in the README show the app with fictional data.

The [Gradle wrapper](https://github.com/gradle/gradle/blob/master/LICENSE) uses Apache-2.0. The Android Gradle Plugin, Kotlin compiler and AndroidX testing libraries use Apache-2.0. [JUnit 4](https://github.com/junit-team/junit4/blob/main/LICENSE-junit.txt) uses EPL-1.0. [Robolectric](https://github.com/robolectric/robolectric/blob/master/LICENSE) uses MIT. These tools and test libraries are outside the release runtime.

## Maintaining the notices

Run `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` after changing dependencies. Inspect the resolved POMs, parent licenses, bundled notices and any native code or data. Update the table, inventory and packaged license texts together. Run `./gradlew :app:checkReleaseNotices` to detect missing or obsolete coordinates and a mismatch between the packaged GPL and `LICENSE`. Review any new terms separately.
