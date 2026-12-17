<script setup lang="ts">
import { onMounted, ref } from 'vue'
import ProductCard from '@/components/ProductCard.vue'
import HomeCarousel from '@/components/HomeCarousel.vue'
import CategorySideNav from '@/components/CategorySideNav.vue'
import { fetchCategories, fetchProducts } from '@/api/catalog'
import { fetchReceivableCoupons, fetchSeckillSessions } from '@/api/promo'
import type { CategoryTree, ProductListItem } from '@/types/api'
import { useUiStore } from '@/stores/ui'
import { money } from '@/utils/format'

const ui = useUiStore()
const products = ref<ProductListItem[]>([])
const hot = ref<ProductListItem[]>([])
const categories = ref<CategoryTree[]>([])
const loading = ref(true)
const error = ref('')
const couponHint = ref('')
const seckillHint = ref('')

onMounted(async () => {
  try {
    const [cats, page, coupons, sessions] = await Promise.all([
      fetchCategories(),
      fetchProducts({ pageNum: 1, pageSize: 20 }),
      fetchReceivableCoupons().catch(() => []),
      fetchSeckillSessions().catch(() => []),
    ])
    categories.value = cats || []
    products.value = page.list || []
    hot.value = [...(page.list || [])].sort((a, b) => (b.sale || 0) - (a.sale || 0))
    if (coupons?.length) {
      const c = coupons[0]
      couponHint.value = `${c.name} · 满${money(c.minPoint)}减${money(c.amount)}`
    }
    const ongoing = sessions?.find((s) => s.ongoing) || sessions?.[0]
    if (ongoing) {
      seckillHint.value = `${ongoing.name} · ${ongoing.skus?.length || 0} 款在抢`
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
    ui.toast(error.value)
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <section class="hero-band">
    <div class="container-bleed hero-wrap">
      <div class="hero">
        <CategorySideNav :categories="categories" />
        <HomeCarousel
          :products="hot"
          :coupon-hint="couponHint"
          :seckill-hint="seckillHint"
        />
      </div>
      <div v-if="categories.length" class="mobile-cats">
        <RouterLink
          v-for="c in categories.slice(0, 8)"
          :key="c.id"
          class="m-cat"
          :to="{ name: 'category', query: { id: c.id } }"
        >
          {{ c.name }}
        </RouterLink>
        <RouterLink class="m-cat more" to="/category">全部分类</RouterLink>
      </div>
    </div>
  </section>

  <section class="container strip" aria-label="特色服务">
    <RouterLink class="strip-item" to="/seckill">
      <span class="strip-ico seckill">
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <polygon points="13 2 3 14 12 14 11 22 21 10 12 10 13 2" />
        </svg>
      </span>
      <div class="strip-copy">
        <strong>整点限时秒杀</strong>
        <span>{{ seckillHint || '库存预扣 · 限购防刷' }}</span>
      </div>
    </RouterLink>
    <RouterLink class="strip-item" to="/coupons">
      <span class="strip-ico coupon">
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M2 9a3 3 0 0 1 0 6v2a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-2a3 3 0 0 1 0-6V7a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2Z" />
          <path d="M13 5v2" /><path d="M13 17v2" /><path d="M13 11v2" />
        </svg>
      </span>
      <div class="strip-copy">
        <strong>领券自动满减</strong>
        <span>{{ couponHint || '随领随用 · 退单返还' }}</span>
      </div>
    </RouterLink>
    <RouterLink class="strip-item" to="/category">
      <span class="strip-ico catalog">
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <rect x="3" y="3" width="7" height="7" rx="1.5" />
          <rect x="14" y="3" width="7" height="7" rx="1.5" />
          <rect x="3" y="14" width="7" height="7" rx="1.5" />
          <rect x="14" y="14" width="7" height="7" rx="1.5" />
        </svg>
      </span>
      <div class="strip-copy">
        <strong>精选自营货架</strong>
        <span>多规格 SKU · 店主直发</span>
      </div>
    </RouterLink>
    <RouterLink class="strip-item" to="/support">
      <span class="strip-ico support">
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" />
        </svg>
      </span>
      <div class="strip-copy">
        <strong>AI 智能客服</strong>
        <span>政策溯源 · 确认卡改单</span>
      </div>
    </RouterLink>
  </section>

  <section class="container section">
    <div class="section-head">
      <div class="title-group">
        <h2>本店货架</h2>
        <span v-if="products.length" class="count-tag">精选自营 · 共 {{ products.length }} 款</span>
      </div>
      <RouterLink to="/search">查看全部 ›</RouterLink>
    </div>
    <div v-if="loading" class="grid">
      <div v-for="n in 4" :key="n" class="skeleton-card" aria-hidden="true">
        <div class="sk-pic" />
        <div class="sk-line wide" />
        <div class="sk-line" />
      </div>
    </div>
    <div v-else-if="error && !products.length" class="empty">{{ error }}</div>
    <div v-else-if="!products.length" class="empty">暂无上架商品</div>
    <div v-else class="grid">
      <ProductCard v-for="p in products" :key="p.id" :product="p" />
    </div>
  </section>
</template>

<style scoped>
.hero-band {
  width: 100%;
  padding: 12px 0 0;
  background:
    linear-gradient(180deg, #eceae7 0%, transparent 100%);
}
.hero-wrap {
  padding-top: 0;
}
.hero {
  display: flex;
  height: clamp(320px, 28vw, 356px);
  border-radius: 16px;
  overflow: hidden;
  background: #181615;
  border: 1px solid rgba(28, 25, 23, 0.08);
  box-shadow: 0 14px 36px rgba(28, 25, 23, 0.1);
}
.strip {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 12px;
  padding-top: 16px;
}
.strip-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--card);
  border: 1px solid rgba(28, 25, 23, 0.06);
  box-shadow: 0 2px 10px rgba(28, 25, 23, 0.03);
  transition: transform .18s ease, box-shadow .18s ease, border-color .18s ease;
}
.strip-item:hover {
  transform: translateY(-2px);
  border-color: rgba(232, 93, 4, 0.25);
  box-shadow: 0 8px 22px rgba(28, 25, 23, 0.07);
}
.strip-ico {
  width: 38px;
  height: 38px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
}
.strip-ico.seckill { background: #fff7ed; color: #ea580c; }
.strip-ico.coupon { background: #fef2f2; color: #e11d48; }
.strip-ico.catalog { background: #eff6ff; color: #2563eb; }
.strip-ico.support { background: #ecfdf5; color: #059669; }
.strip-copy {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.strip-copy strong { font-size: .9rem; font-weight: 600; color: var(--ink); }
.strip-copy span {
  font-size: .78rem;
  color: var(--muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.skeleton-card {
  background: var(--card);
  border-radius: var(--radius);
  padding-bottom: 14px;
  overflow: hidden;
  border: 1px solid rgba(28, 25, 23, 0.05);
}
.sk-pic {
  aspect-ratio: 1.18;
  background: linear-gradient(90deg, #f3f1ee 25%, #e8e5e0 50%, #f3f1ee 75%);
  background-size: 200% 100%;
  animation: shimmer 1.4s infinite linear;
}
.sk-line {
  height: 14px;
  width: 48%;
  margin: 10px 14px 0;
  border-radius: 6px;
  background: linear-gradient(90deg, #f3f1ee 25%, #e8e5e0 50%, #f3f1ee 75%);
  background-size: 200% 100%;
  animation: shimmer 1.4s infinite linear;
}
.sk-line.wide { width: 76%; height: 16px; margin-top: 14px; }
@keyframes shimmer {
  from { background-position: 200% 0; }
  to { background-position: -200% 0; }
}
.mobile-cats {
  display: none;
  margin-top: 12px;
  gap: 8px;
  overflow-x: auto;
  padding-bottom: 2px;
  scrollbar-width: thin;
}
.section {
  padding-top: 22px;
  padding-bottom: 8px;
}
.section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 14px;
}
.title-group {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.count-tag {
  font-size: .82rem;
  color: var(--muted);
}
.section-head h2 {
  margin: 0;
  font-size: 1.25rem;
  font-weight: 700;
}
.section-head a { color: var(--muted); font-size: .9rem; }
.section-head a:hover { color: var(--brand); }
.grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
}
@media (max-width: 1100px) {
  .grid { grid-template-columns: repeat(3, 1fr); }
  .strip { grid-template-columns: repeat(2, 1fr); }
}
@media (max-width: 900px) {
  .hero { height: auto; min-height: 280px; }
  .mobile-cats { display: flex; }
  .m-cat {
    flex: 0 0 auto;
    padding: 8px 12px;
    border-radius: 999px;
    background: #fff;
    box-shadow: var(--shadow);
    font-size: .82rem;
    max-width: 11em;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .m-cat.more { color: var(--brand); }
  .grid { grid-template-columns: repeat(3, 1fr); gap: 10px; }
}
@media (max-width: 560px) {
  .grid { grid-template-columns: repeat(2, 1fr); }
  .strip { grid-template-columns: 1fr 1fr; gap: 8px; }
  .strip-item { padding: 10px; gap: 8px; }
}
</style>
