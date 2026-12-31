# Luna Chime

Luna Chime is an alarm clock for Android 8.0 and later. Set schedules with weekly intervals, time windows or cron, share settings across alarms and change a single ring without editing a recurring schedule. The app also includes reminders, timers, a stopwatch and a world clock.

[Download an APK](https://github.com/LunaFOSS/lunachime/releases) · [Build and verify](#build-and-verify) · [Contributing](CONTRIBUTING.md)

<p>
  <img src=".github/images/alarms.png" width="23%" alt="Alarm list with a weekday interval and a daily alarm">
  <img src=".github/images/weekly.png" width="23%" alt="Tuesday and Sunday selected every two weeks">
  <img src=".github/images/profile-editor.png" width="23%" alt="Profile editor with sound, vibration, snooze and dismissal settings">
  <img src=".github/images/timers.png" width="23%" alt="Two running timers with separate pause and reset controls">
</p>

## Install and set up

1. Download `LunaChime-<version>.apk` from [Releases](https://github.com/LunaFOSS/lunachime/releases). Open it on your phone and allow installation from the app you used to open it if Android asks. Each release includes a SHA-256 checksum and a signing certificate report.
2. Open **Settings → Alarm access**. Check exact alarms, notifications and full-screen access. **Display over other apps** is optional. It allows a persistent top bar and helps full-screen alarms open over other apps.
3. Tap **Alarms → New alarm**, open the schedule, then choose a time. Use **Test alarm** to preview the current settings before saving. Schedule a short alarm and lock the screen to check delivery, alarm volume and Do Not Disturb on your phone.

For updates, install an APK signed with the same key. Before switching between builds signed with different keys, [export a backup](#backups-and-privacy) outside the app. Android may require uninstalling the existing build, which clears its local data and scheduled alarms.

On wide screens, the main navigation moves to the side. In the alarm editor, scroll the schedule and alarm details independently. If the filter buttons don’t fit beside the next alarm, open the filter menu next to **Sort**.

## Schedules and exceptions

| To do this | In the app |
| --- | --- |
| Ring on Tuesday and Sunday every other week | Choose **Weekly**, select both days and set **Repeat → Every 2 weeks**. Pick the first active week. Weeks start on Monday. |
| Ring every ten minutes on weekday mornings | Choose **Interval window**, select the weekdays, first and last times and interval. A window can cross midnight. |
| Make an exception for tomorrow | Use **Skip next** on the alarm card or open **Manage rings** in its menu to skip a day or the rest of a sequence. |
| Move just the next ring | Use the five-minute controls or choose a time in **Manage rings**. Moving past another interval skips it. The app asks for confirmation. Notification shortcuts apply immediately. |
| Delay one sequence | For a cron or interval alarm, open **Manage rings → Delay next sequence**. Choose a duration and check the ring count and new times. Use **Undo delay** before the original start time to restore the sequence. |
| Add a single ring to a recurring alarm | Select **Manage rings → Add extra ring**. The extra ring uses that alarm's settings. |
| Check delivery | Open **Upcoming** and expand a row to see all rings that day. **Skips** lists active exceptions. **History** shows outcomes and reasons for missed alarms. |

A sequence includes all cron matches on one date in the alarm’s time zone, or one interval window, including any part after midnight. A delay starts with the next scheduled ring. For example, at 11 PM you can move tomorrow’s 7:00, 7:15 and 7:30 AM rings to 9:00, 9:15 and 9:30 AM. If a sequence has started, only the remaining rings move. Extra rings and later sequences keep their times.

Schedules also support one-time alarms, daily repeats, specific dates, countdowns and time zones. A local time inside a daylight saving gap moves forward by the gap. A time that occurs twice uses the earlier offset.

### Cron

Choose **Schedule → Cron** and tap a field to edit it. **Apply** keeps the entire schedule. In **Manual**, enter one five-field expression per line, in minute, hour, day of month, month and weekday order. For example, these two expressions ring every 15 minutes from 7:00 through 7:45 on weekdays and once at 9:30 on weekends.

```text
*/15 7 * * MON-FRI
30 9 * * SAT,SUN
```

Expressions share a time zone and date range. Simultaneous matches ring once. Sunday is `0` or `7`. When neither day field starts with `*`, a match on either day field is sufficient.

## Profiles and alarm behavior

A **profile** holds reusable settings. A **group** collects alarms and can assign one profile to them. An alarm can follow its group, select a profile directly or use no profile.

Individual settings take precedence over profile settings, then **Settings → Alarm defaults**, then the built-in values. Changes to inherited values apply to existing alarms. **Use profile** removes an override. An explicit **On** or **Off** stays fixed even when the profile changes.

- Choose a full-screen alarm or top bar. Configure sound, fade-in, vibration, screen brightness and spoken messages. A custom volume temporarily changes Android's alarm stream. The preview slider plays the selected sound.
- Give pre-alarms and post-alarms independent settings. Set snooze limits, shorten successive snoozes or increase the volume. Require typing, math, memory or tapping to dismiss or snooze.
- Use **Protection** to restrict edits near the next ring. Ordinary skips and skips within a sequence have separate controls.
- Use **Upcoming → Reminders** for an audible notification. **Clocks** contains timers, stopwatch laps and world clocks. Manage notification categories under **Settings → Notifications**.

## Delivery and Android limits

Luna Chime registers alarms with Android and restores them after a reboot. A ringing alarm takes priority over another alarm due at the same time. The missed ring appears in History. A main alarm can replace its own pre-alarm, and scheduled alarms take priority over previews.

Android may show a notification while the phone is unlocked. Battery restrictions, alarm access, ringer settings and notification channels can affect delivery. A powered-off phone cannot ring. After force-stopping the app, open it again to restore scheduling. On startup Luna Chime checks for missed alarms. Large collections can reach Android's alarm registration limit, especially with multiple stages and snoozes.

## Backups and privacy

Luna Chime has no internet permission, account, analytics or crash reporting. It stores alarm data in device-protected storage so alarms can run before first unlock. System notifications and the ringing screen can show names and messages. Speech uses the selected Android text-to-speech engine. That engine and any document provider you choose have their own privacy and network settings.

Under **Settings → Export and import**, choose between two plain-text JSON files. Keep both private.

- **Export settings** lets you select individual preferences and alarm defaults. **Import settings** shows changes and warnings for review.
- **Export backup** includes alarms, pins, profiles, groups, skips, history, defaults and preferences. **Restore backup** replaces these after confirmation and respects protection rules. Running sessions, timers, reminders, stopwatch state, audio files and document permissions stay on the device.

After restoring, check alarm access, reselect custom sounds as needed and verify the next rings. Before first unlock, custom sounds and speech may be unavailable. An inaccessible alarm sound falls back to the bundled chime.

## Build and verify

Use the Gradle wrapper with JDK 25, Android SDK Platform 37.0, Build Tools 36.0.0 and platform tools. Set `ANDROID_HOME` or put `sdk.dir=/path/to/Android/Sdk` in an untracked `local.properties`. Windows users can run `gradlew.bat`.

```sh
./gradlew :check :app:assembleDebug :app:assembleRelease
```

This runs source and license checks, core and Android JVM tests, release lint and both builds. Install `app/build/outputs/apk/debug/app-debug.apk` for development. The optimized release APK is unsigned by default. See [signing and releases](CONTRIBUTING.md#release-signing) for local signing and GitHub Actions.

## License

Copyright © 2026 Luna Chime contributors. Luna Chime is licensed under the [GNU General Public License, version 3 only](LICENSE) (`GPL-3.0-only`). [Third-party components](THIRD_PARTY_NOTICES.md) retain their own licenses. Both are available offline in **Settings → About → Open source licenses**.
