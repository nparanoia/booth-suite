<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  fetchMyCoupons,
  fetchReceivableCoupons,
  receiveCoupon,
  type CouponItem,
  type MemberCoupon,
} from '@/api/promo'
import { money } from '@/utils/format'
import { useUserStore } from '@/stores/user'
import { useUiStore } from '@/stores/ui'

const COUPON_STATUS: Record<string, string> = {
  UNUSED: '未使用',
  USED: '已使用',
  EXPIRED: '已过期',
}

const activeTab = ref<'receivable' | 'mine'>('receivable')
const list = ref<CouponItem[]>([])
const myCoupons = ref<MemberCoupon[]>([])
const mineStatus = ref('')
const loading = ref(true)
const mineLoading = ref(false)
const busyId = ref<number | null>(null)
const user = useUserStore()
const ui = useUiStore()
const router = useRouter()

async function loadReceivable() {
  loading.value = true
  try {
    list.value = (await fetchReceivableCoupons()) || []
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '加载失败')
  } finally {
    loading.value = false
  }
}

async function loadMine() {
  if (!user.loggedIn) {
    myCoupons.value = []
    return
  }
  mineLoading.value = true
  try {
    myCoupons.value = (await fetchMyCoupons(mineStatus.value || undefined)) || []
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '我的优惠券加载失败')
  } finally {
    mineLoading.value = false
  }
}

function switchTab(tab: 'receivable' | 'mine') {
  if (tab === 'mine' && !user.loggedIn) {
    void router.push({ name: 'login', query: { redirect: '/coupons' } })
    return
  }
  activeTab.value = tab
  if (tab === 'mine') {
    void loadMine()
  }
}

async function claim(c: CouponItem) {
  if (!user.loggedIn) {
    void router.push({ name: 'login', query: { redirect: '/coupons' } })
    return
  }
  busyId.value = c.id
  try {
    await receiveCoupon(c.id)
    ui.toast('领取成功')
    await loadReceivable()
    if (user.loggedIn) {
      await loadMine()
    }
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '领取失败')
  } finally {
    busyId.value = null
  }
}

onMounted(async () => {
  await loadReceivable()
  if (user.loggedIn) {
    await loadMine()
  }
})
</script>

<template>
  <div class="container page">
    <h1>优惠券中心</h1>
    <p class="muted">可领取的满减券与已领取的卡券会在这里展示，结算时选用。</p>

    <div class="tabs" role="tablist">
      <button
        type="button"
        class="tab"
        :class="{ on: activeTab === 'receivable' }"
        @click="switchTab('receivable')"
      >
        领券中心
      </button>
      <button
        type="button"
        class="tab"
        :class="{ on: activeTab === 'mine' }"
        @click="switchTab('mine')"
      >
        我的优惠券{{ user.loggedIn ? `（${myCoupons.length}）` : '' }}
      </button>
    </div>

    <template v-if="activeTab === 'receivable'">
      <div v-if="loading" class="empty">加载中…</div>
      <div v-else-if="!list.length" class="empty">暂无可领优惠券</div>
      <div v-else class="list">
        <article v-for="c in list" :key="c.id" class="card item">
          <div class="amount">
            <span class="yen">¥</span>{{ money(c.amount) }}
          </div>
          <div class="meta">
            <h3>{{ c.name }}</h3>
            <p class="muted">满 {{ money(c.minPoint) }} 可用 · 剩余 {{ c.remainCount ?? '—' }}</p>
            <p v-if="c.note" class="muted">{{ c.note }}</p>
          </div>
          <button
            class="btn"
            type="button"
            :disabled="busyId === c.id || (c.remainCount !== null && c.remainCount <= 0)"
            @click="claim(c)"
          >
            {{ c.remainCount !== null && c.remainCount <= 0 ? '已领完' : '领取' }}
          </button>
        </article>
      </div>
    </template>

    <template v-else>
      <div class="status-bar">
        <button
          v-for="opt in [
            { value: '', label: '全部' },
            { value: 'UNUSED', label: '未使用' },
            { value: 'USED', label: '已使用' },
            { value: 'EXPIRED', label: '已过期' },
          ]"
          :key="opt.value"
          type="button"
          class="chip"
          :class="{ on: mineStatus === opt.value }"
          @click="mineStatus = opt.value; loadMine()"
        >
          {{ opt.label }}
        </button>
      </div>
      <div v-if="mineLoading" class="empty">加载中…</div>
      <div v-else-if="!myCoupons.length" class="empty">暂无符合条件的优惠券</div>
      <div v-else class="list">
        <article v-for="mc in myCoupons" :key="mc.id" class="card item" :class="{ mutedCard: mc.status !== 'UNUSED' }">
          <div class="amount">
            <span class="yen">¥</span>{{ money(mc.amount) }}
          </div>
          <div class="meta">
            <h3>{{ mc.name }}</h3>
            <p class="muted">满 {{ money(mc.minPoint) }} 可用</p>
            <p v-if="mc.useEndTime" class="muted">有效期至 {{ mc.useEndTime }}</p>
          </div>
          <span class="badge" :class="mc.status.toLowerCase()">
            {{ COUPON_STATUS[mc.status] || mc.status }}
          </span>
        </article>
      </div>
    </template>
  </div>
</template>

<style scoped>
.page { padding-top: 24px; max-width: 860px; }
h1 { margin: 0 0 6px; }
.tabs {
  display: flex;
  gap: 8px;
  margin-top: 14px;
}
.tab, .chip {
  border: 1px solid var(--line);
  background: #fff;
  border-radius: 999px;
  padding: 6px 14px;
  font-size: .9rem;
}
.tab.on, .chip.on {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.status-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 14px;
}
.list { display: grid; gap: 12px; margin-top: 16px; }
.item {
  display: grid;
  grid-template-columns: 120px 1fr auto;
  gap: 14px;
  align-items: center;
  padding: 16px;
}
.item.mutedCard { opacity: .65; }
.amount {
  font-size: 1.8rem;
  font-weight: 700;
  color: var(--brand);
  text-align: center;
}
.yen { font-size: .9rem; }
h3 { margin: 0 0 6px; font-size: 1rem; font-weight: 600; }
.badge {
  padding: 4px 10px;
  border-radius: 999px;
  font-size: .8rem;
  background: #f3f4f6;
}
.badge.unused { background: #ecfdf5; color: #047857; }
@media (max-width: 640px) {
  .item { grid-template-columns: 1fr; }
}
</style>
