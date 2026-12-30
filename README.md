# WhisperTranscriber

An Android app that transcribes audio files using AI — powered by [Microsoft Azure Speech MAI Transcribe](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/mai-transcribe) or [Google Gemini](https://ai.google.dev/).
Share one or more audio files from a file manager or audio player, pick them in the app, or record audio in the app to queue it for transcription.

---

## Features

- **Multi-provider transcription** — choose between Microsoft MAI Transcribe 2.5 or Gemini (Flash Lite, Helium, Neon, or a custom model)
- **In-app recording** — record from the microphone, including with the screen off; the recording is saved as Ogg-Opus to `Recordings/WhisperTranscriber` and queued for transcription, and one cut off by a crash or restart is recovered when the app next starts
- **Batch processing** — share multiple audio files at once; jobs are staged locally, queued, and processed sequentially
- **Long recordings** — audio longer than a provider handles well in one request is split at pauses and transcribed in parts
- **AI summarization** — generate summaries manually or automatically after transcription, with a separately selected Gemini model and a choice of summary styles or a custom prompt (requires a Gemini API key)
- **Speaker labels** — optionally label distinguishable speakers in Microsoft MAI Transcribe or Gemini transcripts
- **Clean transcripts** — optionally leave out filler words and, where possible, false starts
- **Background sharing** — stay in the sharing app while audio is queued, and receive the transcript or summary in a result notification
- **Transcription history** — all transcripts are saved locally in a searchable Room database, and open in a reader with find-in-text
- **Secure key storage** — API keys are encrypted with AES-256-GCM via Android Keystore and never stored in plaintext
- **Automatic audio conversion** — unsupported formats and Microsoft WAV inputs are converted to 16 kHz mono WAV using Android MediaCodec decoders
- **Copy, share & undo** — copy or share any transcript or summary to any app installed on the device, and take back a deletion or clearing
- **Large screens** — the list and the reader are side by side on tablets and unfolded foldables

---

## Requirements

|                          |                                                        |
|--------------------------|--------------------------------------------------------|
| **Minimum Android**      | 14 (API 34)                                            |
| **Target / Compile SDK** | 36 / 37                                                |
| **JDK**                  | 21 (pinned in `mise.toml`)                             |
| **API key**              | Microsoft Speech **or** Gemini (at least one required) |

---

## Getting Started

### 1. Clone the repository

```bash
git clone https://github.com/AndreaCovelli/WhisperTranscriber.git
cd WhisperTranscriber
```

### 2. Build

Windows:

```bat
gradlew.bat assembleDebug
```

macOS / Linux:

```bash
./gradlew assembleDebug
```

Install JDK 21 (`mise install` provides the pinned one) and the Android SDK (platform 37), and configure `ANDROID_HOME` or
a local, untracked `local.properties`. Use the checked-in wrapper. Run only one
Gradle invocation at a time in this workspace.

The APK will be written to `app/build/outputs/apk/debug/`. Debug builds use the application ID
`com.andreacovelli.whispertranscriber.debug`, so they install next to a released version and keep their own data.

### 3. Run tests

```bat
gradlew.bat spotlessCheck detekt lintDebug --console=plain
gradlew.bat testDebugUnitTest --console=plain
gradlew.bat connectedDebugAndroidTest --console=plain
```

For macOS / Linux, replace `gradlew.bat` with `./gradlew`. With [mise](https://mise.jdx.dev),
`mise run check` runs every check that needs no device. Connected tests need an
attached device or emulator and cover the debug instrumentation suite. JSON export
coverage runs separately against the `minifiedSmoke` build below.

On Linux with KVM, the reproducible managed-device suite is:

```bash
# Permission recreation runs on a fresh install before the general suite grants access.
./gradlew pixel6Api34DebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.andreacovelli.whispertranscriber.NotificationPermissionRecreationInstrumentedTest
./gradlew pixel6Api34DebugAndroidTest --console=plain

# Verify JSON exports with R8 enabled; production release signing is unchanged.
./gradlew pixel6Api34MinifiedSmokeAndroidTest -PinstrumentationBuildType=minifiedSmoke \
  -Pandroid.testInstrumentationRunnerArguments.class=com.andreacovelli.whispertranscriber.HistoryExportInstrumentedTest
```

The `minifiedSmoke` build uses release optimization with debug signing and includes
only the export instrumentation sources in `app/src/androidTest/export/java/`.
Run these Gradle commands sequentially. On a headless host, add
`-Pandroid.testoptions.manageddevices.emulator.gpu=swiftshader_indirect`, as CI does.

### ADB on a headless server

Install Android SDK Platform Tools and add its `platform-tools` directory to
`PATH`. The examples below use `adb` from that installation. A headless server
needs no GUI because authorization and pairing happen on the phone.

#### Recommended: wireless debugging

The phone and server must be reachable on the same LAN or VPN.

1. On the phone, enable **Developer options → Wireless debugging**.
2. Select **Pair device with pairing code**.
3. On the server over SSH, run:

   ```bash
   adb pair PHONE_IP:PAIRING_PORT
   ```

   Enter the six-digit code shown on the phone.

4. Return to the main **Wireless debugging** screen and note its IP address and
   port. This connection port is usually different from the pairing port:

   ```bash
   adb connect PHONE_IP:CONNECTION_PORT
   adb devices -l
   ```

The result should show the device with state `device`. You can then run:

```bash
adb -s PHONE_IP:CONNECTION_PORT shell
./gradlew connectedDebugAndroidTest
```

If the device and server are on different networks, use a VPN such as WireGuard
or Tailscale. Never expose an ADB port directly to the public internet.

#### USB connection

Connect the phone physically to the server, enable **USB debugging**, unlock the
phone, and accept the RSA authorization prompt. Then run:

```bash
adb devices -l
```

If Ubuntu reports insufficient USB permissions:

```bash
sudo apt install android-sdk-platform-tools-common
sudo usermod -aG plugdev "$USER"
sudo udevadm control --reload-rules
```

Log out and back in, reconnect the cable, and retry.

If the server is a VM or container, pass the USB device through to it and ensure
ADB can access the device and open its local port.

See the official Android documentation for
[connecting to a device over Wi-Fi](https://developer.android.com/tools/adb#connect-to-a-device-over-wi-fi).

---

## Configuration

All configuration is done inside the app — no config files or build secrets needed.

1. Open **Settings** (gear icon on the main screen)
2. Select your **transcription provider**
3. For Microsoft Speech, enter your **region or HTTPS base endpoint**
4. Paste the corresponding **API key** and leave the field — the app validates it, then encrypts and saves it on success

### Getting API keys

- **Microsoft Speech**: Create an Azure Speech resource, then copy its key and either its region or HTTPS base endpoint from the Azure portal.
- **Gemini**: Generate a key at [aistudio.google.com/app/apikey](https://aistudio.google.com/app/apikey)

### Custom Gemini model

Select **Custom Model** in either the transcription or summarizer selector in Settings and enter a Gemini model identifier. When you leave the field, the app validates the name against the Google API, saves it on success, and shows the model's display name.

### Summaries, speaker labels, and background sharing

Choose the **Summarizer** model separately from the transcription provider. Enable
**Automatic Summarization** to summarize each transcript as it finishes, including audio
that is already queued; existing transcripts are not summarized retroactively. Automatic
and manual summaries keep running in the background after you leave the app. **Summary Style**
shapes summaries as an automatic summary, key points, action items, meeting minutes, or by
your own prompt; queued audio keeps the style chosen when it was queued, like the summarizer
model. In the reader, the menu next to **Summarize** picks a different style for that one
summary, and **Summarize again** replaces an existing summary in any style. **Speaker Diarization**
is available for Microsoft MAI Transcribe 2.5 and Gemini transcription and labels
speakers when they can be distinguished.

Enable **Stay in current app when sharing** to queue audio without opening the main
screen. Allow notifications to receive the transcript, or the summary when automatic
summarization is enabled. These options are off by default.

### Custom Microsoft Speech endpoint

The Microsoft endpoint setting accepts either an Azure Speech region such as `eastus` or a custom HTTPS resource base endpoint such as `https://my-resource.cognitiveservices.azure.com`. Enter only the base endpoint; the app appends the supported transcription path and API version.

---

## How It Works

### Microsoft MAI Transcribe flow

1. The audio file is sent in a single request to the Azure Speech `transcriptions:transcribe` endpoint using API version `2025-10-15`.
2. The request enables enhanced mode with model `MAI-Transcribe-2.5`.
3. The API processes the audio and returns the full transcript in the response.
4. The finished transcript is saved to local history.

Each Microsoft MAI request must be strictly smaller than **250,000,000 bytes** and shorter than **two hours**. The app inspects both native and converted inputs before upload. Recordings of two hours or more are split into parts (see below).

### Gemini flow

1. Audio is uploaded through the Gemini Files API and polled until it is active.
2. The model returns a structured JSON response containing the detected language code and transcript text.
3. Complete, valid results are saved to local history; the app attempts to delete uploaded files after success, failure, or cancellation.

Measurable native and converted audio is limited to 9.5 hours. Blocked, truncated,
or malformed responses preserve staged audio for retry. Transient failures allow
up to three automatic retries, 30, 60, and 120 seconds apart; the files behind it wait.

### Long recordings

Recordings of one hour or more (Gemini) or two hours or more (Microsoft) are converted
to 16 kHz mono WAV and split into balanced parts of at most 60 minutes (Gemini) or
110 minutes (Microsoft), up to 9.5 hours in total. Each cut is placed at the quietest
moment within two minutes of its ideal position. Parts are transcribed one at a time
and joined in order. Speaker labels restart in each part, so diarized transcripts mark
where each part begins. Finished parts are saved, so a retry with the same transcription
settings converts the recording again but transcribes only the missing parts.

### Audio conversion

When audio is shared into the app, it is first copied into no-backup app storage so queued jobs and retries do not depend on the original share URI staying alive. A share is limited to **10 files**, **250 MB per file**, **500 MB per batch**, and a maximum of **50 unfinished jobs**. Copies stop if less than **64 MiB** would remain free.

If the selected provider does not natively support the file's MIME type, `HardwareAudioConverter` uses Android's `MediaExtractor` and `MediaCodec` to decode the audio and resample it to **16 kHz mono WAV** before sending. Microsoft WAV inputs are also re-encoded to this format. Startup maintenance preserves files referenced by active or retryable work and removes unreferenced staged files after 24 hours. Successful inputs are deleted as soon as their transcript is durable.

---

## Supported Audio Formats

| Provider           | Accepted MIME types                                                                               |
|--------------------|---------------------------------------------------------------------------------------------------|
| **Microsoft MAI**  | `audio/wav`, `audio/x-wav`, `audio/wave`, `audio/mp3`, `audio/mpeg`, `audio/flac`, `audio/x-flac`, `audio/ogg` (Opus) |
| **Gemini**         | `audio/wav`, `audio/x-wav`, `audio/wave`, `audio/mp3`, `audio/mpeg`, `audio/aiff`, `audio/x-aiff`, `audio/aac`, `audio/ogg`, `audio/vorbis`, `audio/flac`, `audio/x-flac` |
| **Auto-converted** | Other accepted audio shares are converted to 16 kHz mono WAV when Android can decode them |

Microsoft accepts the WAV MIME types above, but the app re-encodes them before
upload. On some devices, Android's recorder writes Ogg-Opus timestamps that Microsoft rejects,
so the app corrects them in the uploaded copy, without changing the audio. Ogg files with Vorbis
audio are converted for Microsoft. Share intake accepts supported audio extensions (`aac`, `aif`, `aiff`, `amr`,
`flac`, `m4a`, `mp3`, `mp4`, `oga`, `ogg`, `opus`, `wav`, `wave`, `webm`); conversion
still depends on the device's decoder support.

---

## Screens

### Main

The main screen shows every active job and up to the 100 most recent terminal cards. Terminal cards are retained for 30 days; transcription history remains until the user explicitly deletes it. Failed or cancelled jobs can be retried while staged audio remains available and the queue has capacity. Tapping a finished file opens its transcript in the reader, and **Remove from list** takes only the card away. Removing a file that was not transcribed also deletes the app's copy of its audio, so the app asks first; **Ask Before Removing Files** in Settings controls the question. **Clear completed** therefore leaves failed or cancelled files that still hold their audio. Share the audio again to create a new transcription after success.

### History

A searchable list of all past transcriptions. Search ignores case and accents, and each result shows the part that matched. Tapping an item opens it in the reader, at the first match after a search.

### Reader

Shows a transcript and its summary in separate tabs, from Main and from History. It is the place to find words in the text, create or stop a summary, correct the transcript with **Edit transcript**, save a text to a file, and clear or delete. Search uses a corrected transcript, and an existing summary is left as it was. Clearing a transcript preserves its summary and metadata, and the latest deletion or clearing can be undone for about ten seconds. On windows at least 840 dp wide the reader is beside the list. Clearing either field cancels pending summarization so late results cannot restore cleared content. Items transcribed by this version also show the provider, the recording length, the original file size, and whether the transcript has speaker labels; older items leave these details blank. Individual items or the entire history can be deleted. Deleting one item offers **Undo** for a few seconds; the item and its linked job card are removed only when that offer ends. Deleting all history asks for confirmation instead. TXT, CSV, and JSON exports read a consistent database snapshot and include the provider and the same recording details.

Text sharing uses inline text below 128 KiB UTF-8 and a temporary text file for larger results. Shared text files expire after 24 hours and are removed during maintenance or the next file share. Oversized clipboard requests show an error with a sharing alternative.

### Settings

Configure the transcription and summarizer models, manage API keys, enter a Microsoft Speech region or custom endpoint, and control automatic summarization, speaker labels, and background sharing. Keys can be forgotten (deleted from encrypted storage) at any time.

---

## Architecture

- `MainActivity` hosts Compose navigation; `ShareReceiverActivity` accepts Android share intents through a retained intake ViewModel.
- `AudioRecordingController` records Ogg-Opus with `MediaRecorder` while `AudioRecordingService` holds a microphone foreground service. Ogg stays readable up to the moment recording was cut off. `RecordingImporter` copies the file to shared storage through `RecordingLibrary`, queues it like a picked file, and deletes the original only once it is queued; at startup it does the same for files an earlier process left behind.
- Main, Settings, History, and reader ViewModels expose immutable state through `StateFlow` and use unidirectional data flow: screens dispatch messages, pure reducers compute state, and ViewModels run side effects. History uses Room-backed Paging with date grouping.
- `TranscriptionQueueService`, `QueueExecutionCoordinator`, and `TranscriptionExecutionRunner` stage, recover, serialize, and persist work.
- `TranscriptionQueueRunner` works through every waiting file inside one Android user-initiated job (`TranscriptionQueueJobService`), which survives restarts. Android only lets the app start this job while it is visible, so a refused start leaves the files queued and a notification asks the user to open the app. WorkManager runs only the summaries requested by hand.
- Room stores history, FTS search, and persistent queue state (schema v23). Transcripts and summaries are stored only in history; a job links to its result, and `summary_attempts` holds the running or failed summary of a transcript. Job progress, errors, and summary errors are stored as message codes and arguments, then translated when shown. Content mutations and claims are transactional; prior-process claims recover independently of surviving scheduler entries.
- `ApiKeyManager` and `KeystoreCrypto` encrypt credentials in DataStore. Provider transports cancel each operation independently.
- `HardwareAudioConverter` uses MediaExtractor/MediaCodec for 16 kHz mono WAV conversion.

UI state is collected with `collectAsStateWithLifecycle()`. Persistence, network requests, and conversion run outside composables.

**Navigation routes:**

| Route      | Screen                   |
|------------|--------------------------|
| `main`     | Main (start destination) |
| `history`  | History                  |
| `settings` | Settings                 |

---

## Tech Stack

Versions below match the checked-in [version catalog](gradle/libs.versions.toml).

| Library                    | Version    | Purpose                      |
|----------------------------|------------|------------------------------|
| Jetpack Compose BOM        | 2026.09.00 | Declarative UI               |
| Material3                  | (via BOM)  | Material Design 3 components |
| Navigation Compose         | 2.10.2     | In-app navigation            |
| Lifecycle / ViewModel      | 2.11.0     | MVVM lifecycle management    |
| Room                       | 2.8.5      | Local SQLite database        |
| DataStore Preferences      | 1.2.1      | Persistent key-value storage |
| OkHttp                     | 5.5.0      | Microsoft Speech HTTP client |
| Google Gen AI SDK          | 1.78.0     | Gemini API client            |
| KSP                        | 2.3.12     | Room and Hilt code generation |
| Kotlin                     | 2.4.21     | Language / Compose plugin    |

---

## Permissions

| Permission                                      | Reason                                              |
|-------------------------------------------------|-----------------------------------------------------|
| `android.permission.INTERNET`                   | Call Microsoft Speech and Gemini APIs               |
| `android.permission.POST_NOTIFICATIONS`         | Show background progress and result notifications   |
| `android.permission.RUN_USER_INITIATED_JOBS`    | Work through the transcription queue in the background |
| `android.permission.RECEIVE_BOOT_COMPLETED`     | Resume the transcription queue after a restart      |
| `android.permission.RECORD_AUDIO`               | Record audio in the app (requested on first use)    |
| `android.permission.FOREGROUND_SERVICE` and `android.permission.FOREGROUND_SERVICE_MICROPHONE` | Keep recording with the screen off or another app open |

Audio files are accessed via Android share intents — no `READ_EXTERNAL_STORAGE` permission is needed. Recordings are saved through MediaStore, which needs no storage permission.

## Repository security

CI scans the full Git history with Gitleaks and its default rules on every run. `.gitleaks.toml` excludes generated build, Gradle, and local-tool directories from filesystem scans only. Grype receives only the CycloneDX SBOM generated from `releaseRuntimeClasspath` and fails on fixed high or critical findings; it does not crawl the workspace.

Equivalent scoped local scans are:

```bash
mise run check:secrets
gitleaks dir --config .gitleaks.toml --redact .
./gradlew :app:cyclonedxDirectBom --console=plain
grype sbom:app/build/reports/cyclonedx-release/bom.json --only-fixed --fail-on high
```

The checked-in wrapper uses Gradle 9.8.1 with Detekt 1.23.8. The tooling-only Gradle 10 deprecation follow-up is tracked in [issue #159](https://github.com/AndreaCovelli/whisperTranscriber/issues/159) for review by 2027-01-17; Detekt 2.0 was still prerelease (`2.0.0-alpha.6`) as of 2026-10-19.

Dependency updates are configured through [Renovate](renovate.json), which extends
the shared `AndreaCovelli/renovate-config` preset. CI runs quality checks, the debug
build and unit tests, separate `debug` and `minifiedSmoke` device suites, a secret scan, a
dependency scan, and actionlint. Each check runs only when its files changed, compared with
the pull request's base or with the last commit that passed on main. To keep pull requests
fast, `minifiedSmoke` runs there only for R8, export, and build changes, and on main for
any app change. The dependency scan also runs weekly and before each release; manual CI runs
execute everything. `Validate` aggregates the results. See
[the release guide](release-guide.txt) for signing setup and tag-triggered releases.

---

## License

This project is closed source (for now).
