<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import * as adminApi from '@/api/admin'
import PaginationBar from '@/components/PaginationBar.vue'
import type { OrderDetail, OrderSummary, PaymentRefundItem } from '@/types/api'
import { money, orderStatusLabel, paymentStatusLabel, specsText } from '@/utils/format'
import { useUiStore } from '@/stores/ui'

const PAGE_SIZE = 20

const route = useRoute()
const ui = useUiStore()
const list = ref<OrderSummary[]>([])
const total = ref(0)
const pageNum = ref(1)
const refundList = ref<PaymentRefundItem[]>([])
const status = ref('')
const orderSn = ref('')
const loading = ref(false)
const detail = ref<OrderDetail | null>(null)
const shipForm = ref({ deliveryCompany: 'Booth 快递', deliverySn: '' })
const busy = ref(false)

async function load(resetPage = false) {
  if (resetPage) pageNum.value = 1
  loading.value = true
  try {
    const [page, refunds] = await Promise.all([
      adminApi.adminOrders({
        pageNum: pageNum.value,
        pageSize: PAGE_SIZE,
        status: status.value || undefined,
        orderSn: orderSn.value.trim() || undefined,
      }),
      adminApi.adminRefundRequired(),
    ])
    list.value = page.list || []
    total.value = page.total || 0
    refundList.value = refunds || []
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '加载失败')
  } finally {
    loading.value = false
  }
}

function goPage(next: number) {
  pageNum.value = next
  void load(false)
}

async function openDetail(sn: string) {
  try {
    detail.value = await adminApi.adminOrderDetail(sn)
    shipForm.value.deliverySn = `QL${Date.now().toString().slice(-10)}`
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '详情失败')
  }
}

async function ship() {
  if (!detail.value) return
  busy.value = true
  try {
    await adminApi.adminShipOrder(
      detail.value.orderSn,
      shipForm.value.deliveryCompany,
      shipForm.value.deliverySn,
    )
    ui.toast('已发货')
    await openDetail(detail.value.orderSn)
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '发货失败')
  } finally {
    busy.value = false
  }
}

async function close() {
  if (!detail.value) return
  busy.value = true
  try {
    await adminApi.adminCloseOrder(detail.value.orderSn)
    ui.toast('已关闭')
    await openDetail(detail.value.orderSn)
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '关闭失败')
  } finally {
    busy.value = false
  }
}

async function refund(targetOrderSn: string) {
  if (!window.confirm(`确认对订单「${targetOrderSn}」执行关闭后到账原路退款？`)) {
    return
  }
  busy.value = true
  try {
    await adminApi.adminRefundOrder(targetOrderSn)
    ui.toast('已完成原路退款')
    if (detail.value?.orderSn === targetOrderSn) {
      await openDetail(targetOrderSn)
    }
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '退款失败')
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  if (route.query.sn) orderSn.value = String(route.query.sn)
  await load()
  if (route.query.sn) await openDetail(String(route.query.sn))
})

watch(() => route.query.sn, async (sn) => {
  if (sn) {
    orderSn.value = String(sn)
    await openDetail(String(sn))
  }
})
</script>

