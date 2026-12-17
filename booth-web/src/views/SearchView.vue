<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ProductCard from '@/components/ProductCard.vue'
import PaginationBar from '@/components/PaginationBar.vue'
import {
  fetchProducts,
  searchProducts,
  type SearchAttrBucket,
  type SearchBucket,
  type SearchSort,
} from '@/api/catalog'
import type { ProductListItem } from '@/types/api'
import { useUiStore } from '@/stores/ui'

const PAGE_SIZE = 20
const SORTS: { value: SearchSort; label: string }[] = [
  { value: 'DEFAULT', label: '综合' },
  { value: 'SALE', label: '销量' },
  { value: 'PRICE_ASC', label: '价格 ↑' },
  { value: 'PRICE_DESC', label: '价格 ↓' },
  { value: 'NEW', label: '新品' },
]

const route = useRoute()
const router = useRouter()
const ui = useUiStore()
const keyword = ref(String(route.query.q || ''))
const sort = ref<SearchSort>('DEFAULT')
const categoryId = ref<number | undefined>(undefined)
const brandId = ref<number | undefined>(undefined)
const priceMin = ref<string>('')
const priceMax = ref<string>('')
const selectedAttrs = ref<string[]>([])

const products = ref<ProductListItem[]>([])
const brands = ref<SearchBucket[]>([])
const categories = ref<SearchBucket[]>([])
const attrBuckets = ref<SearchAttrBucket[]>([])
const total = ref(0)
const pageNum = ref(1)
const loading = ref(false)
const fallbackMode = ref(false)

function parseOptionalNumber(v: unknown): number | undefined {
  if (v === undefined || v === null || v === '') return undefined
  const n = Number(v)
  return Number.isFinite(n) && n >= 0 ? n : undefined
}

function syncFromRoute() {
  keyword.value = String(route.query.q || '')
  const p = Number(route.query.page)
  pageNum.value = Number.isFinite(p) && p > 0 ? Math.floor(p) : 1
  const s = String(route.query.sort || 'DEFAULT').toUpperCase()
  sort.value = (SORTS.some((x) => x.value === s) ? s : 'DEFAULT') as SearchSort
  const cat = Number(route.query.categoryId)
  categoryId.value = Number.isFinite(cat) && cat > 0 ? cat : undefined
  const br = Number(route.query.brandId)
  brandId.value = Number.isFinite(br) && br > 0 ? br : undefined
  priceMin.value = route.query.priceMin ? String(route.query.priceMin) : ''
  priceMax.value = route.query.priceMax ? String(route.query.priceMax) : ''
  const rawAttrs = route.query.attrs
  if (Array.isArray(rawAttrs)) {
    selectedAttrs.value = rawAttrs.map(String).filter(Boolean)
  } else if (typeof rawAttrs === 'string' && rawAttrs) {
    selectedAttrs.value = [rawAttrs]
  } else {
    selectedAttrs.value = []
  }
}

async function load() {
  loading.value = true
  fallbackMode.value = false
  try {
    const res = await searchProducts({
      keyword: keyword.value.trim() || undefined,
      categoryId: categoryId.value,
      brandId: brandId.value,
      priceMin: parseOptionalNumber(priceMin.value),
      priceMax: parseOptionalNumber(priceMax.value),
      attrs: selectedAttrs.value.length ? selectedAttrs.value : undefined,
      sort: sort.value,
      pageNum: pageNum.value,
      pageSize: PAGE_SIZE,
    })
    products.value = (res.list || []).map((item) => ({
      id: item.id,
      name: item.name,
      highlightName: item.highlightName,
      subTitle: item.subTitle,
      pic: item.pic,
      price: item.price,
      sale: item.sale,
      brandName: item.brandName,
      categoryName: item.categoryName,
    }))
    brands.value = res.brands || []
    categories.value = res.categories || []
    attrBuckets.value = res.attrs || []
    total.value = res.total || 0
  } catch {
    fallbackMode.value = true
    try {
      const page = await fetchProducts({
        pageNum: pageNum.value,
        pageSize: PAGE_SIZE,
        keyword: keyword.value.trim() || undefined,
        categoryId: categoryId.value,
      })
      products.value = page.list || []
      total.value = page.total || 0
      brands.value = []
      categories.value = []
      attrBuckets.value = []
    } catch (e) {
      ui.toast(e instanceof Error ? e.message : '搜索失败')
    }
  } finally {
    loading.value = false
  }

  const maxPage = Math.max(1, Math.ceil(total.value / PAGE_SIZE) || 1)
  if (pageNum.value > maxPage) {
    goPage(maxPage)
  }
}

