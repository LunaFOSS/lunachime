# Contributing to Luna Chime

Use the [bug report](.github/ISSUE_TEMPLATE/bug_report.yml) for reproducible problems. Include the app build, phone, Android version, relevant access settings and an example schedule with a time zone. Redact personal routines, messages, file locations and notifications. Keep backups, settings files and signing information private. For a substantial change, discuss the use case in an issue first.

## Development

Follow the [build instructions](README.md#build-and-verify). Read [AGENTS.md](AGENTS.md) for alarm delivery, storage and privacy constraints. Keep Android-independent behavior in `core`. Put Android storage, scheduling and UI in `app`. Keep changes focused and follow Kotlin conventions and `.editorconfig`.

```sh
./gradlew :check :app:assembleDebug :app:assembleRelease
bash .github/scripts/test-ci.sh
```

The root check runs source hygiene, packaged license and dependency checks, core tests, Android JVM tests and release lint. Run the shell checks on Linux with Bash, jq and GNU coreutils. Add a regression case when it protects a real failure mode. Document current behavior and keep change history in the pull request and release notes.

Include your verification results in the pull request. Identify which [device checks](AGENTS.md#device-checks) you ran and any limitations. If the UI changes, include a screenshot with synthetic data.

## Continuous integration

[Build and test](.github/workflows/ci.yml) runs on pushes, pull requests and manual dispatches. It caches Gradle dependencies and preloads the Robolectric SDKs and native runtime using [pinned SHA-256 checksums](.github/scripts/robolectric.sha256). Update the hashes from trusted artifacts when changing Robolectric or test SDKs.

To exercise the CI dependency setup locally, run the following in a subshell on Linux with curl and the Android toolchain available.

```sh
(
    set -eu
    export LUNA_ROBOLECTRIC_DIR="$(mktemp -d)"
    bash .github/scripts/prepare-robolectric.sh "$LUNA_ROBOLECTRIC_DIR"
    bash .github/scripts/ci-gradle.sh :check :app:assembleDebug :app:assembleRelease
)
```

The wrapper retries transient dependency failures with alternate Maven Central endpoints. A failed test or lint check stops verification. When updating Gradle, verify both the wrapper JAR digest in CI and the distribution digest in the wrapper properties against [Gradle's checksums](https://gradle.org/release-checksums/).

## Release signing

`./gradlew :app:assembleRelease` produces `app/build/outputs/apk/release/app-release-unsigned.apk`. For local testing of optimized code, use `./gradlew :app:assembleRelease -PsignReleaseWithDebugKey=true`. Keep debug-signed builds for testing only.

For local distribution signing, use a trusted checkout after verification. Run [build-release.sh](build-release.sh) with the dedicated keystore already in place.

```sh
./build-release.sh
# An alternative path and alias can be supplied explicitly.
./build-release.sh /path/to/release.jks lunachime
```

The default is `~/LunaSigning/lunachime/release.jks` with alias `lunachime`. The helper prompts privately for passwords. It also accepts `LUNA_KEYSTORE_FILE`, `LUNA_KEY_ALIAS`, `LUNA_KEYSTORE_PASSWORD` and `LUNA_KEY_PASSWORD` in its environment. Scope them to the signing invocation. The helper opts in with `-PsignRelease=true` and disables the persistent Gradle daemon and configuration cache. Missing credentials or conflicting signing modes fail the build.

Verify `app/build/outputs/apk/release/app-release.apk` with Android Build Tools. Save the matching `app/build/outputs/mapping/release/mapping.txt` from the same build. A rebuild may have a different mapping.

## GitHub releases

### One-time setup

1. Enable Actions for `LunaFOSS/lunachime`. Allow the pinned actions in the workflows. Restrict write access, protect release tags and review changes to workflow files. Verification uses read permissions. The release job requests Actions read and Contents write.
2. Use a dedicated [Android signing key](https://developer.android.com/studio/publish/app-signing) for Luna Chime. The certificate is public. Use an appropriate subject and keep a separate record of the SHA-256 certificate fingerprint. Back up the keystore, alias and both passwords securely.
3. Configure these four [repository secrets](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets) under **Settings → Secrets and variables → Actions**. The maintainer's local `~/LunaSigning/setup-signing.sh` can create or verify the key and configure the secrets. Enter `Luna Chime` and confirm `lunachime` and the destination repository. The script is optional and external to this checkout.

| Repository secret | Value |
| --- | --- |
| `LUNA_KEYSTORE_BASE64` | Base64 encoding of the dedicated binary keystore. Treat it as private key material. |
| `LUNA_KEYSTORE_PASSWORD` | Keystore password |
| `LUNA_KEY_ALIAS` | Key alias, normally `lunachime` |
| `LUNA_KEY_PASSWORD` | Private key password, even when identical to the keystore password |

Optionally set the Actions repository variable `LUNA_CERT_SHA256` to the independently recorded SHA-256 fingerprint of this app’s signing certificate. Use hex digits with or without colons. When set, the job stops before signing if the certificate differs.

### Prepare a draft

1. Increment `versionCode` and set `versionName` in [app/build.gradle.kts](app/build.gradle.kts). Use three numeric components and an optional prerelease suffix such as `-rc.1`.
2. Review the release source and notices. Check that **Build and test → Verify** succeeds on the exact commit intended for release.
3. When authorized, push an annotated `v<versionName>` tag for that commit. Tags are visible independently of drafts. Only a matching version tag pushed to the official repository starts [release preparation](.github/workflows/release.yml).

CI serializes verification by commit. It may reuse an unexpired successful build of that commit from a push or manual run in the same repository. Pull request artifacts are ineligible. If verification fails, investigate before rerunning. The signing job downloads the verified unsigned APK, metadata, source commit and mapping. It checks the package, version, alignment, input signature status and remote tag, then reconstructs the keystore for a single signing step. It verifies the signed APK against the selected certificate and removes the temporary keystore.

The job rechecks the tag and existing releases before creating a **draft**. Prerelease tags produce prerelease drafts. If an upload stops partway through, review the draft and its assets manually. The workflow leaves existing drafts and releases untouched. Use a new version for a published update.

### Before publishing

The draft contains four matching assets.

| File | Purpose |
| --- | --- |
| `LunaChime-<version>.apk` | Signed, optimized installer |
| `LunaChime-<version>.apk.sha256` | Installer checksum |
| `LunaChime-<version>-signing-certificate.txt` | Verification report and certificate fingerprints |
| `LunaChime-<version>-mapping.txt` | R8 mapping for retracing crash reports |

Download all four files to an empty folder. With Android Build Tools on your path, set `version` to the version under review and run the checks.

```sh
version=1.0.0
apk="LunaChime-$version.apk"
sha256sum -c "$apk.sha256"
aapt2 dump badging "$apk"
zipalign -c -P 16 4 "$apk"
apksigner verify --verbose --print-certs "$apk"
```

Compare the package, version and signing fingerprint with your records. Test the signed APK on a phone, including an update from an existing official build when available. Review the release notes for setup instructions, known limitations and access to matching source. Publication is a separate manual action.

## Licensing

Contributions use [GPL-3.0-only](LICENSE). Preserve third-party notices and [update the inventory](THIRD_PARTY_NOTICES.md#maintaining-the-notices) whenever dependencies change. For each distributed APK, provide access to its matching corresponding source, including build scripts and required dependency sources. Review the tagged source and [GPL section 6](https://www.gnu.org/licenses/gpl-3.0.html#section6) before publication.

<!-- luna-tools begin -->
## Shared maintenance

This checkout builds independently. You can propose changes here without a second checkout.
The LunaFOSS maintainers sync the Gradle and Robolectric CI helpers, their download tests,
the APK checker and the Dependabot configuration from `luna-tools`. Run
`bash .github/scripts/test-ci.sh` after editing the scripts.

When updating dependencies, review licenses, notices and the final APK permissions.
After building the unsigned release with `ANDROID_HOME` set, run
`python3 .github/scripts/check-apk.py app/build/outputs/apk/release/app-release-unsigned.apk`.
Explain any permission change in the pull request and update `.github/apk-policy.json`
only after verifying why the installed app needs it.
<!-- luna-tools end -->
