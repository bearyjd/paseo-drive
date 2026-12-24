// Loopback fixture. Never executes a prompt or records its contents.
const { WebSocketServer } = require('ws')
const port = Number(process.argv[2] || 17867)
const server = new WebSocketServer({ host: '127.0.0.1', port })
server.on('connection', socket => {
  const agent = { id: 'example', title: 'Atlas', cwd: '/demo/Atlas', provider: 'codex', status: 'idle' }
  let reply = 'The sample tests passed.'
  function emit(type, payload) {
    if (socket.readyState === 1) socket.send(JSON.stringify({ type: 'session', message: { type, payload } }))
  }
  function update(status) {
    Object.assign(agent, { status, updatedAt: new Date().toISOString() })
    emit('agent_update', { kind: 'upsert', agent })
  }
  let ready = false
  socket.on('message', data => {
    let frame
    try { frame = JSON.parse(data.toString()) } catch { return socket.close() }
    if (!ready) {
      if (frame.type !== 'hello' || (process.env.MOCK_PASSWORD && frame.auth?.password !== process.env.MOCK_PASSWORD)) {
        return socket.send(JSON.stringify({ type: 'hello.rejected', reason: 'incorrect_password' }))
      }
      ready = true
      return emit('status', { status: 'server_info' })
    }
    const { type, requestId, agentId } = frame.message || {}
    if (type === 'fetch_agents_request') {
      agent.updatedAt = new Date().toISOString()
      emit('fetch_agents_response', { requestId, entries: [{ agent }] })
    } else if (type === 'send_agent_message_request') {
      const accepted = agentId === agent.id && agent.status === 'idle'
      emit('send_agent_message_response', { requestId, accepted })
      if (accepted) {
        console.log('Accepted a test message')
        update('running')
        reply = 'I received your message. No tools were used.'
        setTimeout(() => update('idle'), 3000)
      }
    } else if (type === 'fetch_agent_timeline_request') {
      emit('fetch_agent_timeline_response', { requestId, agentId, entries: [{ item: { type: 'assistant_message', text: reply } }] })
    }
  })
  socket.on('error', () => socket.close())
})
