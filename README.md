# Voice typing

Android dictation backed by a speech model on [OpenRouter](https://openrouter.ai)
(default: `assemblyai/universal-3-6-pro`), plus **Read aloud**: tap a message in any app
and hear it in a natural voice from one of OpenRouter's text-to-speech models. The app also
**updates itself** from this repository's GitHub releases.

There are two ways to dictate, and both share the same recording, sending and retry logic:

- **Floating mic button.** With any keyboard (Samsung Keyboard included), a round mic
  button sits just above the keyboard while you're in a text box. Tap it, talk, tap ✓.
  This works the way Wispr Flow does on Android, through an accessibility service.
  It needs Android 13+.
- **HeliBoard mic key** *(hidden for now, 1.3.0)*. Tap HeliBoard's mic, talk, tap
  **Done**. The text is typed in and you're switched straight back to HeliBoard. Its
  settings rows and setup steps are hidden wherever the mic button works
  (`Prefs.KEYBOARD_MODE_OFFERED`); the keyboard panel itself still works for anyone who
  already switched it on. Android 12 can't show the mic button (its service component is
  disabled in `res/values*/bools.xml`), so there the mic key mode is still offered. Set
  `KEYBOARD_MODE_OFFERED = true` to bring it back everywhere.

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
  does, and the end is read back to confirm it landed. Any change to the text before the
  cursor also counts as landed, since some apps reformat what's typed (emoji shortcodes,
  smart quotes), so a fallback never pastes a second copy. If the app answers but ignores typed
  text, the text is pasted through the same channel instead. If the app has stopped
  answering on that channel altogether, the text is pasted straight into the focused box
  with the accessibility paste action. Some apps do this after a while, notably Discord and
  messaging apps after a message is sent, and it lasts until the app is restarted. Pastes
  mark the clip sensitive and put the previous clipboard back about 0.6 s later, once even
  slow (web-based) boxes have finished pasting. This happens only if Android allows reading
  the clipboard and it still holds the dictation. Text is never typed blind, and "no answer" is never counted as success. If nothing
  works, a card offers **Copy text**. Logs: `adb logcat -s VoiceTypingBubble`.
- **Text is never silently lost.** The HeliBoard panel also reads back after typing. If
  the app answers neither read, a "Check that your text went in" message offers
  **Copy text** instead of switching straight back to the keyboard.
- **What the accessibility access is used for.** Only window-change events are
  subscribed to (to find where the keyboard is), plus the input-method channel (to know
  the focused box and type into it). Node text is never read: the direct-paste route only
  looks at the cursor position, to decide on spacing. See
  `res/xml/accessibility_service.xml`.
- **Gestures.** Tap to dictate. Drag to move it: it snaps to the nearest side and
  remembers its height above the keyboard. Long-press for "Hide in this app" (undo in
  settings).
- **Microphone.** Recording starts from the accessibility service. `Recorder` logs each
  recording's peak sample (`adb logcat -s VoiceTypingRecorder`), and a peak of 0 means
  Android withheld the mic. The fallback in that case is a microphone foreground service.

## Read aloud

Like the speaker button under a ChatGPT reply, but for any app (Android 13+).

- **Starting it.** Press Android's accessibility button (or gesture), or the **Read aloud**
  quick settings tile. A light dim and a "Tap a message to hear it" hint appear. Tap a
  message. It's outlined for a moment and read aloud, with a small player bar (Stop,
  Pause/Play) at the bottom. Pressing the button again while it's reading lets you pick
  another message. Dragging instead of tapping closes the picker so you can scroll to
  the message first. The picker gives up after 20 seconds. While Read aloud is on screen
  the floating mic button steps aside, and both bars stay at most 480dp wide (centred) on
  tablets and in landscape.
