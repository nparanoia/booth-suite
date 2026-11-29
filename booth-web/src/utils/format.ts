import type { SkuSpec } from '@/types/api'

export function money(value: number | string | null | undefined) {
  const n = Number(value || 0)
  return n.toFixed(2)
}

export function specsText(specs: SkuSpec[] | null | undefined) {
  if (!specs?.length) return ''
  return specs.map((s) => `${s.key}:${s.value}`).join(' / ')
}

export const ORDER_STATUS: Record<string, string> = {
  WAIT_PAY: '待付款',
  WAIT_DELIVER: '待发货',
  DELIVERED: '已发货',
  WAIT_RECEIVE: '待收货',
  COMPLETED: '已完成',
  CLOSED: '已关闭',
}

export function orderStatusLabel(status: string) {
  return ORDER_STATUS[status] || status
}

export function orderStatusTone(status: string): 'on' | 'warn' | 'off' | '' {
  if (status === 'COMPLETED') return 'on'
  if (status === 'WAIT_PAY' || status === 'WAIT_DELIVER' || status === 'DELIVERED' || status === 'WAIT_RECEIVE') {
    return 'warn'
  }
  return ''
}

export const PAYMENT_STATUS: Record<string, string> = {
  WAIT_PAY: '待支付',
  SUCCESS: '支付成功',
  CLOSED: '已关闭',
  REFUND_REQUIRED: '待原路退款',
  REFUNDED: '已退款',
}

export function paymentStatusLabel(status?: string | null) {
  if (!status) return ''
  return PAYMENT_STATUS[status] || status
}

export function placeholderPic(_seed: string | number = 'booth') {
  return '/images/products/fallback.svg'
}
