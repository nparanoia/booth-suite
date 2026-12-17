import { getData, postData } from './http'

export interface CouponItem {
  id: number
  name: string
  amount: number
  minPoint: number
  remainCount: number | null
  perLimit: number | null
  note: string | null
}

export interface MemberCoupon {
  id: number
  couponId: number
  name: string
  amount: number
  minPoint: number
  status: 'UNUSED' | 'USED' | 'EXPIRED' | string
  useEndTime: string | null
}

export interface SeckillSku {
  id: number
  activityId?: number
  sessionId?: number
  skuId?: number
  productName?: string
  productPic?: string | null
  pic?: string | null
  seckillPrice?: number
  seckillStock?: number
  remainStock?: number
  perLimit?: number
  sort?: number
}

export interface SeckillSession {
  id: number
  name: string
  startTime: string
  endTime: string
  ongoing: boolean
  skus: SeckillSku[]
}

export interface SeckillResult {
  status: 'QUEUED' | 'SUCCESS' | 'FAILED' | string
  orderSn: string | null
  reason: string | null
}

export function fetchReceivableCoupons() {
  return getData<CouponItem[]>('/trade/open/coupons')
}

export function receiveCoupon(id: number) {
  return postData<number>(`/trade/app/coupons/${id}/receive`)
}

export function fetchMyCoupons(status?: string) {
  return getData<MemberCoupon[]>('/trade/app/coupons', status ? { status } : undefined)
}

export function fetchSeckillSessions() {
  return getData<SeckillSession[]>('/trade/open/seckill/sessions/current')
}

export function fetchSeckillPath(seckillSkuId: number) {
  return postData<string>(`/trade/app/seckill/${seckillSkuId}/path`)
}

export function submitSeckillOrder(
  seckillSkuId: number,
  payload: { path: string; quantity: number; addressId: number },
) {
  return postData<string>(`/trade/app/seckill/${seckillSkuId}/orders`, payload)
}

export function fetchSeckillResult(requestId: string) {
  return getData<SeckillResult>(`/trade/app/seckill/results/${requestId}`)
}
