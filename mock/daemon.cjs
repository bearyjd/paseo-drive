// Loopback fixture. Never executes a prompt or records its contents.
const { WebSocketServer } = require('ws')
const scenario = process.env.MOCK_SCENARIO || 'accept'
const queue = scenario !== 'unsupported'
const port = Number(process.argv[2] || 17867)
const server = new WebSocketServer({ host: '127.0.0.1', port })
server.on('connection', socket => {
  const agent = { id: 'example', title: 'Atlas', cwd: '/demo/Atlas', provider: 'codex', workspaceId: 'demo', status: scenario === 'busy' ? 'running' : 'idle' }
  let queued = []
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
      return emit('status', { status: 'server_info', features: {
        nonAgentMessageQueue: queue, agentMessageQueue: queue, stableProjectIdentity: true
      } })
    }
    const { type, requestId, agentId, activeTurnBehavior, messageId } = frame.message || {}
    if (type === 'fetch_agents_request') {
      agent.updatedAt = new Date().toISOString()
      emit('fetch_agents_response', { requestId, entries: [{ agent }] })
      if (scenario === 'competing') setTimeout(() => {
        update('running')
        setTimeout(() => {
          reply = 'Another client requested this update.'
          update('idle')
          emit('agent_attention_required', { agentId: agent.id, reason: 'finished',
            timestamp: new Date().toISOString(), shouldNotify: true })
        }, 1200)
      }, 3000)
    } else if (type === 'fetch_workspaces_request') {
      emit('fetch_workspaces_response', { requestId,
        entries: [{ id: 'demo', name: 'main', projectDisplayName: 'NetLens' }],
        emptyProjects: [{ projectDisplayName: 'Empty' }], pageInfo: { hasMore: false } })
    } else if (type === 'agent.queue.sync.request') {
      emit('agent.queue.sync.response', { requestId, snapshot: { items: queued }, error: null })
    } else if (type === 'send_agent_message_request') {
      if (scenario === 'drop') return socket.close(1012, 'restart')
      if (scenario === 'timeout') return
      if (scenario === 'rpc') return emit('rpc_error', { requestId, requestType: type, error: 'Denied' })
      const accepted = queue && agentId === agent.id && activeTurnBehavior === 'queue' && scenario !== 'reject'
      const receipt = { requestId, agentId, messageId, accepted, error: accepted ? null : 'Denied' }
      if (accepted && agent.status === 'running') {
        receipt.deliveryStatus = 'queued'
        queued.push({ seq: queued.length + 1, value: { id: messageId } })
      }
      setTimeout(() => {
        emit('send_agent_message_response', receipt)
        if (!accepted || receipt.deliveryStatus) return
        update('running')
        reply = 'I received your message. No tools were used.'
        setTimeout(() => {
          queued = []
          update('idle')
          emit('agent_attention_required', { agentId, reason: 'finished',
            timestamp: new Date().toISOString(), shouldNotify: true })
        }, 3000)
      }, scenario === 'late' ? 17000 : scenario === 'delay' ? 3000 : 0)
    } else if (type === 'fetch_agent_timeline_request') {
      emit('fetch_agent_timeline_response', { requestId, agentId, entries: [{ item: { type: 'assistant_message', text: reply } }] })
    }
  })
  socket.on('error', () => socket.close())
})
