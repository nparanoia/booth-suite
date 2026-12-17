<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  fetchSeckillPath,
  fetchSeckillResult,
  fetchSeckillSessions,
  submitSeckillOrder,
  type SeckillResult,
  type SeckillSession,
  type SeckillSku,
} from '@/api/promo'
import * as memberApi from '@/api/member'
import type { Address } from '@/types/api'
import { money, placeholderPic } from '@/utils/format'
import { useUserStore } from '@/stores/user'
import { useUiStore } from '@/stores/ui'

const MAX_POLLS = 25
const POLL_INTERVAL_MS = 600

const user = useUserStore()
const ui = useUiStore()
const sessions = ref<SeckillSession[]>([])
const addresses = ref<Address[]>([])
const selectedAddressId = ref<number | null>(null)
const loading = ref(true)
const buyingSkuId = ref<number | null>(null)
const qtyMap = reactive<Record<number, number>>({})
const statusBanner = ref<{
  status: string
  requestId: string
  productName: string
  orderSn?: string | null
  reason?: string | null
} | null>(null)

let pollTimer: number | undefined

function getQty(sku: SeckillSku): number {
  const limit = Math.max(1, sku.perLimit ?? 1)
  const raw = qtyMap[sku.id] ?? 1
  return Math.max(1, Math.min(limit, raw))
}

function setQty(sku: SeckillSku, next: number) {
  const limit = Math.max(1, sku.perLimit ?? 1)
  qtyMap[sku.id] = Math.max(1, Math.min(limit, next))
}

function stockLeft(sku: SeckillSku): number {
  return sku.remainStock ?? sku.seckillStock ?? 0
}

async function loadSessions() {
  sessions.value = (await fetchSeckillSessions()) || []
}

async function load() {
  loading.value = true
  try {
    await loadSessions()
    if (user.loggedIn) {
      const addrs = await memberApi.fetchAddresses().catch(() => [] as Address[])
      addresses.value = addrs
      if (!selectedAddressId.value) {
        selectedAddressId.value = addrs.find((a) => a.isDefault)?.id || addrs[0]?.id || null
      }
    }
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '秒杀加载失败')
  } finally {
    loading.value = false
  }
}

function clearPoll() {
  if (pollTimer !== undefined) {
    window.clearTimeout(pollTimer)
    pollTimer = undefined
  }
}

async function pollResult(requestId: string, productName: string, attempt = 0): Promise<void> {
  try {
    const res: SeckillResult = await fetchSeckillResult(requestId)
    if (res.status === 'SUCCESS') {
      statusBanner.value = {
        status: 'SUCCESS',
        requestId,
        productName,
        orderSn: res.orderSn,
      }
      buyingSkuId.value = null
      ui.toast('抢购成功')
      await loadSessions().catch(() => {})
      return
    }
    if (res.status === 'FAILED') {
      statusBanner.value = {
        status: 'FAILED',
        requestId,
        productName,
        reason: res.reason || '抢购失败',
      }
      buyingSkuId.value = null
      ui.toast(res.reason || '抢购失败')
      await loadSessions().catch(() => {})
      return
    }
    if (attempt + 1 >= MAX_POLLS) {
      statusBanner.value = {
        status: 'QUEUED',
        requestId,
        productName,
        reason: '排队处理时间较长，请稍后前往「我的订单」查看下单结果。',
      }
      buyingSkuId.value = null
      return
    }
    pollTimer = window.setTimeout(() => {
      void pollResult(requestId, productName, attempt + 1)
    }, POLL_INTERVAL_MS)
  } catch (e) {
    statusBanner.value = {
      status: 'FAILED',
      requestId,
      productName,
      reason: e instanceof Error ? e.message : '查询抢购结果失败',
    }
    buyingSkuId.value = null
  }
}

async function buy(sku: SeckillSku) {
  if (buyingSkuId.value !== null) return
  if (!selectedAddressId.value) {
    ui.toast('请先选择或新增收货地址')
    return
  }
  clearPoll()
  buyingSkuId.value = sku.id
  const productName = sku.productName || `秒杀商品 #${sku.id}`
  try {
    const path = await fetchSeckillPath(sku.id)
    const requestId = await submitSeckillOrder(sku.id, {
      path,
      quantity: getQty(sku),
      addressId: selectedAddressId.value,
    })
    statusBanner.value = {
      status: 'QUEUED',
      requestId,
      productName,
    }
    await pollResult(requestId, productName, 0)
  } catch (e) {
    const msg = e instanceof Error ? e.message : '抢购失败'
    statusBanner.value = {
      status: 'FAILED',
      requestId: '',
      productName,
      reason: msg,
    }
    ui.toast(msg)
    buyingSkuId.value = null
  }
}

onMounted(load)
onBeforeUnmount(clearPoll)
</script>