- **Finding "the message".** `readaloud/MessageFinder` follows the accessibility tree
  (what screen readers use) to the item under your finger, then widens it to its whole
  row in the app's tall scrolling list: a Discord message, a ChatGPT reply, an SMS
  bubble. With no list around it, only the tapped item is read. Parts of a long reply that
  are scrolled off screen are still read.
- **Reading just the message.** Short control labels (Copy, Like, reaction counts) and text
  boxes are skipped, but sentence-like text inside a "button" is read, because some apps
  make the whole message tappable. Children of a node that has its own text are read too,
  minus anything the parent already said. The text you tapped always counts, even inside a
  button. Then the body is kept (`MessageFinder.bodyOf`):
  - Timestamps go, and so do delivery statuses at the end ("Delivered", "Read 9:05").
  - The run of header-like pieces at the start goes: names, badges, "replying to …",
    "name, time". A piece is header-like if it has at most three words and 40 characters
    and no sentence ending, and isn't a list item or unspaced script like Japanese.
  - The run stops at the first piece that isn't header-like, so list items and short lines
    after it stay.
  - If every piece is short, only unmistakable headers go: "replying to …", "name, time",
    and all-caps badges like "APP". A short message ("lol") is then read with its author's
    name, rather than risk losing lines. The service also asks Android for views
  apps hide from screen readers (`flagIncludeNotImportantViews`). 1.2.1 read only Discord's
  header. If an app still reads wrongly, `adb logcat -s VoiceTypingReadAloud` logs the
  message's layout: class names and text lengths, never the text.
- **Voices.** Settings → Read aloud lists OpenRouter's speech models
  (`GET /audio/speech/models`, merged with per-character prices from
  `/models?output_modalities=speech`) and each model's voices, with speed where the model
  supports it and a **Play a sample** button. The default is `elevenlabs/eleven-v4-turbo`
  with the voice "sarah". The phone's built-in voices are never used.
- **Voice libraries (Fish Audio).** Fish Audio's models (Drama 3, S3 Pro, S2…) have no
  fixed voice list on OpenRouter (`voice` is free-form). Leaving it empty gives a different
  stock voice each time. For these, **Voice** opens a picker over Fish Audio's own voices
  (`readaloud/VoiceLibrary`, `settings/VoiceLibraryDialog`): the ~700 published by the
  "Fish Official" account (`author_id=d8b0991f96b44e489422ca2ddf0bd31d`), not the uneven
  community library. It shows the most used voices, or search results. Chips filter by
  language (starts on the phone's language, then remembered) and Female / Male (Fish's
  `female`/`male` tags). There's no "any voice" choice, since that gives the random
  voice. ▶ plays the library's own preview clip (free), and picking a voice saves its ID,
  which is sent as `voice`, plus its name for display. Switching to a Fish model starts on
  "Sarah", a Fish Official voice used in Fish's API docs. The listing
  (`GET https://api.fish.audio/model`) needs no account. Only the search words, filters
  and page number are sent there, never your key. The picker has its own
  threads, previews stop when you leave the screen, and paging stops at the listing's
  `accessible_upper_bound`.
- **Playback.** `readaloud/ReadAloudPlayer` cleans the text (`SpeechText`: no markdown
  symbols, links become "link") and splits it into pieces. The first piece is short so
  speech starts quickly, and later pieces are voiced while earlier ones play. Pieces are
  chained gaplessly with `MediaPlayer.setNextMediaPlayer`, at most two ahead (so stopping
  early wastes little). MP3 is preferred, then WAV, then raw PCM (wrapped as WAV, 24 kHz,
  or 44.1 kHz for HeyGen). The player takes transient audio focus (music pauses) and pauses
  for calls.
- **Privacy.** Screen content is read only after you start Read aloud, only for the
  message you tap, and it's sent only to OpenRouter's voice service. Logs record lengths,
  never text: `adb logcat -s VoiceTypingReadAloud`.
