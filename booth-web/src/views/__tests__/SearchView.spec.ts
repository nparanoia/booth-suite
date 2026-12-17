import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import SearchView from '@/views/SearchView.vue'
import * as catalogApi from '@/api/catalog'

vi.mock('@/api/catalog', () => ({
  searchProducts: vi.fn(),
  fetchProducts: vi.fn(),
}))

function createTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/search', name: 'search', component: SearchView },
      { path: '/product/:id', name: 'product', component: { template: '<div />' } },
    ],
  })
}

describe('SearchView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('uses ES searchProducts with highlights & facets and sorts properly', async () => {
    vi.mocked(catalogApi.searchProducts).mockResolvedValue({
      total: 1,
      pageNum: 1,
      pageSize: 20,
      list: [
        {
          id: 10,
          name: '降噪无线耳机',
          highlightName: '<em>降噪</em>无线耳机',
          subTitle: '长续航',
          pic: null,
          price: 299,
          sale: 42,
          brandName: '声阔',
          categoryName: '数码',
        },
      ],
      brands: [{ id: 3, name: '声阔', count: 1 }],
      categories: [{ id: 2, name: '数码', count: 1 }],
      attrs: [{ name: '颜色', values: [{ value: '玄黑', count: 1 }] }],
    })

    const router = createTestRouter()
    await router.push('/search?q=降噪')
    await router.isReady()

    const wrapper = mount(SearchView, { global: { plugins: [router] } })
    await flushPromises()

    expect(catalogApi.searchProducts).toHaveBeenCalledWith(
      expect.objectContaining({ keyword: '降噪', sort: 'DEFAULT', pageNum: 1, pageSize: 20 }),
    )
    expect(wrapper.html()).toContain('<em>降噪</em>无线耳机')
    expect(wrapper.text()).toContain('声阔 (1)')
    expect(wrapper.text()).toContain('玄黑 (1)')

    const saleBtn = wrapper.findAll('button').find((b) => b.text() === '销量')
    await saleBtn!.trigger('click')
    await flushPromises()

    expect(catalogApi.searchProducts).toHaveBeenLastCalledWith(
      expect.objectContaining({ sort: 'SALE' }),
    )
  })

  it('falls back to fetchProducts when ES search fails', async () => {
    vi.mocked(catalogApi.searchProducts).mockRejectedValue(new Error('search down'))
    vi.mocked(catalogApi.fetchProducts).mockResolvedValue({
      total: 1,
      pageNum: 1,
      pageSize: 20,
      list: [
        {
          id: 11,
          name: '有线耳机',
          subTitle: null,
          pic: null,
          price: 59,
          sale: 10,
          brandName: null,
          categoryName: null,
        },
      ],
    })

    const router = createTestRouter()
    await router.push('/search?q=耳机')
    await router.isReady()

    const wrapper = mount(SearchView, { global: { plugins: [router] } })
    await flushPromises()

    expect(catalogApi.fetchProducts).toHaveBeenCalledOnce()
    expect(wrapper.text()).toContain('已自动切换基础目录查询')
    expect(wrapper.text()).toContain('有线耳机')
  })
})
