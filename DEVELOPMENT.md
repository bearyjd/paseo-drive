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

## Design decision · One voice interface for two contexts

The agreed direction is one conversation engine for standalone phone use and use alongside Android Auto. The current APK provides a phone session with bounded listening and manual agent selection. Vehicle transitions and the features below are planned. No projected car interface is assumed.

- **Standalone.** Let the user select a host, project and agent by voice, ask follow-up questions, dictate tasks and hear replies through the phone or headset. Resolve ambiguous names before changing targets.
- **In the car.** Keep replies short, defer detailed reviews and batch low-priority alerts. Offer an opt-in commute briefing when Android permits it. Keep manual parked setup available. Audio routing, microphone access and connection detection need device testing.
- **Changing contexts.** Retain the conversation and selected host and agent within a live session where possible. Stop listening on audio interruption. Invalidate pending confirmations on route changes, disconnects or target changes. Require a fresh readback before sending. Never replay a prompt after reconnect.

### Upstream review and implementation order

Reviewed [Paseo 5d3909a](https://github.com/getpaseo/paseo/tree/5d3909a5b4f1fa45b10e9c94601bcbe737910567). Live interoperability remains unverified.

1. **Make delivery explicit.** Check each host's [nonAgentMessageQueue capability](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/client/src/daemon-client-core.ts#L5382-L5395) before requesting queue behavior. Drive currently sends that option unconditionally. Do not silently fall back to interrupting a running turn. Track [daemon receipts](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/protocol/src/messages.ts#L6473-L6491) separately from local submission and completion.
2. **Add conversational targeting and speech options.** Preserve local recognition for offline capture. Offer [host dictation](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/client/src/daemon-client-core.ts#L5790-L5895) with explicit opt-in before transmitting audio. Native voice mode [forwards spoken input directly](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/server/src/server/session.ts#L1821-L1830). Use dictation followed by local confirmation for delegated work.
3. **Improve briefings.** Query [projects and workspaces](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/client/src/index.ts#L1068-L1085) and consume [attention events](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/protocol/src/messages.ts#L6319-L6340). Respect notification preferences and deduplicate alerts. Evaluate scheduled reports and [connected hosts](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/docs/connected-hosts.md) after validating direct connections.

## 0.2.0-dev · Implementation and verification

The phone and driving preferences now share voice targeting, a session directory, single-use confirmation and per-host receipt tracking. Project and workspace names come from a snapshot when supported. The agent directory remains subscribed. Voice requests can select an exact title, project, workspace or provider, clarify ambiguous names, read the latest report, submit a prompt or explicitly queue one. Host profile names serve as spoken names. Use a short, distinctive name while parked. An unavailable or incompatible host still permits local capture.

A recognition interruption clears the draft. A change of agent identity or connection generation invalidates the target. A change of status cancels any outstanding draft. Spoken and typed confirmations cannot be interchanged. One-shot receipt speech is bound to the current request. Agent updates are labeled as updates because another client could trigger them. The app never automatically retries a prompt. Review [the protocol notes](PROTOCOL.md) for the 15-second receipt timeout and limitations of attention deduplication and queue counts.

### Evidence for this build

- Ran Gradle testDebugUnitTest, assembleDebug and lintDebug with JDK 25 and a local test TLS trust store. Seven suites, 26 passed, zero skipped. Lint reported zero errors and four warnings concerning SDK versions, the backup attribute and the service reference cleared on teardown.
- The opt-in DaemonSmokeTest connected through a loopback TLS proxy to an isolated password-protected Paseo 0.22.4 daemon with relay disabled. Verified wrong-password rejection and connection through initial agent enumeration. No agent execution or real account was involved. The normal test task skips this test when no isolated endpoint is configured.
- Exercised three mock hosts with overlapping IDs, mismatched and late receipts, queue compatibility, status changes, duplicate notification handling, disconnected sockets and reconnection. Fake-clock tests cover bounded turns, focus interruption, receipt timing and the window for a follow-up.
- On a disposable Android 13 emulator, installed the prior 0.1 APK, added a sample profile, upgraded in place to 0.2.0-dev and reused the saved profile. Using typed input through the same command handler, selected NetLens on Alto, queried its report and confirmed a follow-up. Verified the acceptance label, separate update and a completion notification while backgrounded. Vosk loaded and entered Listening on the emulator. No audible playback or speech accuracy claim is made.
- Device coverage still required before commute use includes real GrapheneOS TTS and recognition, actual call/navigation interruptions, screen-lock behavior, Bluetooth transitions, DHU projection and a parked vehicle. Existing self-hosted endpoints, plugins, restricted live agent dispatch and Tailscale have not been tested. The driving preference is manual. Current builds provide no projected dashboard, wake word or automatic microphone activation.

The [implementation plan](IMPLEMENTATION_PLAN.md) retains later milestones. Agent creation, recurring reports, host audio streaming and cross-host delegation are future work. This build uses direct connections and local speech.

### PR review follow-up

A switch to typing now stops voice capture. Dismissing the dialog without submitting clears any pending confirmation. Matching labels on one host include a distinguishing workspace or ID in the picker and readback. While the previous submission awaits a receipt, Drive holds off on new prompts.

Drive discards stale queue responses and labels counts as snapshots. A missing timeline read expires after 15 seconds so the user can request it again. System alerts now require an explicit daemon notification event. A status transition alone cannot override a delayed notification preference.

Local review checks passed with 27 JVM tests. The separate disposable-daemon test was skipped during this run. CI installs explicit SDK packages and verifies the APK signature before uploading the debug artifact.
