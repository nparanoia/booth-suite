import { describe, it, expect } from 'vitest'
import {
  money,
  orderStatusLabel,
  orderStatusTone,
  paymentStatusLabel,
  specsText,
} from '@/utils/format'

describe('format utils', () => {
  it('formats money to 2 decimal places', () => {
    expect(money(12.5)).toBe('12.50')
    expect(money('99')).toBe('99.00')
    expect(money(null)).toBe('0.00')
  })

  it('formats sku specs cleanly', () => {
    expect(specsText([{ key: '颜色', value: '琥珀' }, { key: '容量', value: '500ml' }])).toBe(
      '颜色:琥珀 / 容量:500ml',
    )
    expect(specsText([])).toBe('')
    expect(specsText(null)).toBe('')
  })

  it('maps order and payment statuses', () => {
    expect(orderStatusLabel('WAIT_PAY')).toBe('待付款')
    expect(orderStatusLabel('COMPLETED')).toBe('已完成')
    expect(orderStatusLabel('CUSTOM')).toBe('CUSTOM')
    expect(orderStatusTone('COMPLETED')).toBe('on')
    expect(orderStatusTone('WAIT_DELIVER')).toBe('warn')
    expect(orderStatusTone('CLOSED')).toBe('')
    expect(paymentStatusLabel('REFUND_REQUIRED')).toBe('待原路退款')
    expect(paymentStatusLabel(null)).toBe('')
  })
})
