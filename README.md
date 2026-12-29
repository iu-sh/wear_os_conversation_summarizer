<p align="center">
  <img src="docs/images/cadence.svg" alt="Cadence — Record on your wrist. Review on your phone. Illustration of a watch recorder and an Android conversation note." width="100%">
</p>

# Cadence

[![Android build and tests](https://github.com/iu-sh/wear_os_conversation_summarizer/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/iu-sh/wear_os_conversation_summarizer/actions/workflows/android.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-8DE2C4)](LICENSE)
![Status: Alpha](https://img.shields.io/badge/status-alpha-FF684F)

Record a conversation from a Wear OS Tile. On your Android phone, play it back, turn it into notes, and add a follow-up to your calendar. **Audio only by default.** Choose on-device Gemma or your own Gemini API key when you want AI. No Cadence account or developer-operated server.

[Get started](#get-started) · [Choose a processing mode](#choose-a-processing-mode) · [Calendar](#turn-a-task-into-an-event) · [Privacy](#what-leaves-your-devices) · [Build](#build-and-contribute)

> [!CAUTION]
> **Ask before recording.** Get consent from everyone involved and follow local laws and workplace rules. Agree separately on cloud processing and sharing. These are debug builds: don't use Cadence as the only copy of an important recording. Check names, commitments and dates against the original audio.

## From recording to reminder

<!-- gallery:start -->
<table>
  <tr>
    <td width="33%"><img src="docs/images/notebook.png" alt="Cadence notebook with dated conversations, durations and processing modes"></td>
    <td width="33%"><img src="docs/images/conversation.png" alt="Conversation detail with two calendar actions, summary and playback controls"></td>
    <td width="33%"><img src="docs/images/calendar.png" alt="Editable calendar draft for sending a draft by Friday"></td>
  </tr>
  <tr><th>Browse recordings</th><th>Review tasks</th><th>Check the date</th></tr>
</table>

*Android UI previews rendered from [fictional examples](phone/src/galleryTest/java/dev/iush/cadence/GalleryTest.kt). The banner is an illustration.*
<!-- gallery:end -->

## Get started

You'll need a paired Android phone and Wear OS watch, both with Google Play services and **API 31 or newer**. The original capture and transfer flow was tried on a Pixel Watch 4 and a Galaxy S23 Ultra. Other devices and newer features need more testing.

1. **Install a matching pair.** While signed in to GitHub, download `Cadence-alpha` from a successful [Sign alpha pair run](https://github.com/iu-sh/wear_os_conversation_summarizer/actions/workflows/sign-alpha.yml). Unzip it. Install `phone-alpha.apk` on the phone and `wear-alpha.apk` on the watch **from the same run**. Artifacts expire after 14 days. The `Cadence-pair` artifact from the build workflow is for disposable tests and uses a different certificate.
2. **Open both apps.** On the watch, long-press a Tile, choose **Add tile**, and select **Cadence**. You can also start from the app list.
3. **Try a short recording.** Tap **Record**, review the consent notice, grant microphone access and allow notifications for the Stop control. Wait for the timer. Speak near the watch, then tap **Stop**. Recordings stop after 90 minutes.
4. **Check Past on the watch.** If disconnected, Cadence queues the recording. The watch keeps its copy until the phone verifies the file and confirms storage. Reopen both apps or use **Retry sync** if needed. Past is a transfer history, not an audio backup.
5. **Open the recording on the phone.** Listen first. Choose **Create notes** for one conversation, or set a default in **Settings**. Recordings **under 60 seconds** stay audio-only even with automatic notes enabled. Tap **Create notes anyway** to override the cutoff for that clip.

<details>
<summary>Install with ADB</summary>

Use a trusted computer. Authorize USB debugging on your phone or pair over wireless debugging. For the watch, use **Developer options → Wireless debugging → Pair new device**. Pairing and connection ports usually differ. Enter the temporary pairing code at the prompt, not in a public issue.

```sh
adb pair WATCH_IP:PAIRING_PORT
adb connect WATCH_IP:CONNECTION_PORT
adb devices -l
adb -s PHONE_SERIAL install -r phone-alpha.apk
adb -s WATCH_SERIAL install -r wear-alpha.apk
```

Turn off debugging when finished. Both APKs must use `dev.iush.cadence` and the same signing certificate for the Wear Data Layer to work.

</details>

> [!WARNING]
> **Before updating:** Use the same signing identity for every update. `Cadence-alpha` keeps a persistent certificate across signed builds. Switching from a temporary debug build, another fork or a different key can cause `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Don't uninstall until pending transfers finish and you have verified backups. Uninstalling deletes private recordings, settings and the saved Gemini key. ZIP exports are readable archives, not in-app restore points.

## Choose a processing mode

| Mode | What happens | What you need |
| --- | --- | --- |
| **Audio only** · default | Saves the recording for playback, export or manual processing later. | No AI key or model. |
| **Gemma** · on phone | Transcribes short audio segments and combines notes locally. No automatic cloud fallback. | A compatible phone, several GB of free storage and the audio-capable [Gemma 4 E2B LiteRT-LM model](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/main). |
| **Gemini** · cloud | Sends audio for transcription and the transcript for a title, summary and action items. Speaker numbers are estimates and restart in each four-minute section. | Internet, a personal [Gemini API key](https://aistudio.google.com/apikey), access to `gemini-transcribe-1` and `gemini-helium`, and available quota. Charges may apply. |

For **Gemma**, download the generic `gemma-4-E2B-it.litertlm` file (about 2.5 GB). Import it under **Settings → Gemma model**. Allow space for the download and its private copy. Long recordings can be slow, heat the phone and consume battery. Local processing does not identify speakers. Model weights are not bundled; their own terms apply.

For **Gemini**, enter the key on the phone only. Automatic cloud processing applies to eligible recordings started after opt-in, including delayed transfers. Stopping processing cannot recall data already sent. Retrying starts from the beginning and can repeat charges. The original audio remains available if processing fails.

## Turn a task into an event

Open **Notes → Action items** and tap **Add to calendar** on any task. Edit the title and check the suggested timing. **Open calendar** hands the draft to your calendar app. Review the account, date, time and reminders there, then save or cancel. Cadence never silently adds events or requests calendar access.

- If AI returns no actions, Cadence looks locally for short English requests and commitments in the summary and transcript. These suggestions are labeled and are not added to the exported AI actions file.
- English dates such as “tomorrow” and “Friday” are suggestions based on the recording date in your phone’s current time zone. A date alone suggests an all-day event; a date and time suggest a 30-minute event. If the date is unclear, choose it in the calendar editor.
- If no task is found, the section says so. To retry analysis, open the conversation menu and choose **Process again**.

## What leaves your devices?

| Path | Data and control |
| --- | --- |
| Watch → phone | AAC audio and transfer metadata travel via the [Wear Data Layer](https://developer.android.com/training/wearables/data/overview), which can relay through Google services. On-device AI does **not** mean Bluetooth-only transfer. |
| Phone → Gemini | Only when selected. Requests use `store: false`; [Google's API terms](https://ai.google.dev/gemini-api/terms) still apply. The phone encrypts your saved API key with Android Keystore. |
| Phone → calendar | The reviewed event title and selected timing, not the audio or full transcript. Your calendar app may sync the event to your account. |
| Export / Drive | A manual copy of the selected conversation, including audio, metadata and available notes. Exports are **not separately encrypted**. Local deletion does not remove external copies. |

Each conversation has a private phone directory with `audio.aac`, `metadata.json`, and, after successful processing, a versioned set of `transcript.txt`, `summary.txt` and `actions.txt`. Use **Export ZIP or back up to Drive** to keep a portable copy. Files rely on Android device security, not a separate encrypted vault. Android backups are excluded. Deleting a conversation leaves a random ID to prevent stale transfers from restoring it.

<details>
<summary>Configure optional Google Drive backup</summary>

Drive backup runs **one conversation at a time, on demand**. Run it again to update changed files in the app-created folder. It is not a two-way mirror. It uses [drive.file](https://developers.google.com/workspace/drive/api/guides/api-specific-auth) authorization, not your Gemini key.

1. Enable the Drive API in Google Cloud, configure the OAuth consent screen and add test users if required.
2. Register an Android OAuth client for `dev.iush.cadence` and the **SHA-1** of the installed build's signing certificate. The public fingerprint is in the Actions job summary and the `.cert` files in the artifact.
3. Authorize the backup from the phone. A different signing key needs matching registration. Without OAuth setup, use ZIP export to a trusted destination instead.

</details>

## Build and contribute

The [Android workflow](.github/workflows/android.yml) builds both modules, runs tests and lint, and publishes a temporary debug pair with SHA-256 checksums. Maintainers can [sign a successful main build](docs/SIGNING.md) with a persistent test certificate. These are still **debuggable alpha APKs**, not production releases. No Gemini key, model download or Drive credentials are needed to build. With **JDK 17**, **Gradle 8.13** and **Android SDK 36** already configured:

```sh
gradle testDebugUnitTest assembleDebug lintDebug
```

| Directory | Responsibility |
| --- | --- |
| [wear](wear/) | Tile, microphone foreground service, interrupted recordings, history and transfer queue |
| [phone](phone/) | Compose notebook, playback, AI, calendar drafts, export and Drive |
| [shared](shared/) | Audio frame validation and transfer protocol |

See the [hardware test plan](TESTING.md) and [UI gallery workflow](.github/workflows/gallery.yml). For issues, include the build SHA, device models, OS versions, processing mode and steps using fictional speech. **Never post recordings, transcripts, API keys, pairing codes or unredacted logs.** Report security-sensitive problems privately to the maintainer.

[MIT license](LICENSE) · Community project, not affiliated with or endorsed by Google or Samsung.