<template>
  <div class="container page">
    <h1>限时秒杀</h1>
    <p class="muted">展示当前场次，登录后选择收货地址即可提交抢购。</p>

    <section v-if="user.loggedIn" class="card addr-bar">
      <div class="addr-head">
        <strong>收货地址</strong>
        <RouterLink class="link" to="/me">去个人中心管理地址 ›</RouterLink>
      </div>
      <div v-if="!addresses.length" class="muted">
        暂无收货地址，请先前往 <RouterLink class="link" to="/me">个人中心</RouterLink> 新增。
      </div>
      <select v-else v-model="selectedAddressId" class="addr-select" aria-label="选择秒杀收货地址">
        <option v-for="a in addresses" :key="a.id" :value="a.id">
          {{ a.receiverName }} {{ a.receiverPhone }} · {{ a.province }}{{ a.city }}{{ a.region }}{{ a.detailAddress }}
          {{ a.isDefault ? '（默认）' : '' }}
        </option>
      </select>
    </section>

    <section
      v-if="statusBanner"
      class="card banner"
      :class="statusBanner.status.toLowerCase()"
      role="status"
    >
      <div>
        <strong>{{ statusBanner.productName }}</strong>
        <p v-if="statusBanner.status === 'QUEUED'" class="muted">
          {{ statusBanner.reason || `排队中，正在确认秒杀名额（请求号 ${statusBanner.requestId}）…` }}
        </p>
        <p v-else-if="statusBanner.status === 'SUCCESS'">
          抢购成功！订单号：{{ statusBanner.orderSn }}
        </p>
        <p v-else class="err-text">
          {{ statusBanner.reason || '抢购未成功' }}
        </p>
      </div>
      <RouterLink
        v-if="statusBanner.status === 'SUCCESS' && statusBanner.orderSn"
        class="btn"
        :to="`/orders/${statusBanner.orderSn}`"
      >
        查看订单并支付
      </RouterLink>
      <RouterLink
        v-else-if="statusBanner.status === 'QUEUED'"
        class="btn ghost"
        to="/orders"
      >
        我的订单
      </RouterLink>
    </section>

    <div v-if="loading" class="empty">加载中…</div>
    <div v-else-if="!sessions.length" class="empty">当前没有秒杀场次</div>
    <section v-for="s in sessions" :key="s.id" class="block">
      <div class="head">
        <h2>{{ s.name }}</h2>
        <span class="tag" :class="s.ongoing ? 'on' : 'warn'">
          {{ s.ongoing ? '进行中' : '未开始/已结束' }}
        </span>
        <span class="muted">{{ s.startTime }} - {{ s.endTime }}</span>
      </div>
      <div v-if="!s.skus?.length" class="muted">本场暂无商品</div>
      <div v-else class="grid">
        <article v-for="sku in s.skus" :key="sku.id" class="card item">
          <img :src="sku.productPic || sku.pic || placeholderPic(sku.id)" alt="" />
          <h3>{{ sku.productName || `秒杀商品 #${sku.id}` }}</h3>
          <p class="price">¥{{ money(sku.seckillPrice ?? 0) }}</p>
          <p class="muted">剩余 {{ sku.remainStock ?? sku.seckillStock ?? '—' }} · 限购 {{ sku.perLimit ?? '—' }}</p>

          <div v-if="user.loggedIn && s.ongoing && stockLeft(sku) > 0 && (sku.perLimit ?? 1) > 1" class="qty-row">
            <span class="muted">数量</span>
            <div class="stepper">
              <button type="button" @click="setQty(sku, getQty(sku) - 1)">−</button>
              <span>{{ getQty(sku) }}</span>
              <button type="button" @click="setQty(sku, getQty(sku) + 1)">+</button>
            </div>
          </div>

          <RouterLink
            v-if="!user.loggedIn"
            class="btn block"
            :to="{ name: 'login', query: { redirect: '/seckill' } }"
          >
            登录后抢购
          </RouterLink>
          <button
            v-else-if="!s.ongoing"
            class="btn block"
            type="button"
            disabled
          >
            未开抢 / 已结束
          </button>
          <button
            v-else-if="stockLeft(sku) <= 0"
            class="btn block"
            type="button"
            disabled
          >
            已售罄
          </button>
          <button
            v-else
            class="btn block"
            type="button"
            :disabled="buyingSkuId !== null"
            @click="buy(sku)"
          >
            {{ buyingSkuId === sku.id ? '抢购排队中…' : '立即抢购' }}
          </button>
        </article>
      </div>
    </section>
  </div>
</template>

<style scoped>
.page { padding-top: 24px; }
h1 { margin: 0 0 6px; }
.addr-bar {
  margin-top: 14px;
  padding: 14px 16px;
  display: grid;
  gap: 8px;
}
.addr-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
}
.link { color: var(--brand); font-size: .9rem; }
.addr-select {
  width: 100%;
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 9px 12px;
  background: #fff;
}
.banner {
  margin-top: 14px;
  padding: 14px 16px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  border-left: 4px solid var(--brand);
}
.banner.success { border-left-color: var(--ok); background: #f0fdf4; }
.banner.failed { border-left-color: var(--danger); background: #fef2f2; }
.banner p { margin: 4px 0 0; }
.err-text { color: var(--danger); }
.block { margin-top: 22px; }
.head {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: baseline;
  margin-bottom: 12px;
}
.head h2 { margin: 0; font-size: 1.15rem; }
.tag {
  display: inline-flex;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: .78rem;
  background: #f3f4f6;
}
.tag.on { background: #ecfdf5; color: #047857; }
.tag.warn { background: #fff7ed; color: #c2410c; }
.grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 14px;
}
.item { padding: 12px; display: flex; flex-direction: column; }
.item img {
  width: 100%;
  aspect-ratio: 1;
  object-fit: cover;
  border-radius: 10px;
  background: #fafafa;
}
h3 {
  margin: 10px 0 6px;
  font-size: .95rem;
  font-weight: 500;
  min-height: 2.6em;
}
.qty-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin: 8px 0 10px;
}
.stepper {
  display: inline-flex;
  border: 1px solid var(--line);
  border-radius: 8px;
  overflow: hidden;
}
.stepper button, .stepper span {
  width: 28px; height: 28px; border: 0; background: #fff;
  display: grid; place-items: center;
}
@media (max-width: 900px) {
  .grid { grid-template-columns: repeat(2, 1fr); }
}
</style>
