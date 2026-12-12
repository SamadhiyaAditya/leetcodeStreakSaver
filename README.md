# Streak Saver (LeetCode Streak Saver)

An Android app that protects your daily LeetCode streak by checking whether you have submitted a solution for the day and automatically resubmitting one of your past accepted solutions before the daily reset if needed.

## Features

- **Live status dashboard:** Shows whether you're safe for today, not submitted yet, or logged out, along with a countdown to the daily LeetCode reset (`00:00 UTC` / `5:30 AM IST`).
- **Manual controls:**
  - **Save streak now** — Immediately checks today's submissions and resubmits a random recent accepted solution if you haven't submitted today.
  - **Check now** — Checks your current submission count for today and posts a notification.
  - **Test run** — Performs a dry run (`Mode.DRY`) that selects a past accepted solution without submitting it.
- **Automated background schedule (IST):**
  - **Health checks:** 8:30 AM and 3:30 PM
  - **Reminders:** 9:30 PM, 1:30 AM, and 3:30 AM (if no submission yet)
  - **Low-battery protection:** Checks every 30 minutes between 7:30 PM and 3:30 AM; auto-submits early if battery is `≤ 15%` and not charging.
  - **Auto-submit:** 4:00 AM using `AlarmManager.setAlarmClock` (when exact alarms are permitted) to wake the device from deep sleep, with a 10-minute retry on transient errors.
- **Session & reboot resilience:**
  - Warns when your `LEETCODE_SESSION` cookie is within 3 days of expiring.
  - Uses device-protected storage and a cookie backup (`BackupJar`) so background checks continue working after a reboot even before the phone is unlocked.
- **Setup checklist & activity log:** In-app checklist for login, notifications, exact alarms, battery optimization exemption, and auto-revoke settings, plus an expandable activity log.

## Requirements

- Android 8.0 (API 26) or higher (`minSdk = 26`)
- LeetCode account (log in via username/password or GitHub inside the in-app WebView; Google login is not supported in WebView)

## Building & Running

1. Open the project in Android Studio.
2. Connect an Android device (with USB debugging enabled) or start an emulator.
3. Click **Run** (`:app`) or build from the terminal:
   ```bash
   ./gradlew :app:assembleDebug
   ```

## First-Time Setup on Device

1. Grant **Notifications** permission when prompted.
2. Tap **Log in** in the Setup checklist and sign in to LeetCode.
3. Allow **Exact alarms** (Android 12+), set **Battery** to **Unrestricted**, and disable **Pause app activity if unused** using the **Fix** / **Allow** buttons in the Setup checklist.
4. Use **Check now** and **Test run** to verify everything works before relying on overnight runs.

## Project Structure

- `app/src/main/java/com/lss/leetcode_streak_saver/MainActivity.kt` — Material 3 dashboard UI, status checks, setup checklist, and activity log.
- `app/src/main/java/com/lss/leetcode_streak_saver/LoginActivity.kt` — WebView-based LeetCode login and session cookie capture.
- `app/src/main/java/com/lss/leetcode_streak_saver/Core.kt` — Alarm scheduling, foreground service (`StreakService`), runner logic, cookie storage, and LeetCode GraphQL/submission client.
- `app/src/main/AndroidManifest.xml` — Permissions, foreground service, and boot/time-change broadcast receiver declarations.