<template>
  <div>
    <h1 style="margin:0 0 16px;font-size:1.35rem">订单管理</h1>
    <div class="admin-toolbar">
      <input v-model="orderSn" placeholder="订单号" @keyup.enter="load(true)" />
      <select v-model="status">
        <option value="">全部状态</option>
        <option value="WAIT_PAY">待付款</option>
        <option value="WAIT_DELIVER">待发货</option>
        <option value="DELIVERED">已发货</option>
        <option value="COMPLETED">已完成</option>
        <option value="CLOSED">已关闭</option>
      </select>
      <button class="btn" type="button" @click="load(true)">查询</button>
      <span class="muted">共 {{ total }} 单</span>
    </div>

    <section v-if="refundList.length" class="admin-card" style="margin-bottom:14px">
      <h2 style="margin:0 0 10px;font-size:1rem">关闭后到账待退款（{{ refundList.length }}）</h2>
      <table class="admin-table">
        <thead>
          <tr><th>订单号</th><th>支付金额</th><th>渠道交易号</th><th>到账时间</th><th></th></tr>
        </thead>
        <tbody>
          <tr v-for="r in refundList" :key="r.id">
            <td>{{ r.orderSn }}</td>
            <td>¥{{ money(r.amount) }}</td>
            <td class="muted">{{ r.channelTradeNo || '—' }}</td>
            <td class="muted">{{ r.notifyTime || '—' }}</td>
            <td>
              <button class="btn" type="button" style="padding:4px 10px" :disabled="busy" @click="refund(r.orderSn)">
                原路退款
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </section>

    <div class="layout">
      <div class="admin-card" style="padding:0;overflow:auto">
        <table class="admin-table">
          <thead>
            <tr><th>订单号</th><th>状态</th><th>金额</th><th></th></tr>
          </thead>
          <tbody>
            <tr v-if="loading"><td colspan="4" class="muted">加载中…</td></tr>
            <tr v-for="o in list" :key="o.orderSn">
              <td>{{ o.orderSn }}</td>
              <td>{{ orderStatusLabel(o.status) }}</td>
              <td>¥{{ money(o.payAmount) }}</td>
              <td><button class="btn ghost" type="button" style="padding:4px 10px" @click="openDetail(o.orderSn)">详情</button></td>
            </tr>
          </tbody>
        </table>
      </div>

      <aside v-if="detail" class="admin-card">
        <h2 style="margin:0 0 8px;font-size:1.05rem">{{ detail.orderSn }}</h2>
        <p style="display:flex;gap:8px;flex-wrap:wrap">
          <span class="tag warn">{{ orderStatusLabel(detail.status) }}</span>
          <span v-if="detail.paymentStatus" class="tag">{{ paymentStatusLabel(detail.paymentStatus) }}</span>
        </p>
        <p class="muted">{{ detail.receiverName }} {{ detail.receiverPhone }}</p>
        <p class="muted">
          {{ detail.receiverProvince }}{{ detail.receiverCity }}{{ detail.receiverRegion }}{{ detail.receiverDetailAddress }}
        </p>
        <div v-for="(item, i) in detail.items" :key="i" style="padding:8px 0;border-bottom:1px solid var(--line)">
          <div>{{ item.productName }}</div>
          <div class="muted">{{ specsText(item.specs) }} × {{ item.quantity }} · ¥{{ money(item.price) }}</div>
        </div>
        <p style="margin-top:12px">应付 <strong class="price">¥{{ money(detail.payAmount) }}</strong></p>

        <div v-if="detail.status === 'WAIT_DELIVER'" class="ship">
          <input v-model="shipForm.deliveryCompany" placeholder="物流公司" />
          <input v-model="shipForm.deliverySn" placeholder="运单号" />
          <button class="btn" type="button" :disabled="busy" @click="ship">确认发货</button>
        </div>
        <button
          v-if="detail.status === 'WAIT_PAY'"
          class="btn ghost"
          type="button"
          style="margin-top:10px"
          :disabled="busy"
          @click="close"
        >
          关闭待付款订单
        </button>
        <button
          v-if="detail.paymentStatus === 'REFUND_REQUIRED'"
          class="btn"
          type="button"
          style="margin-top:10px"
          :disabled="busy"
          @click="refund(detail.orderSn)"
        >
          执行原路退款
        </button>
      </aside>
    </div>
    <PaginationBar :page-num="pageNum" :page-size="PAGE_SIZE" :total="total" @change="goPage" />
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  grid-template-columns: 1.2fr .8fr;
  gap: 14px;
  align-items: start;
}
.ship {
  display: grid;
  gap: 8px;
  margin-top: 12px;
}
.ship input {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 8px 10px;
}
@media (max-width: 900px) {
  .layout { grid-template-columns: 1fr; }
}
</style>