function replaceQuery(overrides?: {
  q?: string
  page?: number
  sort?: SearchSort
  categoryId?: number | undefined
  brandId?: number | undefined
  priceMin?: string
  priceMax?: string
  attrs?: string[]
}) {
  const q = overrides && 'q' in overrides ? overrides.q : keyword.value.trim()
  const nextPage = overrides && 'page' in overrides ? overrides.page! : pageNum.value
  const nextSort = overrides && 'sort' in overrides ? overrides.sort! : sort.value
  const nextCat = overrides && 'categoryId' in overrides ? overrides.categoryId : categoryId.value
  const nextBrand = overrides && 'brandId' in overrides ? overrides.brandId : brandId.value
  const nextMin = overrides && 'priceMin' in overrides ? overrides.priceMin! : priceMin.value.trim()
  const nextMax = overrides && 'priceMax' in overrides ? overrides.priceMax! : priceMax.value.trim()
  const nextAttrs = overrides && 'attrs' in overrides ? overrides.attrs! : selectedAttrs.value

  const query: Record<string, string | string[]> = {}
  if (q) query.q = q
  if (nextPage > 1) query.page = String(nextPage)
  if (nextSort && nextSort !== 'DEFAULT') query.sort = nextSort
  if (nextCat) query.categoryId = String(nextCat)
  if (nextBrand) query.brandId = String(nextBrand)
  if (nextMin) query.priceMin = nextMin
  if (nextMax) query.priceMax = nextMax
  if (nextAttrs.length) query.attrs = nextAttrs
  void router.replace({ name: 'search', query })
}

function submit() {
  replaceQuery({ q: keyword.value.trim(), page: 1 })
}

function selectSort(next: SearchSort) {
  replaceQuery({ sort: next, page: 1 })
}

function toggleCategory(id: number) {
  replaceQuery({ categoryId: categoryId.value === id ? undefined : id, page: 1 })
}

function toggleBrand(id: number) {
  replaceQuery({ brandId: brandId.value === id ? undefined : id, page: 1 })
}

function toggleAttr(attrName: string, val: string) {
  const pair = `${attrName}:${val}`
  const exists = selectedAttrs.value.includes(pair)
  const next = exists
    ? selectedAttrs.value.filter((x) => x !== pair)
    : [...selectedAttrs.value, pair]
  replaceQuery({ attrs: next, page: 1 })
}

function applyPrice() {
  replaceQuery({ priceMin: priceMin.value.trim(), priceMax: priceMax.value.trim(), page: 1 })
}

function resetFilters() {
  priceMin.value = ''
  priceMax.value = ''
  replaceQuery({
    sort: 'DEFAULT',
    categoryId: undefined,
    brandId: undefined,
    priceMin: '',
    priceMax: '',
    attrs: [],
    page: 1,
  })
}

