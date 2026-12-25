# Paseo Drive implementation plan

**0.2 development milestone**

See [the verification log](DEVELOPMENT.md) for implemented scope and pending device checks. The scenarios below are acceptance criteria.

From a session started while parked, the user can select “NetLens on Tower” by voice, hear what changed, dictate a follow-up, confirm exactly once, hear the daemon's delivery status and receive a concise reply. The same conversation works on the phone, on headphones and alongside Android Auto. If a call interrupts confirmation, nothing is sent.

## Baseline and decisions

Start from app commit `987c15e` and [design notes](DEVELOPMENT.md) at `303adda`. The existing app has direct connections, a local encrypted inbox, offline English recognition, speech output, a manual idle-agent picker and confirmed messages. The original 10 tests and emulator smoke checks are the baseline. Audible end-to-end conversation on GrapheneOS and vehicle projection remain unverified.

Keep the Kotlin app, platform views and foreground service. Use one conversation engine and two speech preferences, standard and driving. Driving mode shortens replies and batches routine alerts. It never expands permissions. The user can select it before departure even if the phone cannot detect projection. Do not require a plugin, a cloud account, a car tile, an assistant button or automatic microphone startup.

## 0.2 delivery sequence

### 1. Establish the device and protocol baseline

Begin two independent checks immediately. Record results in DEVELOPMENT.md.

- **Phone.** On a parked GrapheneOS device, verify offline English TTS, Vosk recognition, app permissions, screen lock, speaker and headset routing. Use a sample local note first. Reproduce a call or focus interruption during readback. Record whether the microphone stops and whether speech resumes unexpectedly.
- **Host.** Extend mock/daemon.cjs and the WebSocket fixture to advertise different capabilities and simulate delayed receipts, rejection, dropped connections and competing clients. Test a disposable upstream daemon over trusted TLS before using any live profile. Record the daemon revision, advertised features and auth method for each tested host. Never copy credentials or transcript contents into test reports.

**Exit check** — A repeatable mock scenario exists for each delivery outcome. Any device failure has a reproducible case and remains a release blocker for that route. Development of steps 2 and 3 can continue with fixtures.

### 2. Make message delivery trustworthy

Change PaseoClient.kt and DriveService.kt first. Replace the Boolean send result with a per-host record containing connection generation, agent ID, request ID, message ID and state. Distinguish local submission, daemon acceptance, queue admission, rejection and unknown delivery. Completion is a separate event.

- Read the host's [queue capability](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/client/src/daemon-client-core.ts#L5382-L5395). If safe queue semantics are unavailable, keep monitoring and local capture available. Never silently fall back to interrupt. Keep busy-agent sends disabled until step 6.
- Match receipts to the exact pending request. After a timeout or disconnect without a receipt, say “Delivery unknown. Check Paseo before sending again.” Never replay a prompt. Ignore stale callbacks from an earlier socket.
- Distinguish an agent update from a proven response to this user's message. If another client could have triggered the turn, announce “Atlas has an update.” Retain the latest update for “repeat that” if audio is busy.

**Exit check** — Tests prove one outbound frame per confirmed draft, no send on incompatible hosts, no false acceptance, no replay after reconnect and no cross-host mix-up when two agents share an ID. Verify the same sequence with a restricted test agent.

### 3. Select hosts, projects and agents by voice

Build the directory independently of step 2. Integrate both before enabling voice sends. Add project and workspace discovery to PaseoClient.kt, with directory-name fallback clearly marked for older hosts. Extract a pure Kotlin resolver and session state from Hub and Conversation.kt.

