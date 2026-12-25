# Paseo Drive interoperability

Drive speaks the direct WebSocket protocol from [getpaseo/paseo at 5d3909a](https://github.com/getpaseo/paseo/tree/5d3909a5b4f1fa45b10e9c94601bcbe737910567). It runs independently of the Paseo app. [Paseo plugins](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/docs/plugins.md) contribute daemon RPCs and in-app surfaces. A plugin does not register a separate Android service. Drive sends text and does not forward microphone audio into Paseo voice mode or dictation.

## Connection

Use a trusted direct endpoint such as `wss://paseo.example.org/ws` with a valid certificate. A TLS proxy must forward WebSocket upgrades. Keep the daemon protected by authentication and network access controls. HTTP and WS are restricted to loopback. Do not put credentials in the URL. Drive disables redirects and sends the optional daemon password in the protocol v1 mobile `hello.auth` object. Relay pairing, device challenge signatures, plugin authentication, custom proxy authorization and older bearer-only daemons are unsupported.

Each host gets a separate client ID and socket. A session requests `workspace.read` and `workspace.write` to list agents, fetch timeline excerpts and send prompts. See [operation permissions](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/server/src/server/authorization/operation-permissions.ts). These permissions can be broad. A prompt may cause file edits, command execution or other actions allowed by the receiving agent. Drive never grants agent permission requests. Review them in Paseo.

## Wire behavior

The [message schemas](https://github.com/getpaseo/paseo/blob/5d3909a5b4f1fa45b10e9c94601bcbe737910567/packages/protocol/src/messages.ts) define the JSON frames. After the daemon sends a session status with `server_info`, Drive requests pages of 200 visible agents with a live directory subscription. It applies `agent_update` upserts and removals. Live changes override older rows during pagination. Hosts advertising stable project identity or non-agent queue support also receive paginated `fetch_workspaces_request` calls. Drive joins workspace names and project display names by workspace ID and includes empty projects. This directory is a connection-time snapshot. Reconnect to refresh renamed projects. Missing metadata leaves the working directory as a fallback. Archived, internal and background agents are excluded. Pending permissions take precedence over lifecycle status. A queued next turn is treated as running.

On connection, Drive requests the last 12 projected timeline rows for up to 20 recently updated idle Codex agents. It also requests a tail when an agent becomes idle or an idle agent without a report is selected. It keeps up to 1,200 characters of the latest assistant message after the last user message. Tool and reasoning rows are skipped. An excerpt can include sensitive text. It is neither a complete activity history nor evidence that work succeeded. An idle transition can come from another Paseo client. Reconnect rebuilds the directory without replaying missed announcements.

## Delivery and attention

Drive requires `server_info.features.nonAgentMessageQueue` to be exactly true to send. Unsupported hosts remain available for monitoring. Every `send_agent_message_request` carries the full agent ID, fresh request and message IDs and `activeTurnBehavior=queue`. The client rechecks the confirmed host connection generation and agent snapshot and requires explicit opt-in for a running target. The daemon may queue a prompt if the agent becomes busy in transit.

Local submission means only that the socket accepted the frame. A matching `send_agent_message_response` must name the same request and agent and match the message ID when supplied. Acceptance and `deliveryStatus=queued` are distinct from completion. Negative receipts and correlated RPC errors indicate rejection. After 15 seconds or a disconnect without a receipt, delivery is unknown. Check Paseo before resending. Late and duplicate receipts are ignored. Transient connection retries back off from one to sixty seconds and never replay prompts.

When `agentMessageQueue` is advertised, Drive requests read-only `agent.queue.sync.request` snapshots for up to 20 initially running agents, running transitions and queue admissions. The client retains counts only. Counts may change between snapshots. An unavailable count is unknown. Drive never promotes or withdraws queued items.

`agent_attention_required` supplies finished, permission and error events. Drive requires an explicit `shouldNotify=true` for system alerts and deduplicates the same reason until a running transition or new reason. Hosts without these events still show live status changes, but do not generate inferred system alerts. Updates may originate from other clients and are never proof of completion of a particular prompt.

## Tests

Run `./gradlew testDebugUnitTest --tests '*PaseoClientTest*' --tests '*MultiHostTest*'`. The WebSocket fixtures exercise correlation, reconnect, queue handling, project discovery and host isolation. For interactive loopback testing run `MOCK_SCENARIO=busy node mock/daemon.cjs 17867`. Choose one scenario per process.

| Scenario | Expected result |
| --- | --- |
| accept, delay | Acceptance immediately or after three seconds, then an agent update |
| busy | Explicit queue admission with a growing snapshot count |
| unsupported | Monitoring only |
| reject, rpc | Declined receipt or RPC error |
| drop, timeout, late | Unknown delivery after a disconnect, silence or a 17-second receipt |
| competing | Independent agent update without a local prompt |

The mock uses synthetic data and does not run agents. A separate opt-in JVM smoke test verified password rejection, successful authentication and directory loading against a disposable 0.22.4 daemon behind a TLS proxy. No real agent received a message.


To repeat the smoke test, point `DRIVE_TEST_DAEMON` at an isolated `wss://127.0.0.1:PORT/ws` endpoint with a certificate trusted by the test JVM, set `DRIVE_TEST_PASSWORD` to its disposable password, then run `./gradlew testDebugUnitTest --tests '*DaemonSmokeTest*' --rerun-tasks`. It tries an incorrect password first. Do not use a production host. Without a loopback test URL this test is skipped.
