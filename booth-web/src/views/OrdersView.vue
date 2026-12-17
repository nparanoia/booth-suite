<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import PaginationBar from '@/components/PaginationBar.vue'
import { fetchOrders } from '@/api/trade'
import type { OrderSummary } from '@/types/api'
import { money, orderStatusLabel } from '@/utils/format'
import { useUiStore } from '@/stores/ui'

const PAGE_SIZE = 10
const STATUS_TABS = [
  { value: '', label: '全部' },
  { value: 'WAIT_PAY', label: '待付款' },
  { value: 'WAIT_DELIVER', label: '待发货' },
  { value: 'DELIVERED', label: '已发货' },
  { value: 'COMPLETED', label: '已完成' },
  { value: 'CLOSED', label: '已关闭' },
]

const route = useRoute()
const router = useRouter()
const ui = useUiStore()
const list = ref<OrderSummary[]>([])
const total = ref(0)
const status = ref('')
const pageNum = ref(1)
const loading = ref(true)

function syncFromRoute() {
  status.value = String(route.query.status || '')
  const p = Number(route.query.page)
  pageNum.value = Number.isFinite(p) && p > 0 ? Math.floor(p) : 1
}

async function load() {
  loading.value = true
  try {
    const page = await fetchOrders({
      pageNum: pageNum.value,
      pageSize: PAGE_SIZE,
      status: status.value || undefined,
    })
    list.value = page.list || []
    total.value = page.total || 0
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '加载订单失败')
  } finally {
    loading.value = false
  }
}

function updateQuery(next: { status?: string; page?: number }) {
  const s = next.status !== undefined ? next.status : status.value
  const p = next.page !== undefined ? next.page : pageNum.value
  const query: Record<string, string> = {}
  if (s) query.status = s
  if (p > 1) query.page = String(p)
  void router.replace({ name: 'orders', query })
}

function selectStatus(nextStatus: string) {
  updateQuery({ status: nextStatus, page: 1 })
}

function goPage(nextPage: number) {
  updateQuery({ page: nextPage })
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

onMounted(() => {
  syncFromRoute()
  void load()
})

watch(
  () => [route.query.status, route.query.page] as const,
  () => {
    syncFromRoute()
    void load()
  },
)
</script>

<template>
  <div class="container page">
    <h1>我的订单</h1>
    <div class="tabs" role="tablist">
      <button
        v-for="tab in STATUS_TABS"
        :key="tab.value"
        type="button"
        class="tab"
        :class="{ on: status === tab.value }"
        @click="selectStatus(tab.value)"
      >
        {{ tab.label }}
      </button>
    </div>

    <div v-if="loading" class="empty">加载中…</div>
    <div v-else-if="!list.length" class="empty">还没有符合条件的订单</div>
    <template v-else>
      <RouterLink
        v-for="o in list"
        :key="o.orderSn"
        class="row card"
        :to="`/orders/${o.orderSn}`"
      >
        <div>
          <strong>{{ o.orderSn }}</strong>
          <p class="muted">{{ o.createTime }}</p>
        </div>
        <div class="right">
          <span class="status">{{ orderStatusLabel(o.status) }}</span>
          <span class="price">¥{{ money(o.payAmount) }}</span>
        </div>
      </RouterLink>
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
.page { padding-top: 24px; max-width: 860px; }
h1 { margin: 0 0 12px; }
.tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 16px;
}
.tab {
  border: 1px solid var(--line);
  background: #fff;
  border-radius: 999px;
  padding: 6px 14px;
  font-size: .88rem;
}
.tab.on {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.row {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 18px;
  margin-bottom: 10px;
}
.right { text-align: right; display: grid; gap: 6px; }
.status { color: var(--brand); font-size: .9rem; }
</style>
