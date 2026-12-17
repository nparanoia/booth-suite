export interface SseEvent {
  event: string
  data: string
}

/**
 * 增量式 SSE 解析器：兼容 CRLF/CR/LF，仅剥离 data: 后最多 1 个可选前导空格，
 * 不 trim 内容空白以保留 LLM 流式 token 空格；EOF 时通过 flush 处理尾事件。
 */
export function createSseParser(onEvent: (ev: SseEvent) => void): {
  feed(chunk: string): void
  flush(): void
} {
  let buffer = ''

  function dispatchBlock(block: string) {
    const lines = block.split('\n')
    let eventName = 'message'
    const dataLines: string[] = []

    for (const line of lines) {
      if (!line || line.startsWith(':')) continue
      if (line.startsWith('event:')) {
        eventName = line.slice(6).trim() || 'message'
      } else if (line.startsWith('data:')) {
        const raw = line.slice(5)
        dataLines.push(raw.startsWith(' ') ? raw.slice(1) : raw)
      }
    }

    if (dataLines.length > 0) {
      onEvent({ event: eventName, data: dataLines.join('\n') })
    }
  }

  function feed(chunk: string) {
    if (!chunk) return
    buffer += chunk.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
    let boundary = buffer.indexOf('\n\n')
    while (boundary !== -1) {
      const block = buffer.slice(0, boundary)
      buffer = buffer.slice(boundary + 2)
      dispatchBlock(block)
      boundary = buffer.indexOf('\n\n')
    }
  }

  function flush() {
    if (!buffer) return
    const tail = buffer
    buffer = ''
    dispatchBlock(tail)
  }

  return { feed, flush }
}