- Understand “List projects on Alto,” “Talk to Atlas on Tower,” “What changed?”, “Tell agent…”, “Repeat that,” “Cancel” and “Stop.” Use saved aliases, exact host-qualified matches and short clarification questions. Never pick a destination from a fuzzy match alone.
- Keep the last verified target and recent reply in memory. Bind the exact text and resolved destination to a single-use draft. Read both back. Keep the 60-second maximum and require “confirm send.” Clear the draft on cancellation, new input, target change, focus loss, route change, disconnect or service shutdown.
- Keep role boundaries explicit. A briefing or brainstorming question stays local unless the user chooses to send it. Agent replies are output only. No spoken approvals, shell actions, deployments or destructive operations. Require server-enforced tool restrictions on any agent used for driving.

**Exit check** — Two hosts containing Atlas trigger clarification. An interrupted or expired confirmation cannot send. A renamed, removed or busy destination blocks submission. With no network, “save an idea” survives restart and is never sent automatically.

### 4. Make conversations work across audio routes

In Voice.kt, DriveService.kt and MainActivity.kt, separate audio events from conversation state. Keep listening bounded and user-started. Support a short follow-up window after an answer within the existing session budget. After that window, retain the answer for the next explicit session interaction. Avoid an always-open microphone.

- Prioritize calls and navigation. Stop capture and playback on focus loss. Do not restart listening after a call without a fresh user action. Keep notes and already submitted work intact.
- On a route change, pause output so private replies do not spill onto the phone speaker. Preserve the target if still valid, discard unconfirmed text and require a fresh listening action. Provide a parked control for speaker privacy and quiet alerts.
- Test the manual driving preference first. Investigate automatic context detection separately against current official Android APIs. Bluetooth alone does not identify Android Auto or prove the car is parked.

**Exit check** — Complete the release scenario below on the phone and a headset. Run the [parked checklist](VOICE.md) on an Android Auto development phone with DHU and in a parked vehicle. Record actual microphone and output routes. If projection cannot be verified, release only the verified phone experience and label vehicle support experimental.

## Release scenario and evidence

| Scenario | Required result |
| --- | --- |
| Three profiles, one offline | Briefing names missing coverage and selection stays on the requested host |
| “Talk to NetLens on Tower” followed by a question and confirmed follow-up | No screen input after session start during the exchange, one prompt, accurate receipt, concise update |
| Music, navigation, incoming call or unplugged headset during confirmation | No accidental send or private speaker playback, no automatic capture restart after interruption |
| Disconnect before or after a receipt | Report uncertainty only when appropriate, reconnect monitoring, never duplicate the instruction |
| App backgrounded, screen locked, then service stopped | Notification and audio behavior recorded, microphone and sockets released on stop |
| No TTS, denied microphone or notifications | Explain unavailable features, preserve text and offline notes, never assume confirmation |

Run `./gradlew testDebugUnitTest lintDebug assembleDebug` and verify the debug APK with `apksigner verify --verbose`. Add regression tests to the four existing suites and a fake audio-event test harness. Keep mock results, real daemon checks and physical device observations separate. Publish the tested compatibility matrix with the build.

## After 0.2

5. **Briefings and attention.** Use upstream finished, error and permission events, respect notification preferences and deduplicate against directory updates. Include recent activity since the last briefing, schedule outcomes and unanswered items. Never mark an item read merely because it was spoken.
6. **Controlled delegation.** On capable hosts, offer explicitly confirmed queueing behind busy agents and queue inspection. Add parked configuration of provider, model, workspace and restricted agent presets before offering confirmed task creation. Keep provider changes and schedule management parked.
7. **Optional host speech and coordination.** Evaluate opt-in host dictation against local speech for latency, privacy and project-name accuracy. Native voice mode can forward speech directly, so do not use it to bypass readback. Evaluate scheduled summaries, one-hop connected hosts and existing plugins only after direct sessions are reliable. Introduce a new plugin only for a demonstrated server-side need, such as enforcing a restricted operation set.

**First pull request** — Add host capability fixtures, receipt tracking and interruption tests. Demonstrate an accepted prompt, an unsupported host and a disconnect before acknowledgement. Keep the existing voice controls while those outcomes are verified.
