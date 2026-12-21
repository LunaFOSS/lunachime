# Working on Luna Chime

Luna Chime is a Kotlin and Jetpack Compose clock for Android 8.0 and later. See [README](README.md) for user workflows and [CONTRIBUTING](CONTRIBUTING.md) for builds and signing. Leave changes in the working tree unless the maintainer requests a specific Git or publication action.

## Architecture

| Location | Responsibility |
| --- | --- |
| `core/src/main/kotlin/com/lunachime/core` | Android-independent models, settings resolution, protection, challenges, recurrence, cron, timers and stopwatch arithmetic. Pass time, zones and randomness explicitly where they affect outcomes. |
| `app/.../data` | `AppRepository` owns mutations and the atomic store. `StateCodec` validates alarm backups. `RuntimeCodec` reads device state. `SettingsTransfer` handles selective imports. |
| `app/.../runtime` | `AlarmScheduler` registers events. `AlarmRuntime` owns sessions. `ClockReconciler` handles clock changes. `MissedAlarmRecovery` checks gaps. `RingingService` owns foreground presentation and output. Timers, reminders and stopwatch notifications have independent delivery paths. |
| `app/.../ui` | `LunaChimeApp` routes screens and editors. Compose observes repository state. Editors hold drafts through recreation until the user saves. |
| `MainActivity` and `AlarmActivity` | App navigation and lock-screen interaction run in separate tasks. Dismissing a ring returns to the previous activity. |

## Alarm invariants

- Schedule one next event per eligible stage plus persisted snoozes with Android. Keep actual delivery independent of a visible activity, a running process and in-memory delays. Preserve Direct Boot, including device-protected storage and the bundled fallback chime. Keep receiver work bounded and always finish asynchronous broadcasts.
- Use `Recurrence` and `alarmRules` for delivery, recovery and upcoming rings. A sequence belongs to the date it starts, including after midnight. Use the schedule's zone for recurrence and the device zone for agenda dates. Move nonexistent local times forward through a gap and use the earlier offset during an overlap. Deduplicate coincident cron rules and extra rings.
- Recurring alarms follow civil time. Countdowns, timers and snoozes use elapsed deadlines within a boot and saved wall deadlines across reboots. Keep checkpoints and delivery keys consistent when a clock changes. An edit must never invent missed rings before the schedule took effect.
- Commit state and runtime together before notifying observers. Preserve unreadable files. Validate before replacing data and keep protection checks inside repository operations, including defaults, groups, profiles and imports. Respect separate permissions for ordinary skips and skips within an active sequence.
- A real ring blocks unrelated rings, which are recorded as missed. A main ring supersedes its own pre-alarm. Scheduled alarms take precedence over previews. Preserve challenge progress, snooze limits and atomic session handoff across restarts.
- Bind actions to the intended session, occurrence or timer run. Reject stale or repeated actions. Route buttons, overlays, gestures and notification actions through the same challenge checks. Keep internal components unexported and pending intents immutable.
- Release wake locks, overlays, listeners and media resources when their owner stops. Restore temporary volume changes only while the app still owns them. Audio previews must yield to ringing alarms.

## Configuration and privacy

- Resolve individual overrides, then the effective profile, alarm defaults and built-in values. An explicit value can match its source and still be pinned. Keep the source and reset action visible when appropriate. Pre- and post-alarm settings have independent namespaces. Extend the schema, editors, transfer format, runtime and tests together.
- Keep alarm backups, selective settings files and local runtime state distinct. External files cannot restore sessions, challenge progress or device delivery queues. Treat input as untrusted, bound reads and preserve the import review. Avoid speculative migrations, aliases and fallbacks for obsolete app formats. Preserve platform compatibility across the supported API range.
- Keep the app offline. No telemetry, diagnostic uploads, device administration or accessibility service. Keep alarm labels, challenge answers, document URIs, backups and credentials out of logs, screenshots and fixtures. Use synthetic test data.
- Respect the muted themes, system clock and interface size settings. Use short functional labels. Preserve touch targets, accessibility semantics, keyboard access and state restoration. Keep specific consequences visible in confirmations.

## Code and documentation

Follow Kotlin conventions and `.editorconfig`. Prefer direct code, shared rules and small changes with a clear owner. Keep blocking work off the UI thread. Add dependencies only when justified and review their licenses and release behavior.

Comments and documentation describe **how the app works now**. Explain non-obvious constraints, ordering and failure modes. Remove comments that repeat code or names. Keep historical explanations, comparisons with past implementations, descriptions of removed features and development diaries in Git history or release notes. Update the relevant guide alongside changes to behavior or commands.

## Verification

Use the [documented toolchain](README.md#build-and-verify) and one Gradle invocation at a time in a checkout.

```sh
./gradlew :core:test --tests '*CronRecurrenceTest'
./gradlew :app:testDebugUnitTest --tests '*AlarmRuntimeTest'
bash .github/scripts/test-ci.sh
./gradlew :check :app:assembleDebug :app:assembleRelease
```

Keep tests that protect distinct behavior. Exercise real mutations, persistence and externally observable results. Avoid assertions about private implementation details, redundant cases and tests that only create artifacts. Keep optional development tools opt-in. Cover time boundaries, DST transitions, overnight skips, stale actions, interruptions and protected edits when relevant. Run the full command before handing off a release change. Review lint and compiler warnings. Check [notices](THIRD_PARTY_NOTICES.md) when dependencies change.

### Device checks

JVM and Robolectric results cannot establish delivery on a phone. Report exactly which checks ran.

1. Test a scheduled alarm through screen lock, long idle, application process death, reboot before unlock and an update. Check exact alarm and notification access, battery restrictions, missed delivery after power-off or force-stop and overlap handling.
2. Check full screen and the top bar with and without overlay access. Exercise challenges with the keyboard open, Back, Home, notification dismissal and stale actions. Verify the previous task returns after dismissal.
3. Test custom and unavailable sounds, preview volume, system volume changes during playback, fade, looping, vibration, brightness, speech, silent mode and Do Not Disturb. Verify cleanup.
4. Check snoozes, independent stages, interval skips, adjusted and extra rings, time changes and backup restore. Confirm protection holds for imports and profile changes.
5. Exercise timer completion, stopwatch actions, reminders and upcoming notification controls while locked. Check disabled categories, large text and rotation.

## Distribution

Keep `com.lunachime.app` stable. Increment `versionCode` and set `versionName` in `app/build.gradle.kts`. Release builds use R8 and resource shrinking. Ordinary builds produce unsigned releases. Use `-PsignReleaseWithDebugKey=true` only for local tests. The maintainer uses `build-release.sh` with the dedicated external keystore. Never read, create, upload or replace signing material without explicit permission.

Follow [the release checklist](CONTRIBUTING.md#github-releases). Keep Actions pinned to full commits. Signing uses a verified unsigned artifact from the same source commit, without checking out or running project code in the signing job. Only the matching version tag in the official repository can prepare a draft. Keep publication manual. Never commit build products, distribution files, keys or local configuration.
