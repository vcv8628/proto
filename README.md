# AI Assistant (Kotlin + Jetpack Compose + Gemini)

Implements the "Full-Scale Android AI Assistant Blueprint": floating screen-assist bubble, notification
auto-reply, missed-call responder, Gmail sender and a three-tier memory engine.

## How to build the APK in Android Studio
1. Extract this ZIP folder.
2. Open Android Studio and choose **File > Open**, then select the extracted `AIAssistantAndroid` folder.
3. Wait for Gradle Sync to finish (JDK 17, Android SDK 35 required; Android Studio offers to install them).
4. Go to **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
5. Once complete, click **locate** in the notification popup to get `app-debug.apk`.

## Build the APK on GitHub (no Android Studio needed)
1. Create a GitHub repo. Upload `AIAssistantAndroid.zip` as-is (Add file > Upload files).
2. Add file > Create new file. Name it `.github/workflows/build.yml` and paste the contents of the `build.yml` provided
   (it is also inside this project). Commit.
3. Open the **Actions** tab, wait ~5-10 minutes for "Build APK" to turn green, open the run and download the
   **AIAssistant-debug-apk** artifact (a zip containing `app-debug.apk`). Install it on your phone.
4. Optional: Settings > Secrets and variables > Actions > New secret named `GEMINI_API_KEY` bakes your key into the
   APK as the default, so you don't have to paste it in the app. Anyone who gets that APK can extract the key, so
   don't share it. If you skip this, paste the key in the app's Setup tab instead.

## First run (in the app, "Setup" tab)
1. Paste a free **Gemini API key** from https://aistudio.google.com/apikey and press Save.
2. Grant permissions you want:
   - *Notifications, phone & SMS* - missed-call responder.
   - *Display over other apps* - floating bubble.
   - *Notification access* - reading/replying to WhatsApp & SMS notifications.
     On Android 13+ for sideloaded APKs: Settings > Apps > AI Assistant > ⋮ > **Allow restricted settings**, then grant access.
3. Turn ON the floating assistant. Tap the bubble in any app: Solve / Explain, Summarize, or Ask.
   Android asks for screen-capture consent every time (this is an OS rule and is what keeps it single-shot).

## Gmail (optional)
Gmail sending uses Google Sign-In with the `gmail.send` scope. For it to work you must, once:
1. Create a Google Cloud project, enable the **Gmail API**.
2. Configure the OAuth consent screen (add yourself as a test user).
3. Create an **OAuth client ID of type Android** with package `com.example.aiassistant` and the SHA-1 of your
   debug keystore (`./gradlew signingReport`).
Without this, sign-in fails with code 10 / 12500. Everything else works without it.

## How the blueprint rules are implemented
| Rule | Where |
|---|---|
| 1. Pre-filter before AI | `SmartNotificationService.kt` (`NotificationFilter`): package allow-list, ongoing/summary/promo/OTP/group filtering, de-duplication, 60 s per-sender auto-reply cooldown |
| 2. Downscale + compress | `ImageOptimizer.kt`: longest edge 1280 px, WebP (API 30+) / JPEG at 75% |
| 3. Single-shot MediaProjection | `CaptureActivity` -> `ScreenCaptureService`: one frame, `image.close()`, projection/VirtualDisplay/reader released, service stops. Bubble is hidden during capture |
| 4. Charging-only consolidation | `MemoryConsolidatorWorker.kt`: 24 h periodic, `setRequiresCharging(true)` + `setRequiresDeviceIdle(true)` |

Memory tiers: working memory (LRU, 5 turns / 1,500 tokens) in `MemoryManager`; `episodic_logs` (7-day window);
`core_facts` (max 100, deduplicated, decaying, ~400 tokens injected). The **Memory** tab lets you view, edit and
delete every learned fact.

## Notes and deviations from the blueprint
- **Gemini calls use the REST API** (no SDK dependency). Text calls time out at 15 s with 3 attempts and exponential
  backoff. Vision calls use 45 s because screen solving (especially with Pro) rarely finishes in 15 s.
  Default screen model is Flash; switch to Pro in Setup.
- **Missed calls** use a manifest `PHONE_STATE` receiver rather than `TelephonyCallback`, so no service must stay
  alive and the caller's number is available. The RINGING -> IDLE (no OFFHOOK) logic is as specified.
- **Memory retrieval** uses keyword/tag scoring in Kotlin instead of FTS4.
- Replying to WhatsApp works only while the notification (and its Reply action) still exists (10-minute cache).
- Android shows a notification while the floating assistant is on; this is mandatory for foreground services.

## Privacy
- Screenshots are sent to Gemini only when you tap an action, then discarded. Screen text is not stored.
- Prompts include learned facts and recent activity summaries (contact names, not phone numbers).
- Auto-replies are sent without review while Auto-reply is ON; the prompt tells the model never to invent
  commitments and to admit being an automated assistant if asked. Keep it OFF if you don't want that.
- The API key is stored in app-private storage (backups disabled), not encrypted.
