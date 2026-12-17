import { describe, it, expect } from 'vitest'
import { createSseParser, type SseEvent } from '@/utils/sse'

describe('createSseParser', () => {
  it('parses CRLF chunks and preserves token leading/trailing whitespace', () => {
    const events: SseEvent[] = []
    const parser = createSseParser((ev) => events.push(ev))

    parser.feed('event: token\r\ndata: {"text":" hello "}\r\n\r\nevent: token\r\n')
    parser.feed('data:  world\r\n\r\n')

    expect(events).toEqual([
      { event: 'token', data: '{"text":" hello "}' },
      { event: 'token', data: ' world' },
    ])
  })

  it('joins multi-line data and skips heartbeat comments', () => {
    const events: SseEvent[] = []
    const parser = createSseParser((ev) => events.push(ev))

    parser.feed(': keep-alive\n\n')
    parser.feed('event: progress\n: comment\ndata: first line\ndata: second line\n\n')

    expect(events).toEqual([
      { event: 'progress', data: 'first line\nsecond line' },
    ])
  })

  it('flushes trailing event without closing double newline on EOF', () => {
    const events: SseEvent[] = []
    const parser = createSseParser((ev) => events.push(ev))

    parser.feed('event: done\ndata: {"reply":"ok"}')
    expect(events).toHaveLength(0)

    parser.flush()
    expect(events).toEqual([{ event: 'done', data: '{"reply":"ok"}' }])
  })
})
