import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import CheckoutView from '@/views/CheckoutView.vue'
import * as tradeApi from '@/api/trade'
import * as memberApi from '@/api/member'

vi.mock('@/api/trade', () => ({
  confirmOrder: vi.fn(),
  submitOrder: vi.fn(),
  fetchCart: vi.fn().mockResolvedValue({ items: [], checkedCount: 0, checkedAmount: 0 }),
}))

vi.mock('@/api/member', () => ({
  fetchAddresses: vi.fn(),
  createAddress: vi.fn(),
}))

function createTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/checkout', name: 'checkout', component: CheckoutView },
      { path: '/orders/:orderSn', name: 'order-detail', component: { template: '<div />' } },
    ],
  })
}

describe('CheckoutView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    vi.mocked(memberApi.fetchAddresses).mockResolvedValue([
      {
        id: 11,
        receiverName: '张三',
        receiverPhone: '13800138000',
        province: '北京市',
        city: '北京市',
        region: '朝阳区',
        detailAddress: '建国路1号',
        postCode: null,
        isDefault: true,
      },
    ])
  })

  it('recalculates coupon & integration and submits both to submitOrder', async () => {
    vi.mocked(tradeApi.confirmOrder)
      .mockResolvedValueOnce({
        submitToken: 'tok-1',
        items: [
          {
            id: null,
            skuId: 101,
            productName: '无线耳机',
            pic: null,
            specs: [{ key: '颜色', value: '黑' }],
            price: 200,
            quantity: 1,
            realAmount: null,
          },
        ],
        coupons: [
          { memberCouponId: 88, couponId: 8, name: '满100减20', amount: 20, minPoint: 100, usable: true },
          { memberCouponId: 89, couponId: 9, name: '满500减80', amount: 80, minPoint: 500, usable: false },
        ],
        integration: 500,
        maxUseIntegration: 200,
        goodsAmount: 200,
        freightAmount: 0,
        couponAmount: 0,
        integrationAmount: 0,
        payAmount: 200,
        useIntegration: 0,
      })
      .mockResolvedValueOnce({
        submitToken: 'tok-2',
        items: [
          {
            id: null,
            skuId: 101,
            productName: '无线耳机',
            pic: null,
            specs: [{ key: '颜色', value: '黑' }],
            price: 200,
            quantity: 1,
            realAmount: null,
          },
        ],
        coupons: [
          { memberCouponId: 88, couponId: 8, name: '满100减20', amount: 20, minPoint: 100, usable: true },
          { memberCouponId: 89, couponId: 9, name: '满500减80', amount: 80, minPoint: 500, usable: false },
        ],
        integration: 500,
        maxUseIntegration: 200,
        goodsAmount: 200,
        freightAmount: 0,
        couponAmount: 20,
        integrationAmount: 0,
        payAmount: 180,
        useIntegration: 0,
      })
      .mockResolvedValueOnce({
        submitToken: 'tok-3',
        items: [
          {
            id: null,
            skuId: 101,
            productName: '无线耳机',
            pic: null,
            specs: [{ key: '颜色', value: '黑' }],
            price: 200,
            quantity: 1,
            realAmount: null,
          },
        ],
        coupons: [
          { memberCouponId: 88, couponId: 8, name: '满100减20', amount: 20, minPoint: 100, usable: true },
        ],
        integration: 500,
        maxUseIntegration: 200,
        goodsAmount: 200,
        freightAmount: 0,
        couponAmount: 20,
        integrationAmount: 2,
        payAmount: 178,
        useIntegration: 200,
      })
    vi.mocked(tradeApi.submitOrder).mockResolvedValue('202612160001')

    const router = createTestRouter()
    await router.push('/checkout?source=CART')
    await router.isReady()

    const wrapper = mount(CheckoutView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('满100减20')
    expect(wrapper.text()).toContain('未达门槛')

    const radios = wrapper.findAll('input[type="radio"]')
    const couponRadio = radios.find((r) => (r.element as HTMLInputElement).disabled === false && r.attributes('value') === undefined)
    expect(couponRadio).toBeDefined()
    // Select the first usable coupon radio (after address radio + "不使用优惠券" radio)
    const allRadios = wrapper.findAll('input[type="radio"]')
    await allRadios[2].setValue()
    await flushPromises()

    expect(tradeApi.confirmOrder).toHaveBeenLastCalledWith(
      expect.objectContaining({ memberCouponId: 88 }),
    )

    const allButtons = wrapper.findAll('button')
    const useAllBtn = allButtons.find((b) => b.text() === '全部使用')
    expect(useAllBtn).toBeDefined()
    await useAllBtn!.trigger('click')
    await flushPromises()

    expect(tradeApi.confirmOrder).toHaveBeenLastCalledWith(
      expect.objectContaining({ memberCouponId: 88, useIntegration: 200 }),
    )
    expect(wrapper.text()).toContain('178.00')

    const submitBtn = wrapper.findAll('button').find((b) => b.text().includes('提交订单'))
    await submitBtn!.trigger('click')
    await flushPromises()

    expect(tradeApi.submitOrder).toHaveBeenCalledWith(
      expect.objectContaining({
        addressId: 11,
        memberCouponId: 88,
        useIntegration: 200,
        submitToken: 'tok-3',
      }),
    )
  })
})
