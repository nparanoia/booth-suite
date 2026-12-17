<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import * as adminApi from '@/api/admin'
import { money, orderStatusLabel, orderStatusTone } from '@/utils/format'
import { useUiStore } from '@/stores/ui'
import type { OrderStats, OrderSummary } from '@/types/api'

const ui = useUiStore()
const loading = ref(true)
const productTotal = ref(0)
const onShelfTotal = ref(0)
const memberTotal = ref(0)
const pendingReturnCount = ref(0)
const refundRequiredCount = ref(0)
const orders = ref<OrderSummary[]>([])
const orderStats = ref<OrderStats | null>(null)

const orderTotal = computed(() => orderStats.value?.totalCount ?? 0)
const waitDeliver = computed(() => orderStats.value?.statusCounts?.WAIT_DELIVER ?? 0)
const waitPay = computed(() => orderStats.value?.statusCounts?.WAIT_PAY ?? 0)
const paidAmount7d = computed(() => orderStats.value?.paidAmount ?? 0)

const statusBars = computed(() => {
  const keys = ['WAIT_PAY', 'WAIT_DELIVER', 'DELIVERED', 'COMPLETED', 'CLOSED'] as const
  const counts = keys.map((k) => orderStats.value?.statusCounts?.[k] ?? 0)
  const max = Math.max(1, ...counts)
  return keys.map((k, i) => ({
    key: k,
    label: orderStatusLabel(k),
    value: counts[i],
    height: `${Math.round((counts[i] / max) * 100)}%`,
  }))
})

const amountBars = computed(() => {
  const daily = orderStats.value?.daily || []
  const max = Math.max(1, ...daily.map((d) => Number(d.paidAmount || 0)))
  return daily.map((d) => ({
    label: d.date.slice(5),
    value: Number(d.paidAmount || 0),
    height: `${Math.round((Number(d.paidAmount || 0) / max) * 100)}%`,
  }))
})

onMounted(async () => {
  try {
    const [stats, pAll, pOn, m, o, r, refunds] = await Promise.all([
      adminApi.adminOrderStats(7),
      adminApi.adminProducts({ pageNum: 1, pageSize: 1 }),
      adminApi.adminProducts({ pageNum: 1, pageSize: 1, publishStatus: 'ON_SHELF' }),
      adminApi.adminMembers({ pageNum: 1, pageSize: 1 }),
      adminApi.adminOrders({ pageNum: 1, pageSize: 8 }),
      adminApi.adminReturns('PENDING'),
      adminApi.adminRefundRequired(),
    ])
    orderStats.value = stats
    productTotal.value = pAll.total || 0
    onShelfTotal.value = pOn.total || 0
    memberTotal.value = m.total || 0
    orders.value = o.list || []
    pendingReturnCount.value = (r || []).length
    refundRequiredCount.value = (refunds || []).length
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '仪表盘加载失败')
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div>
    <h1 style="margin:0 0 16px;font-size:1.35rem">今日店况</h1>
    <div v-if="loading" class="empty">加载中…</div>
    <template v-else>
      <div class="stat-grid">
        <div class="stat"><div class="n">{{ productTotal }}</div><div class="l">商品总数 · 上架 {{ onShelfTotal }}</div></div>
        <div class="stat"><div class="n">{{ orderTotal }}</div><div class="l">订单总数 · 待发货 {{ waitDeliver }}</div></div>
        <div class="stat"><div class="n">¥{{ money(paidAmount7d) }}</div><div class="l">近 7 日已支付 · 待付款 {{ waitPay }}</div></div>
        <div class="stat">
          <div class="n">{{ pendingReturnCount }}</div>
          <div class="l">
            待处理售后
            <RouterLink v-if="refundRequiredCount > 0" to="/admin/orders" class="tag warn" style="margin-left:6px">
              待退款 {{ refundRequiredCount }}
            </RouterLink>
          </div>
        </div>
      </div>

      <p class="muted" style="margin:-6px 0 14px;font-size:.86rem">本店会员总数：{{ memberTotal }} 位</p>

      <div class="chart-wrap">
        <section class="admin-card">
          <h2 style="margin:0 0 8px;font-size:1rem">近 7 日已支付成交额</h2>
          <div class="bars">
            <div v-for="b in amountBars" :key="b.label" class="bar-col">
              <span class="bar-val">{{ b.value > 0 ? `¥${Math.round(b.value)}` : '0' }}</span>
              <div class="bar" :style="{ height: b.height }" :title="`¥${money(b.value)}`" />
              <span>{{ b.label }}</span>
            </div>
          </div>
        </section>
        <section class="admin-card">
          <h2 style="margin:0 0 8px;font-size:1rem">全店订单状态分布</h2>
          <div class="bars">
            <div v-for="b in statusBars" :key="b.key" class="bar-col">
              <span class="bar-val">{{ b.value }}</span>
              <div class="bar" :style="{ height: b.height }" :title="String(b.value)" />
              <span>{{ b.label }}</span>
            </div>
          </div>
        </section>
      </div>

      <section class="admin-card" style="margin-top:14px">
        <h2 style="margin:0 0 12px;font-size:1rem">最近订单</h2>
        <table class="admin-table">
          <thead>
            <tr><th>订单号</th><th>状态</th><th>金额</th><th>时间</th></tr>
          </thead>
          <tbody>
            <tr v-for="o in orders" :key="o.orderSn">
              <td>
                <RouterLink :to="`/admin/orders?sn=${o.orderSn}`" style="color:var(--brand)">{{ o.orderSn }}</RouterLink>
              </td>
              <td><span class="tag" :class="orderStatusTone(o.status)">{{ orderStatusLabel(o.status) }}</span></td>
              <td>¥{{ money(o.payAmount) }}</td>
              <td class="muted">{{ o.createTime }}</td>
            </tr>
            <tr v-if="!orders.length"><td colspan="4" class="muted">暂无订单</td></tr>
          </tbody>
        </table>
      </section>
    </template>
  </div>
</template>
