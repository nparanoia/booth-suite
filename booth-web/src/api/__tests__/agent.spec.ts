import { afterEach, describe, it, expect, vi } from 'vitest'
import axios from 'axios'
import { agentErrorMessage, postChatStream, unwrapAgentResult } from '@/api/agent'

function makeStreamResponse(chunks: string[], status = 200): Response {
  const encoder = new TextEncoder()
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(encoder.encode(chunk))
      }
      controller.close()
    },
  })
  return new Response(stream, {
    status,
    headers: { 'Content-Type': 'text/event-stream' },
  })
}

async function flushMicrotasks() {
  for (let i = 0; i < 8; i++) {
    await Promise.resolve()
  }
}

describe('agent api', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('unwraps Result envelope and throws on non-zero business code', () => {
    expect(unwrapAgentResult({ code: 0, data: { reply: 'hi' } })).toEqual({ reply: 'hi' })
    expect(() => unwrapAgentResult({ code: 40001, message: '重复请求' })).toThrow('重复请求')
  })

  it('maps axios HTTP errors to friendly Chinese messages', () => {
    const err429 = new axios.AxiosError('Too Many Requests', 'ERR_BAD_REQUEST', undefined, undefined, {
      status: 429,
      data: { message: '限流中' },
    } as never)
    expect(agentErrorMessage(err429)).toBe('限流中')
  })

  it('dispatches full SSE stream lifecycle', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      makeStreamResponse([
        'event: started\ndata: {"runId":"r1","conversationId":"c1"}\r\n\r\n',
        'event: progress\ndata: {"text":"正在查单"}\r\n\r\n',
        'event: token\ndata: {"text":"您"}\r\n\r\n',
        'event: done\ndata: {"reply":"您好","conversationId":"c1"}\r\n\r\n',
      ]),
    )

    const onStarted = vi.fn()
    const onProgress = vi.fn()
    const onToken = vi.fn()
    const onDone = vi.fn()
    const onError = vi.fn()

    postChatStream(
      'tok',
      { message: '查单', conversationId: 'c1' },
      { onStarted, onProgress, onToken, onDone, onError },
    )

    await flushMicrotasks()
    await new Promise((r) => setTimeout(r, 20))

    expect(fetchSpy).toHaveBeenCalledOnce()
    expect(onStarted).toHaveBeenCalledWith('r1', 'c1')
    expect(onProgress).toHaveBeenCalledWith('正在查单')
    expect(onToken).toHaveBeenCalledWith('您')
    expect(onDone).toHaveBeenCalledWith({ reply: '您好', conversationId: 'c1' })
    expect(onError).not.toHaveBeenCalled()
  })

  it('reports non-retryable error when stream closes cleanly without done/error/cancelled', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      makeStreamResponse(['event: started\ndata: {"runId":"r2"}\n\n']),
    )

    const onError = vi.fn()
    postChatStream('tok', { message: 'hi', conversationId: 'c2' }, { onError })

    await new Promise((r) => setTimeout(r, 20))

    expect(onError).toHaveBeenCalledWith('流式连接意外中断，请重试', { retryable: false })
  })

  it('marks 429 as non-retryable and 502 as retryable', async () => {
    vi.spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(new Response(JSON.stringify({ message: '限流' }), { status: 429 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({ message: '网关异常' }), { status: 502 }))

    const err1 = vi.fn()
    postChatStream('tok', { message: 'a', conversationId: 'c1' }, { onError: err1 })
    await new Promise((r) => setTimeout(r, 20))
    expect(err1).toHaveBeenCalledWith('限流', { status: 429, retryable: false })

    const err2 = vi.fn()
    postChatStream('tok', { message: 'b', conversationId: 'c1' }, { onError: err2 })
    await new Promise((r) => setTimeout(r, 20))
    expect(err2).toHaveBeenCalledWith('网关异常', { status: 502, retryable: true })
  })

  it('triggers onCancelled when aborted via AbortController', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockImplementation((_url, init) => {
      return new Promise<Response>((_resolve, reject) => {
        init?.signal?.addEventListener('abort', () => {
          reject(new DOMException('Aborted', 'AbortError'))
        })
      })
    })

    const onCancelled = vi.fn()
    const controller = postChatStream(
      'tok',
      { message: 'hi', conversationId: 'c3' },
      { onCancelled },
    )
    controller.abort()
    await new Promise((r) => setTimeout(r, 20))

    expect(fetchSpy).toHaveBeenCalledOnce()
    expect(onCancelled).toHaveBeenCalledOnce()
  })
})
