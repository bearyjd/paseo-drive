# Development log and architecture

## 0.1.0 · 2026-12-24

The primary interaction is bidirectional. Select a restricted agent while parked, dictate a follow-up, verify recipient and text, then confirm once. The companion never automatically replays prompts. New agents, workspace changes, approvals and operational work remain in Paseo.

### Why a standalone client

Reviewed [upstream 1cbc79d](https://github.com/getpaseo/paseo/tree/1cbc79dcfe5058156185b174aa06aca2df87615e). Its [Expo app configuration](https://github.com/getpaseo/paseo/blob/1cbc79dcfe5058156185b174aa06aca2df87615e/packages/app/app.config.js) includes audio and build-dependent notification support. Its [voice runtime](https://github.com/getpaseo/paseo/blob/1cbc79dcfe5058156185b174aa06aca2df87615e/packages/app/src/voice/voice-runtime.ts) and provider settings belong to that client. Direct WebSocket operations already cover the required conversation and status changes. Local speech leaves microphone audio on the phone and preserves offline capture. Local notifications avoid a push relay. No upstream fork, plugin installation or change to existing plugins is required. Plugin-specific commands are unavailable.

A daemon plugin could provide a narrower capability boundary, stronger recipient policy and a dedicated project index. It would need installation and version management on every host. Upstream integration could share pairing and voice preferences but would couple the phone service to Expo and the main app's release cycle. Neither solves car category eligibility. See [wire protocol and pairing limitations](PROTOCOL.md) and [Google requirements](VOICE.md).

### Components

- MainActivity uses Kotlin platform views to keep dependencies small. It displays session state, agent selection, typed requests and note review. Setup is intended for parked use. There is no vehicle motion detector or enforced parked lock.
- DriveService hosts a user-started microphone and data sync foreground session. Android time limits apply. Hub confines UI state to the main looper and discards callbacks from expired sessions. Stopping disconnects clients, ends voice and clears targets. Agent monitoring only runs during a session.
- PaseoClient manages each host independently on a shared serial worker. A directory snapshot and subscription drive status transitions. Project discovery uses agent working directories. Empty workspaces are invisible. Live running-to-idle transitions trigger notifications. An idle state can reflect cancellation or a different client.
- Conversation binds a short-lived draft to one destination. Selection changes, interruption, timeout and disconnect invalidate it. A second status check precedes WebSocket submission. A remote race can still queue a prompt. The filter is a convenience guard. Restrict tools server-side.
- Briefing filters host, project, provider, status and recency. It reads a short assistant excerpt. It does not generate a narrative or verify that work was completed.
- Voice serializes local listening and speech with transient audio focus. Vault encrypts notes and profiles separately using AES-GCM and Android Keystore. Clearing app storage loses both. No backup or telemetry service is configured.

### Compatibility and evidence

| Surface | Result |
| --- | --- |
| Android 12–16, min 31, target 36 | Built with JDK 25, Gradle 9.8.2 and AGP 9.5.2. Runtime smoke test on Android 13 x86_64 only |
| GrapheneOS and Tailscale | Compatible design. Physical phone reported a TTS engine and no Android recognition service. No app installation or tailnet validation on that phone |
| Paseo protocol v1, direct password or no auth | Source review and loopback mock. No verified production session, real agent mutation or live password test |
| Alto, Tower and DigitalOcean | Three simultaneous mock hosts with overlapping agent IDs tested. Real endpoints remain unverified |
| Claude Code, Codex, other providers | Generic agent directory, send and reply frames. Initial timeline sampling limited to Codex. No provider execution tested |
| Android Auto DHU 2.0 | Installed and launched with software SDL and NDK runtime libraries. ADB transport opened then disconnected before projection. Vehicle connect/disconnect, steering controls, park/drive changes and actual audio routing unverified |
| Speech and focus | Vosk loaded, reached Listening and timed out on silent emulator input. No offline TTS engine on the AVD. Spoken transcription, audible playback, music ducking, incoming calls and navigation interruption require a parked device |
| GitHub Actions | Workflow provided for tests, lint, APK build and artifact upload. No hosted run verified |

### Verification record

`./gradlew testDebugUnitTest assembleDebug lintDebug` passed. Ten JVM tests across four suites, zero skipped. Android lint reported zero errors and nine warnings including SDK and dependency versions, backup attribute deprecation and the service reference held during a session. APK ZIP integrity and Android v2 signature verified.

The accelerated emulator crashed in the SwiftShader graphics library with two emulator versions. Booting API 33 with a working X display, LIBGL_ALWAYS_SOFTWARE=1 and -gpu host selected Mesa llvmpipe and succeeded. Used a disposable emulator and ADB reverse. The first port choice, 6767, was already occupied. The emulator briefly attempted a passwordless connection there before the mapping was corrected. No prompt was sent there. The bundled mock now defaults to 17867.

Tested profile creation, session start, agent discovery, typed message readback and explicit confirmation against the mock. Observed no submission before confirmation and a single accepted message afterward. Backgrounded the activity, checked foreground and completion notification records, then reopened it. An unavailable TTS engine initially overwrote the reply. Separated audio status and verified the reply remained visible on retest. Stopped the mock, observed reconnect backoff, saved a local idea and verified persistence across force-stop and relaunch. The automated WebSocket test covers successful reconnection and authentication rejection.

### Next milestones

1. Run the [parked checklist](VOICE.md) with restricted agents, valid TLS, call interruptions, vehicle audio and GrapheneOS permission changes. Validate the direct protocol against current releases before relying on it.
2. Add an upstream schema compatibility job, server-enforced constrained conversations, explicit acknowledgement tracking, relay pairing and workspace enumeration independent of agents.
3. Improve dialogue resumption, selectable speech locales, accessible controls and notification privacy preferences. Recheck car categories before any projection work.