- **Its own accessibility service.** Read aloud runs in `readaloud/ReadAloudService`,
  listed as **Voice typing Read aloud** in Accessibility settings. The mic button is
  **Voice typing mic button**. They're separate because Android only passes a shortcut
  press to a service that declares `flagRequestAccessibilityButton` in its XML
  (`res/xml/read_aloud_service.xml`). On Android 11+ the flag is ignored when set at
  runtime (`AccessibilityServiceInfo.updateDynamicallyConfigurableProperties`), and a
  service without it has its whole access switched off and on by the shortcut instead.
  1.2.0 did exactly that: the accessibility button hid and showed the mic button. Declaring
  the flag also makes Android's settings page for the service a single shortcut switch, and
  turning the shortcut on is what turns the service on. That suits Read aloud, but it would
  force a shortcut on anyone using only the mic button, hence two services.
- **Setup.** The checklist asks you to turn on Read aloud's shortcut (Accessibility →
  Voice typing Read aloud → shortcut → accessibility button or another shortcut). That
  one switch grants access and assigns the shortcut. If a shortcut is still set to the
  mic button (read from Android's own `accessibility_button_targets` and the gesture,
  volume-key and quick-settings shortcut lists, in `SetupGuide.shortcutAssigned`), the same
  pop-up asks you to turn that one off first. Until Read aloud can start, its settings card
  shows **Finish setting up Read aloud**. Pressing the shortcut while Read aloud is switched
  off in the app offers **Turn on** right there. The quick settings tile works while the
  service is on.

## Updates from GitHub

- **On the phone.** Settings checks the latest GitHub release at most every 12 hours
  (and on **About → Check for updates**). A newer version shows a card at the top with
  what's new. **Update** downloads it, checks it, and opens Android's installer. The first
  time, Android asks you to allow Voice typing to install apps. After the first in-app
  update, Android may skip the confirmation, since the app becomes its own installer.
  **Not now** hides that version until a newer one comes out.
- **Checks before installing** (`update/AppUpdater`): the SHA-256 must match GitHub's
  asset digest or the `.sha256` file attached to the release. The APK must be this
  package, have a higher versionCode, and be signed with the same certificate as the
  installed app. Android enforces the key as well. A network error while fetching the
  checksum counts as a failed download (try again), not an untrusted release. The copy into
  Android's installer runs in the background, and a half-made install session is
  abandoned if it fails.
- **Publishing a release.**
  1. Bump `versionCode` and `versionName` (`X.Y.Z`) in `app/build.gradle.kts`.
  2. Commit and push to `main`.
  3. Run `scripts/release.sh [notes.md]`. It runs the tests, builds the signed APK,
     writes `dist/VoiceTyping-X.Y.Z.apk` plus `.sha256`, and creates the GitHub release
     `vX.Y.Z` with both attached. The notes file's text is what the update card shows.
  The repository must be public, because the app checks GitHub without logging in.

## Setup on the phone

1. Install the APK (see *Build & install*).
2. Open **Voice typing**. On first launch a guided setup starts (`settings/SetupGuide.kt`).
   It shows one plain-language pop-up per step, and each pop-up's button opens the right
   Settings page. When you come back, the next pop-up opens automatically. Steps are
   checked live against the system, so the numbered steps under the header only list
   what's actually left:
   - Microphone access.
   - OpenRouter key. Tip: make a separate key for the phone with a credit limit.
   - *HeliBoard mic key (Android 12 only for now):* turn on Voice typing in the keyboard list, and turn off other
     voice input apps such as Polished Recognition or Google voice typing. HeliBoard's
     mic opens the *first* voice app Android lists.
   - *Mic button:* accessibility access. If Android blocks it with "Restricted setting"
     (apps installed from a file), an Unlock pop-up follows automatically and links to
     App info → ⋮ → Allow restricted settings.
   - *Read aloud:* its shortcut (Accessibility → Voice typing Read aloud). Same Unlock
     help if Android blocks it.
3. For the mic key, make sure HeliBoard's voice input key is turned on in its settings.

