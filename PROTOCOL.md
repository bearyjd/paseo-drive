# Paseo Drive interoperability

Drive speaks the direct WebSocket protocol from [getpaseo/paseo at 1cbc79d](https://github.com/getpaseo/paseo/tree/1cbc79dcfe5058156185b174aa06aca2df87615e). It runs independently of the Paseo app. [Paseo plugins](https://github.com/getpaseo/paseo/blob/1cbc79dcfe5058156185b174aa06aca2df87615e/docs/plugins.md) contribute daemon RPCs and in-app surfaces. A plugin does not register a separate Android service. Drive sends text and does not forward microphone audio into Paseo voice mode or dictation.

## Connection

Use a trusted direct endpoint such as `wss://paseo.example.org/ws` with a valid certificate. A TLS proxy must forward WebSocket upgrades. Keep the daemon protected by authentication and network access controls. HTTP and WS are restricted to loopback. Do not put credentials in the URL. Drive disables redirects and sends the optional daemon password in the protocol v1 mobile `hello.auth` object. Relay pairing, device challenge signatures, plugin authentication, custom proxy authorization and older bearer-only daemons are unsupported.

Each host gets a separate client ID and socket. A session requests `workspace.read` and `workspace.write` to list agents, fetch timeline excerpts and send prompts. See [operation permissions](https://github.com/getpaseo/paseo/blob/1cbc79dcfe5058156185b174aa06aca2df87615e/packages/server/src/server/authorization/operation-permissions.ts). These permissions can be broad. A prompt may cause file edits, command execution or other actions allowed by the receiving agent. Drive never grants agent permission requests. Review them in Paseo.

## Wire behavior

The [message schemas](https://github.com/getpaseo/paseo/blob/1cbc79dcfe5058156185b174aa06aca2df87615e/packages/protocol/src/messages.ts) define the JSON frames. After the daemon sends a session status with `server_info`, Drive requests pages of 200 visible agents with a live directory subscription. It applies `agent_update` upserts and removals. Live changes override older rows during pagination. Project names come from working directories. Archived, internal and background agents are excluded. Pending permissions take precedence over lifecycle status. A queued next turn is treated as running.

On connection, Drive requests the last 12 projected timeline rows for up to 20 recently updated idle Codex agents. It also requests a tail when an agent becomes idle. It keeps up to 1,200 characters of the latest assistant message after the last user message. Tool and reasoning rows are skipped. An excerpt can include sensitive text. It is neither a complete activity history nor evidence that work succeeded. An idle transition can come from another Paseo client. Reconnect rebuilds the directory without replaying missed announcements.

Drive uses `send_agent_message_request` with a full agent ID, unique message ID and `activeTurnBehavior=queue`. An active turn can finish before the daemon starts a queued prompt. A successful local send only means the socket accepted the frame. A negative acknowledgement or RPC error reports failure. If the connection drops before acknowledgement, delivery is uncertain. Check Paseo before repeating a prompt. The client retries transient connection failures with a delay from one to sixty seconds and never resends prompts.

## Tests

Run `./gradlew testDebugUnitTest --tests '*PaseoClientTest*'`. The loopback WebSocket fixture exercises the handshake, directory subscription, prompt targeting, declined sends, live updates, filtered replies, reconnect and authentication rejection. Production interoperability still needs a smoke test with the target daemon and its TLS configuration.
