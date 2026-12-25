# Voice and vehicle behavior

## What to expect

Set up the phone while parked. Verify audio routing with your usual car connection before relying on speech. Keep the phone out of your hands while driving. Skip the conversation whenever traffic needs your attention. Other occupants can hear the responses and can be picked up by the microphone.

* A single listening turn accepts a US English query. Conversation allows up to five turns or 90 seconds, whichever comes first. After each response finishes, allow a short pause before speaking. Silence or recognition failure ends the exchange. Say “stop” or “cancel” on a listening turn to end it. The app cannot hear a stop command during playback.
* A single turn allows one extra listen to confirm a draft. In Conversation, confirmations count toward the same five turns. When turns remain after a send, Drive waits up to 15 seconds for a selected agent update with the microphone closed. If the update arrives in time, Drive reads it and listens again within the original 90 seconds. A later update cannot reopen the microphone. Use “repeat that” after starting a fresh turn. An update may reflect work requested by someone else.
* Recognition is fallible, particularly with vehicle noise, project names and technical vocabulary. This is not speaker authentication. Never grant an agent unattended permissions on the strength of a voice match.
* The phone tries Android's [on-device recognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer) first. If absent, or if English is unavailable, the bundled [Vosk](https://alphacephei.com/vosk/android) recognizer decodes mono 16 kHz audio locally. No microphone recordings are saved. Vosk needs space for an additional unpacked model in private app storage and may take a moment on first use. The build downloads the [Apache 2.0 small US English model](https://alphacephei.com/vosk/models) and verifies its SHA-256. Runtime recognition needs no model download. Vosk Android is Apache 2.0 and [JNA](https://github.com/java-native-access/jna) offers Apache 2.0 licensing.
* Output requires an installed [English TTS voice](https://developer.android.com/reference/android/speech/tts/Voice) advertised as local by your selected system engine. Choose a trusted engine. [GrapheneOS](https://grapheneos.org/usage) includes local speech synthesis. Its Android Auto setup is separate and uses the GrapheneOS App Store and sandboxed Google Play. Paseo Drive does not depend on Google Play.
* The app requests [transient audio focus](https://developer.android.com/media/optimize/audio-focus) with speech attributes. Music may pause. A rejected request, non-normal audio mode, or delivered focus loss including ducking ends the exchange. It does not resume automatically after calls or navigation prompts. Device and head-unit policies affect routing and interruptions. There is no guarantee of car microphone access, call detection or playback through the car speakers. Start from a visible activity with microphone access granted because of [foreground service restrictions](https://developer.android.com/develop/background-work/services/fgs/service-types#microphone).

## Privacy and interruptions

Set speech privacy while parked to disable spoken output on all routes. Quiet alerts suppress unsolicited speech while keeping the active conversation audible. Check the phone's notification settings separately. Bluetooth connectivity cannot establish whether you are driving or whether audio is private.

Drive stops capture and playback and drops unconfirmed text on a delivered focus loss, a non-normal audio mode, a detected device change or Android's noisy-output warning. Start listening again explicitly before automatic speech can resume. A pending answer can still arrive on screen. Interruptions cannot recall a submitted prompt.

Android 13 and later also allow Drive to [check predicted output devices](https://developer.android.com/reference/android/media/AudioManager#getAudioDevicesForAttributes(android.media.AudioAttributes)) before playback and periodically while holding focus. These predictions and device callbacks cannot guarantee the actual TTS route or prevent every brief speaker leak. Older versions can miss switches between already connected outputs. Keep speech disabled around sensitive information.

## Android Auto boundary

Google's [supported categories](https://developer.android.com/training/cars#supported-app-categories) do not include developer tools, coding-agent supervision or general productivity. Monitoring a software process does not qualify as controlling a connected physical device. Briefings are ephemeral speech. Agent messages are software interactions. Neither provides a basis for registering a media browser, messaging notification service or car template. Android Auto's parked game category does not cover this use either. [Car distribution](https://developer.android.com/training/cars/distribute) requires an eligible category, compliance with [car quality criteria](https://developer.android.com/docs/quality-guidelines/car-app-quality) and the corresponding Play review.

Consequently the phone app declares no Android Auto surface. There is no car launcher entry, steering-wheel assistant interception, notification read-aloud or reply contract with the head unit. Ordinary phone notifications and phone speech are independent of Android Auto. No vehicle speed or gear signal governs the phone UI. Parked use of visual controls is a user responsibility.

## Parked verification checklist

1. Use a test profile and harmless data. Disable network access and test local idea capture, TTS, stop, silence timeout and microphone denial. Restore networking before testing remote profiles.
2. With music playing, test a briefing, a navigation prompt and an incoming call. Check that focus loss terminates speech and recognition, that no confirmation is submitted by an interruption, and that music can resume.
3. Lock the phone during a user-started session. Verify the ongoing notification and microphone indicator, then stop. Confirm capture ends. Repeat with Bluetooth connected and disconnected.
4. Follow Google's [Desktop Head Unit guide](https://developer.android.com/training/cars/testing/dhu) using a development phone configured for Android Auto. Start its head unit server, run `adb forward tcp:5277 tcp:5277` and launch `desktop-head-unit` from the SDK's `extras/google/auto` directory. Verify there is no Paseo car tile in parked or driving simulations. Test projection connection and disconnection during a phone briefing. Check actual audio routing separately in a parked vehicle.

5. Unplug a headset during confirmation, during receipt playback and while waiting for an answer. Verify no further capture or automatic speech until a fresh listening action. Record the physical input and output for each run, including any speaker leakage. Repeat with privacy and quiet alerts enabled separately.

VoiceSessionTest uses a fake clock and synthetic events. It does not exercise Android callbacks or physical routes. These steps are a test procedure. Consult DEVELOPMENT.md for recorded results.