## Design

The settings screen, pop-ups and floating bars share one look (1.3.0, "Studio"):

- **Type:** Atkinson Hyperlegible Next (`res/font`, SIL Open Font License in
  `assets/licenses`), made by the Braille Institute for legibility. Static 400/600/800
  cuts; `ui/Fonts` hands them to code, including the overlays, whose service context
  doesn't get the theme. Scale (sp): 32 app name, 20 headings and pop-up titles, 16–17
  row titles, 14–15 values and body, 13 hints.
- **Colour carries meaning:** teal (`speak`) is dictation, amber (`listen`) is Read
  aloud, on a navy ink base (`res/values*/colors.xml`, light and dark). Recording red and
  the brick-red problem colour stay apart from both.
- **One bold element:** the header's waveform mark (`ui/WaveMark`: teal bars handing over
  to amber, grown in once on first open unless animations are off), the app name, and a
  status line saying what's left to set up or how to use what's on. Everything below is
  quiet: flat groups, inset hairlines, no shadows.
- **Rows** come in four shapes (helpers at the bottom of `SettingsActivity`): feature row
  (icon tile, title, hint, switch), value row, switch row (the whole row is the switch, for
  touch and TalkBack), action row. The column is capped at 640dp in landscape and on
  tablets.
- **Pop-ups** use `Theme.VoiceTyping.Dialog` (a 28dp card from `bg_dialog`), and setup
  pop-ups make their main button a filled pill (`SetupGuide.emphasize`).

Debug builds include `src/debug/.../SnapshotInit`, which draws the app's own windows to a
PNG for emulators whose screen capture comes back black; see its KDoc. Release builds
don't contain it.

## Settings

| Setting | Default | Notes |
|---|---|---|
| Speech model | Universal-3.6 Pro (`assemblyai/universal-3-6-pro`) | Shown by name (the company prefix dropped); a typed-in model shows its ID. The list shows only OpenRouter's speech models (`output_modalities=transcription`); you can also type any model name. |
| Language | Automatic | Sent as an ISO-639-1 code when set. |
| Words to recognize | none | Sent as `keyterms[]`. If a model rejects them, the request is retried once without them, and that model is remembered for the rest of the session. |
| Return to keyboard after inserting | on | HeliBoard mic key only, so shown only where that mode is offered (Android 12 for now). |
| Add a space after your text | on | A leading space is always added when needed (smart spacing). |
| Write numbers as digits | on | English only (language Automatic or English). Spelled-out numbers become digits after transcription; see below. |
| Vibrate when recording starts | off | |
| Finish when I stop talking | off | Pause length: 1.5, 2 or 3 seconds. It only arms after real speech has been heard. |

### Numbers as digits

Speech models differ in whether they write "22" or "twenty two", and OpenRouter has no
setting every model honours (`prompt` reaches only a few providers). So
`dictation/SpokenNumbers` rewrites the transcript on the phone before it's inserted,
following common writing style and staying conservative:

- 10 and up, and any number of more than one word, become digits ("twenty two" → 22,
  "one hundred and five" → 105, "twelve thousand five hundred" → 12,500, "five million"
  → 5 million). One to nine on their own stay words ("one thing"), except with money,
  percent, o'clock or a.m./p.m. ("five percent" → 5%, "twenty dollars and fifty cents" →
  $20.50).