function goPage(page: number) {
  pageNum.value = page
  replaceQuery({ page })
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

onMounted(() => {
  syncFromRoute()
  void load()
})

watch(
  () => route.query,
  () => {
    syncFromRoute()
    void load()
  },
)
</script>

<template>
  <div class="container page">
    <form class="bar" @submit.prevent="submit">
      <input v-model="keyword" type="search" placeholder="输入关键词搜索" />
      <button class="btn" type="submit">搜索</button>
    </form>

    <div class="filters card">
      <div class="sort-row">
        <div class="sorts">
          <button
            v-for="s in SORTS"
            :key="s.value"
            type="button"
            class="chip"
            :class="{ on: sort === s.value }"
            @click="selectSort(s.value)"
          >
            {{ s.label }}
          </button>
        </div>
        <div class="price-filter">
          <input v-model="priceMin" type="number" min="0" placeholder="最低价" aria-label="最低价" />
          <span>-</span>
          <input v-model="priceMax" type="number" min="0" placeholder="最高价" aria-label="最高价" />
          <button class="btn ghost" type="button" @click="applyPrice">筛选</button>
          <button class="btn ghost" type="button" @click="resetFilters">重置</button>
        </div>
      </div>

      <div v-if="categories.length" class="facet-row">
        <span class="facet-label">分类：</span>
        <button
          v-for="c in categories"
          :key="c.id"
          type="button"
          class="chip"
          :class="{ on: categoryId === c.id }"
          @click="toggleCategory(c.id)"
        >
          {{ c.name }} ({{ c.count }})
        </button>
      </div>

      <div v-if="brands.length" class="facet-row">
        <span class="facet-label">品牌：</span>
        <button
          v-for="b in brands"
          :key="b.id"
          type="button"
          class="chip"
          :class="{ on: brandId === b.id }"
          @click="toggleBrand(b.id)"
        >
          {{ b.name }} ({{ b.count }})
        </button>
      </div>

      <div v-for="attr in attrBuckets" :key="attr.name" class="facet-row">
        <span class="facet-label">{{ attr.name }}：</span>
        <button
          v-for="v in attr.values"
          :key="v.value"
          type="button"
          class="chip"
          :class="{ on: selectedAttrs.includes(`${attr.name}:${v.value}`) }"
          @click="toggleAttr(attr.name, v.value)"
        >
          {{ v.value }} ({{ v.count }})
        </button>
      </div>
    </div>

    <p v-if="fallbackMode" class="muted fallback-tip">
      当前搜索服务暂不可用，已自动切换基础目录查询。
    </p>
    <p class="muted">共 {{ total }} 件相关商品</p>
    <div v-if="loading" class="empty">搜索中…</div>
    <div v-else-if="!products.length" class="empty">没有找到商品</div>
    <template v-else>
      <div class="grid">
        <ProductCard v-for="p in products" :key="p.id" :product="p" dense />
      </div>
      <PaginationBar
        :page-num="pageNum"
        :page-size="PAGE_SIZE"
        :total="total"
        @change="goPage"
      />
    </template>
  </div>
</template>

<style scoped>
.page { padding-top: 18px; }
.bar {
  display: flex;
  gap: 10px;
  margin-bottom: 12px;
}
.bar input {
  flex: 1;
  border: 1px solid var(--line);
  border-radius: 999px;
  padding: 12px 16px;
}
.filters {
  padding: 12px 14px;
  margin-bottom: 12px;
  display: grid;
  gap: 10px;
}
.sort-row {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 10px;
  align-items: center;
}
.sorts, .facet-row, .price-filter {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.price-filter input {
  width: 92px;
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 6px 8px;
}
.facet-label {
  font-size: .84rem;
  color: var(--muted);
}
.chip {
  border: 1px solid var(--line);
  background: #fff;
  border-radius: 999px;
  padding: 5px 12px;
  font-size: .84rem;
}
.chip.on {
  border-color: var(--brand);
  background: #fff7ed;
  color: var(--brand);
  font-weight: 600;
}
.fallback-tip {
  background: #fff7ed;
  color: #c2410c;
  padding: 8px 12px;
  border-radius: 8px;
  font-size: .88rem;
}
.grid {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 12px;
  margin-top: 12px;
}
@media (max-width: 1200px) {
  .grid { grid-template-columns: repeat(4, 1fr); }
}
@media (max-width: 900px) {
  .grid { grid-template-columns: repeat(3, 1fr); gap: 10px; }
}
@media (max-width: 560px) {
  .grid { grid-template-columns: repeat(2, 1fr); }
}
</style>
