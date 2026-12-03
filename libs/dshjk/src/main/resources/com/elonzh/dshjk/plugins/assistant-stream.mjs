export const name = 'dshjk-assistant-stream'
export const inject = ['agents']

export function apply(ctx, config) {
  const chunks = new Set(config?.chunks ?? ['text-delta', 'reasoning-delta'])
  const output = process.stdout

  ctx.on('agent/assistant-stream', ({ agent, frame }) => {
    if (frame.type === 'chunk' && !chunks.has(frame.chunk.type)) return
    if (output.destroyed || output.writableNeedDrain) return

    // The SDK server writes complete JSON-RPC lines to this same stream.
    // Sharing its write order keeps live chunks ahead of the durable settlement.
    const notification = {
      jsonrpc: '2.0',
      method: 'dshjk.assistant-stream',
      params: { sessionId: String(agent.session.id), frame },
    }
    output.write(`${JSON.stringify(notification)}\n`)
  })
}
