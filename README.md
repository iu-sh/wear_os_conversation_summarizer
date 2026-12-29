# Cadence

**Tap your watch. Keep the conversation on your phone.** Cadence is an Android + Wear OS recorder designed for a Pixel Watch 4. It can save just the audio, turn speech into notes locally with Gemma, or use your own Gemini API key. No Cadence account or developer-operated backend.

> **Early, device-unverified alpha.** Get everyone's permission before recording. Don't use these test builds as the only copy of an important conversation. Review AI-generated names, dates and commitments against the audio.

## Try it

1. Pair a Wear OS watch and Android phone with Google Play services (API 31+ on both). Get the **Cadence-pair** artifact from a successful [Android workflow](https://github.com/iu-sh/wear_os_conversation_summarizer/actions/workflows/android.yml) and unzip it. Install **both APKs from that same run**. Both use `dev.iush.cadence` and must share the signing certificate.
2. Launch Cadence once on each device. On the watch, grant microphone access and allow notifications. Long-press a tile in the watch's carousel, add a tile and select Cadence. You can also launch from the app list.
3. Try a short, non-sensitive recording. Tap **Record**, wait for the recording indicator, speak, then stop. Check history for the transfer status. Leave the mic clear of sleeves and keep the watch near both speakers.
4. Open the recording on the phone. Play it back first. Configure processing in Settings or choose a method per recording. The default is **save audio only**. Automatic Gemini applies only to recordings started after opt-in. Older recordings require manual approval.

```sh
# On an authorized machine with adb. Wear OS uses wireless debugging.
adb devices -l
adb -s PHONE_SERIAL install -r phone-debug.apk
adb -s WATCH_SERIAL install -r wear-debug.apk
```

Debug APKs are for testing, not publication. A fresh runner generates a new debug key; updating across runs can fail with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. **Export your notes and confirm all watch transfers before uninstalling anything.** Uninstalling deletes private data. A production release needs stable private signing for both modules.

**Short recordings:** Cadence saves audio of any length. Automatic transcription and notes start at 60 seconds of recorded audio for either provider. Shorter or unreadable durations stay audio-only; choose **Create notes anyway** on a short recording to process it manually. Finished notes always show **Action items**, including when the model found none.

## Choose how to process

| Method | Setup | Trade-offs |
| --- | --- | --- |
| Save only | None | Playback now; process later. No AI provider receives audio. |
| Gemini | Enter a personal [Gemini API key](https://aistudio.google.com/apikey) in Settings. | Sends audio to `gemini-transcribe-1` and the transcript to `gemini-helium`. Internet, model access and quota required; charges may apply. Speaker numbers are estimates and restart in each four-minute section. |
| Gemma | On your phone, download [gemma-4-E2B-it.litertlm](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/main) from the official LiteRT community repo, then import the **generic audio-capable** file in Settings. | Runs locally with LiteRT-LM on compatible phones; no Gemini key or silent cloud fallback. Allow several GB for the download plus the app's private copy, and enough free RAM. Start with short clips. May be slow or warm the phone. No reliable local speaker identification. |

Model weights are not bundled or covered by this repository's license. Review the model terms before downloading. Don't import arbitrary untrusted model files. Chunk boundaries, overlapping or quiet voices and background noise can lead to lost words and invented details. Audio remains available if analysis fails. A retry may repeat billable requests.

## Data and privacy

- The watch uses the microphone in a visible foreground service. It saves AAC locally before transfer. It does not perform AI inference. The Wear Data Layer can route via Google services when devices are apart; local **inference** does not mean Bluetooth-only **transfer**.
- The phone verifies incoming audio and saves it before acknowledging it. The watch keeps the audio until acknowledgement. The history on the watch is a transfer log, not a second permanent audio library.
- Each conversation gets an app-private `files/conversations/<uuid>/` directory. `audio.aac` and `metadata.json` arrive first. Processing adds `transcript.txt`, `summary.txt` and `actions.txt` in a versioned subdirectory; ZIP and Drive exports flatten it. The title is metadata, never a path. A ZIP export gives you a portable copy. App-private files rely on Android device security, not a separate vault. Phone backup and device extraction are disabled.
- The Gemini key is encrypted using Android Keystore. It's not in an APK, watch message, backup or source file. This is a personal-device client, not a way to distribute a shared API key. Gemini requests use `store:false`; [Google's data-use terms](https://ai.google.dev/gemini-api/terms) still apply.
- Drive and ZIP exports are **not separately encrypted**. Local deletion does not delete external copies. A random ID may be retained on the phone to ignore stale redeliveries. Do not upload a recording unless everyone agreed to that use.

## Optional Google Drive backup

Drive is a separate, explicit one-way action for a selected conversation, **not** an automatic two-way mirror. Re-run it after processing to update the backup. It needs Google authorization, not the Gemini key.

For a self-build, enable the Google Drive API in a Google Cloud project, configure the consent screen (add your test account while in testing) and register an **Android OAuth client** for `dev.iush.cadence` with the **SHA-1** of the installed APK certificate. The CI artifact includes the public fingerprint. A new signing key needs a matching OAuth client. The app requests only `drive.file` access. No client secret belongs in this project. Without OAuth registration use ZIP export, including to a Drive destination if offered by the system file picker.

## Build and contribute

The [workflow](.github/workflows/android.yml) uses JDK 17, Gradle 8.13, Android SDK 36, Kotlin and AGP pinned in the build scripts. It builds both apps, runs JVM tests, verifies matching APK signatures, uploads the pair and runs lint. No Android SDK on your computer is necessary to use CI. No cloud keys, live conversations or model downloads are needed to compile. On a configured Android development machine:

```sh
gradle testDebugUnitTest assembleDebug lintDebug
```

- `wear/` — recording, tile, history and outbox.
- `phone/` — Compose library, playback, export, processing workers and optional Drive backup.
- `shared/` — wire protocol shared by both apps.

See [hardware acceptance tests](TESTING.md). For issues, include devices, OS versions, build SHA, mode, duration and non-sensitive steps. Never attach real recordings, transcripts, tokens or unredacted logs. Contributions welcome under the [MIT license](LICENSE).