- Years and decades ("nineteen ninety nine" → 1999, "twenty twenty six" → 2026, "the
  nineteen eighties" → the 1980s), decimals ("three point five" → 3.5), ordinals from 10th
  ("twenty first" → 21st, "December twenty second" → December 22nd) and "24/7".
- "three thirty" becomes 3:30 only with a.m./p.m. after it or "at", "by", "until"…
  before it. Number words side by side that aren't one number ("nine eleven") are left
  alone, and so is anything inside a "Words to recognize" entry.

## Architecture

```
app/src/main/java/com/voicetyping/
  dictation/DictationController  Shared state machine: record → send → insert / hold / retry
  dictation/Prompts.kt       Shared wording + choices for every message state
  dictation/Clipboard.kt     Sensitive-marked clipboard for the paste fallback and "Copy text"
  dictation/SpokenNumbers    Spelled-out numbers → digits in English transcripts (pure, unit-tested)
  bubble/VoiceBubbleService  Mic button's accessibility service: focused-field tracking, keyboard position, typing
  bubble/BubbleOverlay.kt    The floating button / bar / card (TYPE_ACCESSIBILITY_OVERLAY)
  settings/SetupGuide.kt     Guided setup pop-ups and their deep links into Settings
  ime/VoiceTypingIme.kt      InputMethodService for HeliBoard's mic key (uses DictationController)
  ime/PanelView.kt           Shows each panel state; pads for the navigation bar from window insets
  ime/WaveformView.kt        Live level bars
  audio/Recorder.kt          AudioRecord (16 kHz mono, VOICE_RECOGNITION) on a background thread
  audio/WavFile.kt           Streams PCM to a WAV file and patches the header on close
  audio/SpeechActivityMeter  Loudness for the waveform and pause detection for auto-finish
  net/OpenRouterClient.kt    Transcription, text-to-speech, key check, model/voice catalogs, error categories
  net/Multipart.kt           Fixed-length multipart body that streams the file from disk
  readaloud/ReadAloudService Read aloud's accessibility service: the shortcut, the tile hook, the bar's position
  readaloud/ReadAloudController  Picker → find message → play; owned by ReadAloudService
  readaloud/MessageFinder    Which message was tapped, and its text (pure, unit-tested)
  readaloud/SpeechText       Cleans text for speech and splits it into pieces (pure, unit-tested)
  readaloud/ReadAloudPlayer  Voices pieces via OpenRouter and plays them back to back
  readaloud/ReadAloudOverlay Picker dim + hint, highlight, player bar, problem card
  readaloud/ReadAloudTileService  "Read aloud" quick settings tile
  readaloud/VoiceNames       Friendly names for provider voice IDs
  readaloud/VoiceLibrary     Fish Audio's own voices: search, filters, descriptions
  settings/VoiceLibraryDialog  "Choose a voice" picker for Fish Audio models
  update/AppUpdater          GitHub release check, download, verification, PackageInstaller session
  update/UpdateResultReceiver  Installer results (confirmation screen, failures)
  update/Versions            Version comparison (pure, unit-tested)
  settings/SettingsActivity  The app's only screen: header + status, update banner, setup steps, Dictation, Read aloud, account
  ui/Fonts.kt                The app typeface in its three weights (also for the overlays)
  ui/WaveMark.kt             The header's waveform mark and its one intro animation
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
cloud backup and device transfer. Four permissions are requested: microphone, internet,
vibrate, and "install apps" (for in-app updates; Android still asks you before it's
allowed). Both accessibility services (mic button, Read aloud) are optional and off until
you turn them on.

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
- **Updates.** Publish with `scripts/release.sh` (see *Updates from GitHub*) and phones
  pick it up from **Check for updates**. Bump `versionCode` (and `versionName`) in
  `app/build.gradle.kts` for every build you hand out, or Android treats it as the same
  version.
- **What friends will see when installing:**
  - Samsung's **Auto Blocker** (Settings → Security and privacy) blocks app files from
    outside the stores. It has to be off to install.
  - Android asks them to allow installs from whichever app opened the file (Files,
    Chrome, a messaging app).
  - Play Protect may warn about an unknown app ("Install anyway").
  - Accessibility (for the mic button and for Read aloud) is a **"Restricted setting"** for apps installed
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
- **Requirements.** Android 12+ for the HeliBoard mic key (offered only on Android 12 for now), and Android 13+ for the floating
  mic button and Read aloud.
