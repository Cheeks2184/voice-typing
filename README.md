# Voice typing

Android dictation backed by a speech model on [OpenRouter](https://openrouter.ai)
(default: `assemblyai/universal-3-6-pro`). There are two ways to use it, and both share
the same recording, sending and retry logic:

- **HeliBoard mic key.** Tap HeliBoard's mic, talk, tap **Done**. The text is typed in
  and you're switched straight back to HeliBoard.
- **Floating mic button.** With any keyboard (Samsung Keyboard included), a round mic
  button sits just above the keyboard while you're in a text box. Tap it, talk, tap ✓.
  This works the way Wispr Flow does on Android, through an accessibility service.
  It needs Android 13+. On Android 12 the service component is disabled
  (`res/values*/bools.xml`) and its settings switch is hidden, so only the mic key mode
  is offered.

It replaces Polished Recognition for this workflow. It was built because Polished's
model list hides OpenRouter's speech models, its buttons sit under Samsung's 3-button
navigation bar, and it doesn't return to the keyboard after inserting.

## Why this design

- **HeliBoard stays official and offline.** HeliBoard has no internet permission. The
  only app that can reach the network is this one, and it only sends audio you chose to
  record.
- **No runtime dependencies.** Only the Android platform is used (HttpURLConnection,
  AudioRecord, Keystore), so the code is small enough to read in one sitting.
- **Recordings are never lost.** The WAV file stays on disk until the text is inserted
  or you tap Discard. If sending fails, **Try again** re-sends the same audio.
- **Text never lands in the wrong place.** If you switch fields or apps while it's
  transcribing, the text is held and offered the next time the panel opens.

## The floating mic button

- **When it appears.** The feature is on, a keyboard is showing, and the focused box is
  ordinary text: never password or PIN boxes, number pads, apps you've hidden it in, or
  this app itself. It also stays hidden while Voice typing's own HeliBoard panel is the
  keyboard.
- **How text goes in.** Android 13+'s accessibility input-method channel
  (`flagInputMethodEditor`) is used to `commitText` at the cursor, the same way a keyboard
  does. If an app ignores that (checked by reading back the character before the cursor),
  it falls back to a paste: the clip is marked sensitive, and the previous clipboard is
  restored when Android allows reading it. If both fail, a card offers **Copy text**.
- **What the accessibility access is used for.** Only window-change events are
  subscribed to (to find where the keyboard is), plus the input-method channel (to know
  the focused box and type into it). Node text is never read. See
  `res/xml/accessibility_service.xml`.
- **Gestures.** Tap to dictate. Drag to move it: it snaps to the nearest side and
  remembers its height above the keyboard. Long-press for "Hide in this app" (undo in
  settings).
- **Microphone.** Recording starts from the accessibility service. `Recorder` logs each
  recording's peak sample (`adb logcat -s VoiceTypingRecorder`), and a peak of 0 means
  Android withheld the mic. The fallback in that case is a microphone foreground service.

## Setup on the phone

1. Install the APK (see *Build & install*).
2. Open **Voice typing**. On first launch a guided setup starts (`settings/SetupGuide.kt`).
   It shows one plain-language pop-up per step, and each pop-up's button opens the right
   Settings page. When you come back, the next pop-up opens automatically. Steps are
   checked live against the system, so the **Finish setting up** card only lists what's
   actually left:
   - Microphone access.
   - OpenRouter key. Tip: make a separate key for the phone with a credit limit.
   - *HeliBoard mic key:* turn on Voice typing in the keyboard list, and turn off other
     voice input apps such as Polished Recognition or Google voice typing. HeliBoard's
     mic opens the *first* voice app Android lists.
   - *Mic button:* accessibility access. If Android blocks it with "Restricted setting"
     (apps installed from a file), an Unlock pop-up follows automatically and links to
     App info → ⋮ → Allow restricted settings.
3. For the mic key, make sure HeliBoard's voice input key is turned on in its settings.

## Settings

| Setting | Default | Notes |
|---|---|---|
| Speech model | `assemblyai/universal-3-6-pro` | The list shows only OpenRouter's speech models (`output_modalities=transcription`); you can also type any model name. |
| Language | Automatic | Sent as an ISO-639-1 code when set. |
| Words to recognize | none | Sent as `keyterms[]`. If a model rejects them, the request is retried once without them, and that model is remembered for the rest of the session. |
| Return to keyboard after inserting | on | |
| Add a space after inserted text | on | A leading space is always added when needed (smart spacing). |
| Vibrate when recording starts | off | |
| Finish when I stop talking | off | Pause length: 1.5, 2 or 3 seconds. It only arms after real speech has been heard. |

## Architecture

```
app/src/main/java/com/voicetyping/
  dictation/DictationController  Shared state machine: record → send → insert / hold / retry
  dictation/Prompts.kt       Shared wording + choices for every message state
  dictation/Clipboard.kt     Sensitive-marked clipboard for the paste fallback and "Copy text"
  bubble/VoiceBubbleService  Accessibility service: focused-field tracking, keyboard position, typing
  bubble/BubbleOverlay.kt    The floating button / bar / card (TYPE_ACCESSIBILITY_OVERLAY)
  settings/SetupGuide.kt     Guided setup pop-ups and their deep links into Settings
  ime/VoiceTypingIme.kt      InputMethodService for HeliBoard's mic key (uses DictationController)
  ime/PanelView.kt           Shows each panel state; pads for the navigation bar from window insets
  ime/WaveformView.kt        Live level bars
  audio/Recorder.kt          AudioRecord (16 kHz mono, VOICE_RECOGNITION) on a background thread
  audio/WavFile.kt           Streams PCM to a WAV file and patches the header on close
  audio/SpeechActivityMeter  Loudness for the waveform and pause detection for auto-finish
  net/OpenRouterClient.kt    Transcription (multipart), key check, speech-model list, error categories
  net/Multipart.kt           Fixed-length multipart body that streams the file from disk
  settings/SettingsActivity  The app's only screen: setup checklist, preferences
  settings/Prefs.kt          Preferences
  settings/SecretStore.kt    API key encrypted with an Android Keystore AES-GCM key
  util/TextSpacing.kt        Decides the exact string to insert (spacing rules)
```

**How HeliBoard finds it:** `res/xml/method.xml` declares an auxiliary `voice` subtype.
HeliBoard's mic key calls `InputMethodManager.getShortcutInputMethodsAndSubtypes()` and
switches to the first match. After inserting, the app calls
`switchToPreviousInputMethod()`.

**Panel height** matches HeliBoard's default (783 px of a 2340 px screen on the S23,
about 33.5%). Navigation-bar padding is applied on top from
`navigationBars()`/`tappableElement()` insets. Check it on a device with
`adb logcat -s VoiceTypingPanel`.

