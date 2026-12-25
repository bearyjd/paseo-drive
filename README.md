# Paseo Drive

An independent Android voice companion for self-hosted [Paseo](https://github.com/getpaseo/paseo). Hear project updates, keep a private idea queue and send a confirmed follow-up to a selected agent. Apache 2.0. Experimental debug build.

**Use the phone controls only while parked.** Set up your hosts, select an agent and start listening before moving. Android Auto does not currently provide a category for coding assistants. There is no projected UI, steering-wheel binding, car messaging notification or always-on wake word. The phone uses normal Android audio routing. See [vehicle behavior and testing](VOICE.md).

## Install

Use Android 12 or newer. Install a trusted offline English TTS voice. On GrapheneOS, allow Network for remote profiles and Microphone for dictation. Android Auto and Google Play are optional. Keep Tailscale connected in the same profile.

Download the debug artifact from a successful GitHub Actions run if available, or build with JDK 25 and the Android SDK with platform 36 and build-tools 36.0.0.

```sh
export ANDROID_HOME="$HOME/Android/Sdk"
./gradlew testDebugUnitTest lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Gradle fetches dependencies and a checksum-verified US English Vosk model on the build machine. Debug builds use the local debug signing key. Switching build machines may require uninstalling first, which erases saved data. Use sample credentials for evaluation.

## Connect

1. Expose each daemon's direct WebSocket endpoint through a trusted TLS proxy on your tailnet, for example Tailscale Serve with HTTPS forwarding to the daemon's loopback port. Preserve the WebSocket upgrade and path. Keep access private and limit tailnet access to authorized devices. Do not use Funnel.
2. Choose **Add host**. Replace the sample DNS suffix below. Supply the daemon password if configured. Drive does not accept pairing links, relay URLs, untrusted certificates or credentials embedded in URLs.
3. Tap **Start session**. Grant microphone and notification access as desired. Wait for Connected. Use **Stop session** or the ongoing notification to disconnect. After a service timeout or process death, start again while parked.

| Profile | Example endpoint |
| --- | --- |
| Alto | `wss://alto.example.ts.net/ws` |
| Tower | `wss://tower.example.ts.net/ws` |
| DigitalOcean | `wss://do.example.ts.net/ws` |

## Talk to an agent

Before departure, choose **Listen** for one request or **Conversation** for up to five turns or 90 seconds. You can also type requests and confirmations while parked.

1. Say “Talk to NetLens on Tower” or choose **Select agent**. If several agents match, give the host, provider or exact title. If that still leaves multiple candidates, choose from the phone while parked.
2. Ask “What changed?” for the last available report. “Repeat that” repeats the selected agent's latest update. These queries use session data and do not send a prompt.
3. Say “Tell agent investigate battery usage.” For a running agent, use “Queue task investigate battery usage.” Check the recipient and message. Say **confirm send** within 60 seconds or **cancel**. Use the same input method for drafting and confirming.
4. Wait for **Accepted by the host** or **Queued by the host**. Submission alone does not confirm delivery. If delivery is unknown, check Paseo before repeating. A subsequent agent update can come from another client.

Drive requires the daemon to advertise `nonAgentMessageQueue` for sending. Older hosts can still provide monitoring. Confirmation uses one turn in Conversation. When turns remain, Drive waits up to 15 seconds for a selected agent update before ending the exchange. Start a fresh session interaction to ask for an update later.

### Speech settings

Select **Driving** while parked for short replies and grouped alerts. Use “Read alerts” to hear them. **Quiet alerts** suppresses unsolicited speech. **Screen only** mutes speech and prevents voice confirmation without an audible readback. A detected route change or audio interruption cancels an unconfirmed draft. A fresh listening action is required to resume. The driving preference is manual. It does not detect the car or start the microphone automatically.

**Use a restricted agent.** A confirmed prompt goes to the actual agent with its existing tools and permissions. Drive filters common commands and never grants permissions. Natural language filters cannot enforce a sandbox. Enforce restrictions on the daemon and agent. Never use unattended privileged agents. Anyone nearby can speak a confirmation. Leave reviews, approvals, commands, deployments and destructive changes for the regular Paseo client when parked. Check Paseo after uncertain delivery before repeating a message.

| Try saying | What happens |
| --- | --- |
| List hosts | Names saved hosts and flags offline ones |
| List projects on Tower | Lists known projects including those without visible agents where supported |
| Talk to Atlas on Alto | Selects an exact host and agent match |
| Queue status | Reads the latest available count for the selected agent |
| Give me my morning project briefing | Counts current active, idle and attention states |
| What is happening on Alto | Filters by host |
| Which agents have finished | Lists idle and closed agents, without assuming success |
| Which projects need my attention | Lists errors and pending permissions |
| Summarize what Codex accomplished overnight | Reads a recent report excerpt from the last 12 hours |
| Save an idea to improve NetLens | Saves an encrypted local note |
| Remind me to review the Atlas changes | Adds to Review later without scheduling an alarm |

There is no telemetry or intermediary service. The phone stores host records and notes encrypted with Android Keystore. Agent snapshots live in memory. Notification content and speech can disclose project information to bystanders.

## Try without a daemon

With Node.js 22 or newer, run `npm ci --ignore-scripts --prefix mock` and `node mock/daemon.cjs`. Forward the emulator port using `adb -e reverse tcp:17867 tcp:17867`. Add `ws://127.0.0.1:17867/ws` as Alto. The mock accepts an optional MOCK_PASSWORD environment variable. Select Atlas, send a test message, background the app and check the completion notification. Restart the mock to test reconnect. Additional instances accept a port argument.

[Implementation plan](IMPLEMENTATION_PLAN.md) · [Architecture and compatibility](DEVELOPMENT.md) · [Protocol](PROTOCOL.md) · [Voice and car limitations](VOICE.md) · [Contributor instructions](AGENTS.md)
