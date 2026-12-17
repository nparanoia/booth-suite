import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import SeckillView from '@/views/SeckillView.vue'
import { useUserStore } from '@/stores/user'
import * as promoApi from '@/api/promo'
import * as memberApi from '@/api/member'

vi.mock('@/api/promo', () => ({
  fetchSeckillSessions: vi.fn(),
  fetchSeckillPath: vi.fn(),
  submitSeckillOrder: vi.fn(),
  fetchSeckillResult: vi.fn(),
}))

vi.mock('@/api/member', () => ({
  fetchAddresses: vi.fn(),
}))

function createTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/seckill', name: 'seckill', component: SeckillView },
      { path: '/login', name: 'login', component: { template: '<div />' } },
      { path: '/me', name: 'me', component: { template: '<div />' } },
      { path: '/orders', name: 'orders', component: { template: '<div />' } },
      { path: '/orders/:orderSn', name: 'order-detail', component: { template: '<div />' } },
    ],
  })
}

describe('SeckillView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    vi.useFakeTimers()
    vi.mocked(promoApi.fetchSeckillSessions).mockResolvedValue([
      {
        id: 1,
        name: '10点爆款场',
        startTime: '10:00:00',
        endTime: '23:59:59',
        ongoing: true,
        skus: [
          {
            id: 501,
            skuId: 1001,
            productName: '秒杀便携咖啡壶',
            seckillPrice: 49.9,
            seckillStock: 10,
            remainStock: 8,
            perLimit: 2,
          },
        ],
      },
    ])
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('shows login prompt for guests', async () => {
    const router = createTestRouter()
    await router.push('/seckill')
    await router.isReady()

    const wrapper = mount(SeckillView, { global: { plugins: [router] } })
    await flushPromises()

    expect(wrapper.text()).toContain('登录后抢购')
  })

  it('fetches path, submits seckill order, polls result to SUCCESS, and shows order link', async () => {
    const user = useUserStore()
    user.setToken('member-tok')

    vi.mocked(memberApi.fetchAddresses).mockResolvedValue([
      {
        id: 77,
        receiverName: '李四',
        receiverPhone: '13900139000',
        province: '上海市',
        city: '上海市',
        region: '浦东新区',
        detailAddress: '张江路88号',
        postCode: null,
        isDefault: true,
      },
    ])
    vi.mocked(promoApi.fetchSeckillPath).mockResolvedValue('sec-path-abc')
    vi.mocked(promoApi.submitSeckillOrder).mockResolvedValue('req-999')
    vi.mocked(promoApi.fetchSeckillResult)
      .mockResolvedValueOnce({ status: 'QUEUED', orderSn: null, reason: null })
      .mockResolvedValueOnce({ status: 'SUCCESS', orderSn: '202612169999', reason: null })

    const router = createTestRouter()
    await router.push('/seckill')
    await router.isReady()

    const wrapper = mount(SeckillView, { global: { plugins: [router] } })
    await flushPromises()

    const buyBtn = wrapper.findAll('button').find((b) => b.text() === '立即抢购')
    expect(buyBtn).toBeDefined()
    await buyBtn!.trigger('click')
    await flushPromises()

    expect(promoApi.fetchSeckillPath).toHaveBeenCalledWith(501)
    expect(promoApi.submitSeckillOrder).toHaveBeenCalledWith(501, {
      path: 'sec-path-abc',
      quantity: 1,
      addressId: 77,
    })
    expect(wrapper.text()).toContain('排队中')

    await vi.advanceTimersByTimeAsync(700)
    await flushPromises()

    expect(wrapper.text()).toContain('抢购成功！订单号：202612169999')
    expect(wrapper.find('a[href="/orders/202612169999"]').exists()).toBe(true)
  })
})
