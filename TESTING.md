# Hardware acceptance tests

These are **planned checks**, not a claim of device validation. Use fictional details and consenting volunteers. Confirm both devices show the same build and that local storage has room. Record pass/fail, OS versions and elapsed processing time for each run. Stop on unexplained audio loss.

## Prove capture and delivery first

1. Install the paired APKs, start both and add the Wear tile. Deny microphone access once; verify there is no recording. Grant it and confirm one tap starts a visible capture. Check time and Stop on both watch sizes if possible. Repeat with double taps, back, home, screen off for 2 min and notification Stop.
2. With the phone disconnected **and the watch offline**, record 30 seconds. Stop and confirm pending status. Restart the watch, then reconnect. Confirm exactly one phone conversation, play the first and last words, and confirm the watch reports delivery only after the file arrives.
3. Send three recordings. Interrupt connectivity during a large transfer. Kill/relaunch each app. Confirm all three play, in order by recording time, with no duplicates. Delete one on the phone, rescan on both and confirm it stays gone.
4. Test silence, a very short tap, low storage, a busy microphone, a call, interrupted recording and a long recording. Verify the UI never silently loses a pending recording or reports false success. Check battery, device temperature and file sizes.

## One-minute cutoff and action items

With automatic processing enabled, try a 15-second and a 65-second clip in each mode. Both must transfer and play. The short one must show audio only and not enqueue AI; test manual creation separately. The long one should run automatically. Check for a visible Action items section above Summary with the example below. Also test a factual clip with no follow-ups: the section should say none were detected, not disappear.

## Compare recognition on the same audio

Use two nearby speakers, then repeat across a table and with background noise:

> A: Let's choose the green cover, not the blue one. I'll send the draft on Friday.
> B: I'll check the price. We haven't set a launch date.
> A: The reference number is four eight six. Please don't book anything yet.

- First test save-only, then local Gemma **in airplane mode after transfer**. Confirm no cloud fallback when model missing, full storage or failure. Compare against the recording. Check the negation, 486, two tasks and absence of an invented launch date. Measure time, memory pressure and heat. Try speech crossing a chunk boundary.
- Only with explicit cloud consent, test Gemini. Check anonymous speaker changes, timestamps on long recordings, wrong key, expired quota, network loss, retry and a summarization failure after successful transcription. No key or audio in errors. Cloud and local modes should never switch automatically on failure.
- During processing, rotate, leave/reopen the phone app and reboot. Confirm the original remains playable and retry is available if interrupted. Test automatic processing with multiple arrivals and with auto disabled before reconnection.

## Portability

Export ZIP and inspect the expected files without sharing private content. Test Drive authorization refusal, missing OAuth registration, successful backup, interrupted upload and repeat backup. Confirm no duplicates or key leakage and no automatic deletion on Drive. Verify readability outside Cadence **before** removing the test build.

## Calendar handoff and accessibility

1. Use fictional tasks: “I'll send the draft by Friday. Please review the samples on Monday at 10 am.” Check the two calendar controls independently. Open one, edit the title and cancel. Verify no event was saved.
2. Confirm a date-only task is offered as all-day. Check a timed event, an undated task, an ambiguous time, a timezone change and a past date. Uncheck the timing and verify the calendar editor does not receive the suggested times. Use a disposable calendar and confirm there is no transcript, audio or invitee list.
3. Check an older conversation with no AI actions: suggestions should be labeled and the saved AI output unchanged. Try a factual transcript, negated requests, and an unavailable calendar editor.
4. Check large fonts, TalkBack, playback controls, date grouping, search, the Notes/Transcript switch, and watch Tile targets with a small round display. Confirm Stop remains reachable.
5. Reproduce the sample gallery with `gradle -PcadenceGallery :phone:testDebugUnitTest --tests dev.iush.cadence.GalleryTest`. Use only the test-generated images in public docs. Never capture a personal device for the gallery.