**Privacy:** `allowBackup=false` plus `data_extraction_rules.xml` exclude everything from
cloud backup and device transfer. Only three permissions are requested: microphone,
internet and vibrate. The accessibility service is optional and off until you turn it on.

## Limits

- Five minutes per recording, with a warning at 4:30. OpenRouter's upstream providers
  give up after about 60 seconds of processing, so very long single requests are risky.
  Splitting long recordings into chunks would be the next step if that's ever needed.
- 25 MB multipart cap: 5 minutes of 16 kHz mono WAV is about 9.6 MB.

## Build & install

Toolchain: AGP 9.5.3 (built-in Kotlin), Gradle 9.6.0 (wrapper), JDK 17, compile/target
SDK 36, min SDK 31. `local.properties` points at `~/Android/Sdk` and is not committed.

```bash
./gradlew testDebugUnitTest      # unit tests (pure logic)
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release build (signed, minified): `./gradlew assembleRelease` →
`app/build/outputs/apk/release/app-release.apk`. Copy it to `dist/VoiceTyping-<version>.apk`
for sharing (`dist/` is gitignored).

Wireless install: on the phone, go to **Settings → Developer options → Wireless
debugging → Pair device with pairing code**, then run `adb pair <ip:port>` followed by
`adb connect <ip:port>`.

## Sharing with friends

The APK has no key or personal data in it. Each person pastes their own OpenRouter key,
which is encrypted on their phone, and pays for their own usage (about $0.005 a minute).

- **Signing key.** Release builds are signed with `keystore/release.jks`, using the
  passwords in `keystore/keystore.properties`. Both are gitignored. **Back this folder up.**
  Android only accepts an update signed with the same key. If the key is lost, everyone
  has to uninstall, which wipes their settings, before they can install a new version.
  Debug builds use the per-machine debug key, so a phone can't switch between a debug
  build and a release build without uninstalling.
- **Updates.** Bump `versionCode` (and `versionName`) in `app/build.gradle.kts` for every
  build you hand out. Otherwise Android treats it as the same version.
- **What friends will see when installing:**
  - Samsung's **Auto Blocker** (Settings → Security and privacy) blocks app files from
    outside the stores. It has to be off to install.
  - Android asks them to allow installs from whichever app opened the file (Files,
    Chrome, a messaging app).
  - Play Protect may warn about an unknown app ("Install anyway").
  - Accessibility for the mic button is a **"Restricted setting"** for apps installed
    from a file. Tapping the switch shows "For your security, this setting is currently
    unavailable." The fix is App info → ⋮ → **Allow restricted settings**, then turning
    the switch on again. Android only adds that menu item after the switch has been
    blocked once. Since 1.1, setup handles this automatically: on returning from
    Accessibility settings with the switch still off, `SetupGuide.mayBeRestricted()`
    (install source plus the `access_restricted_settings` app-op) triggers an **Unlock**
    pop-up that opens App info.
- **Google's developer verification.** Since 30 Sep 2026, certified Android phones in
  Brazil, Indonesia, Singapore and Thailand only install apps from verified developers.
  Google plans to extend this worldwide in 2027. Workarounds Google has described:
  installing with `adb`, an "advanced flow" in developer settings, or a free hobbyist
  developer account that allows a small number of devices. Check
  https://developer.android.com/developer-verification before relying on any of them.
- **Requirements.** Android 12+ for the HeliBoard mic key and Android 13+ for the floating
  mic button.
