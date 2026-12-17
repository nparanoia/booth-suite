import axios from 'axios'
import { createSseParser } from '@/utils/sse'

const agentBase = () => import.meta.env.VITE_AGENT_BASE || '/agent'

export interface AgentConfirmCard {
  ticketId: string
  action: string
  orderSn: string
  orderItemId?: number | null
  reason?: string | null
  summary?: string | null
}

export interface AgentChatBody {
  reply?: string
  conversationId?: string
  intent?: string
  sources?: string[]
  confirm?: AgentConfirmCard | null
  debug?: Record<string, unknown>
}

export interface AgentChatPayload {
  message: string
  conversationId: string
  contextOrderSn?: string
  contextHint?: string
  provider?: string
  model?: string
}

export interface AgentProviderCatalogItem {
  id: string
  label: string
  model: string
  models: string[]
}

export interface AgentModelsBody {
  enabled: boolean
  activeProvider: string
  activeModel: string
  fallbackEnabled: boolean
  providers: AgentProviderCatalogItem[]
}

export interface AgentStreamErrorMeta {
  status?: number
  retryable: boolean
}

export type AgentStreamHandlers = {
  onStarted?: (runId: string, conversationId?: string) => void
  onProgress?: (text: string) => void
  onToken?: (text: string) => void
  onDone?: (body: AgentChatBody) => void
  onError?: (message: string, meta?: AgentStreamErrorMeta) => void
  onCancelled?: () => void
}

function mapHttpError(status: number | undefined, raw: string): string {
  if (status === 401) return '请先登录后再使用客服'
  if (status === 403) return raw || '没有权限执行该操作'
  if (status === 429) return raw || '客服繁忙，请稍后再试'
  if (status === 502 || status === 503 || status === 504) {
    return raw || '客服服务暂时不可用，请确认 booth-agent 已启动'
  }
  if (!status) return '无法连接客服服务，请确认 booth-agent（默认 8091）已启动'
  return raw || `客服请求失败（${status}）`
}

export function agentErrorMessage(error: unknown): string {
  if (axios.isAxiosError(error)) {
    const status = error.response?.status
    const data = error.response?.data as { message?: string; code?: number } | undefined
    return mapHttpError(status, data?.message || '')
  }
  if (error instanceof TypeError) {
    return '无法连接客服服务，请确认 booth-agent（默认 8091）已启动'
  }
  if (error instanceof Error) return error.message
  return '客服暂时不可用'
}

/** 校验 booth-agent 业务包装 { code, message, data } */
export function unwrapAgentResult<T>(payload: unknown): T {
  if (payload && typeof payload === 'object' && 'code' in payload) {
    const body = payload as { code: number; message?: string; data?: T }
    if (typeof body.code === 'number' && body.code !== 0) {
      throw new Error(body.message || '客服业务失败')
    }
    return (body.data ?? payload) as T
  }
  return payload as T
}

export async function fetchAgentModels(): Promise<AgentModelsBody> {
  const { data } = await axios.get(`${agentBase()}/app/chat/models`, {
    timeout: 8_000,
  })
  return unwrapAgentResult<AgentModelsBody>(data)
}

export async function postChatSync(
  token: string,
  payload: AgentChatPayload,
): Promise<AgentChatBody> {
  try {
    const { data } = await axios.post(`${agentBase()}/app/chat`, payload, {
      headers: { Authorization: `Bearer ${token}` },
      timeout: 120_000,
    })
    return unwrapAgentResult<AgentChatBody>(data)
  } catch (error) {
    throw new Error(agentErrorMessage(error))
  }
}

/** SSE 流式对话；返回 AbortController 便于取消。 */
export function postChatStream(
  token: string,
  payload: AgentChatPayload,
  handlers: AgentStreamHandlers,
): AbortController {
  const controller = new AbortController()
  let started = false
  let terminalSeen = false

  function isRetryableStatus(status: number): boolean {
    return status === 404 || status === 405 || status === 406 || status === 415 || status >= 500
  }

  const parser = createSseParser(({ event: eventName, data }) => {
    let payloadJson: Record<string, unknown> = {}
    try {
      payloadJson = JSON.parse(data) as Record<string, unknown>
    } catch {
      payloadJson = { text: data }
    }
    if (eventName === 'started') {
      started = true
      handlers.onStarted?.(
        String(payloadJson.runId || ''),
        payloadJson.conversationId ? String(payloadJson.conversationId) : undefined,
      )
    } else if (eventName === 'progress') {
      handlers.onProgress?.(String(payloadJson.text || '处理中'))
    } else if (eventName === 'token') {
      handlers.onToken?.(String(payloadJson.text || ''))
    } else if (eventName === 'cancelled') {
      terminalSeen = true
      handlers.onCancelled?.()
    } else if (eventName === 'done') {
      terminalSeen = true
      handlers.onDone?.(payloadJson as AgentChatBody)
    } else if (eventName === 'error') {
      terminalSeen = true
      handlers.onError?.(String(payloadJson.message || '客服出错了'), { retryable: false })
    }
  })

  void (async () => {
    try {
      const res = await fetch(`${agentBase()}/app/chat/stream`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
          Accept: 'text/event-stream',
        },
        body: JSON.stringify(payload),
        signal: controller.signal,
      })
      if (!res.ok) {
        let message = mapHttpError(res.status, '')
        try {
          const json = (await res.json()) as { message?: string }
          if (json.message) message = mapHttpError(res.status, json.message)
        } catch {
          /* ignore */
        }
        terminalSeen = true
        handlers.onError?.(message, {
          status: res.status,
          retryable: isRetryableStatus(res.status),
        })
        return
      }
      if (!res.body) {
        terminalSeen = true
        handlers.onError?.('浏览器不支持流式响应', { retryable: true })
        return
      }
      const reader = res.body.getReader()
      const decoder = new TextDecoder('utf-8')
      while (true) {
        const { value, done } = await reader.read()
        if (done) break
        parser.feed(decoder.decode(value, { stream: true }))
      }
      parser.feed(decoder.decode())
      parser.flush()
      if (!terminalSeen && !controller.signal.aborted) {
        handlers.onError?.('流式连接意外中断，请重试', { retryable: false })
      }
    } catch (error) {
      if (controller.signal.aborted) {
        handlers.onCancelled?.()
        return
      }
      handlers.onError?.(agentErrorMessage(error), { retryable: !started })
    }
  })()
  return controller
}

export async function confirmAgentAction(
  token: string,
  ticketId: string,
): Promise<AgentChatBody> {
  try {
    const { data } = await axios.post(
      `${agentBase()}/app/chat/confirm`,
      { ticketId },
      { headers: { Authorization: `Bearer ${token}` }, timeout: 30_000 },
    )
    return unwrapAgentResult<AgentChatBody>(data)
  } catch (error) {
    throw new Error(agentErrorMessage(error))
  }
}

export async function discardAgentAction(
  token: string,
  ticketId: string,
): Promise<AgentChatBody> {
  try {
    const { data } = await axios.post(
      `${agentBase()}/app/chat/confirm/discard`,
      { ticketId },
      { headers: { Authorization: `Bearer ${token}` }, timeout: 15_000 },
    )
    return unwrapAgentResult<AgentChatBody>(data)
  } catch (error) {
    throw new Error(agentErrorMessage(error))
  }
}

export async function cancelChatRun(token: string, runId: string): Promise<void> {
  if (!runId) return
  try {
    await axios.post(
      `${agentBase()}/app/chat/cancel`,
      { runId },
      { headers: { Authorization: `Bearer ${token}` } },
    )
  } catch {
    /* ignore */
  }
}
