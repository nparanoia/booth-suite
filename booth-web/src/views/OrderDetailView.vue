<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import * as tradeApi from '@/api/trade'
import * as memberApi from '@/api/member'
import type { Address, OrderDetail, OrderItem } from '@/types/api'
import { money, orderStatusLabel, placeholderPic, specsText } from '@/utils/format'
import { useUiStore } from '@/stores/ui'

const route = useRoute()
const router = useRouter()
const ui = useUiStore()
const order = ref<OrderDetail | null>(null)
const addresses = ref<Address[]>([])
const busy = ref(false)
const editingReceiver = ref(false)
const receiverForm = ref({
  receiverName: '',
  receiverPhone: '',
  receiverProvince: '',
  receiverCity: '',
  receiverRegion: '',
  receiverDetailAddress: '',
})

const activeReturnItemId = ref<number | null>(null)
const returnForm = ref({
  reason: '7天无理由退货',
  description: '',
})

/** 进客服时带上单号；按状态给弱提示（改地址/取消/退货）。 */
const supportLink = computed(() => {
  const sn = order.value?.orderSn
  if (!sn) return '/support'
  const status = order.value?.status
  let intent = 'query'
  if (status === 'WAIT_PAY') intent = 'cancel'
  else if (status === 'WAIT_DELIVER') intent = 'address'
  else if (status === 'COMPLETED') intent = 'return'
  return { path: '/support', query: { orderSn: sn, intent } }
})

function fillReceiverForm(o: OrderDetail) {
  receiverForm.value = {
    receiverName: o.receiverName,
    receiverPhone: o.receiverPhone,
    receiverProvince: o.receiverProvince,
    receiverCity: o.receiverCity,
    receiverRegion: o.receiverRegion,
    receiverDetailAddress: o.receiverDetailAddress,
  }
}

async function load() {
  const data = await tradeApi.fetchOrder(String(route.params.orderSn))
  order.value = data
  fillReceiverForm(data)
}

async function openEditReceiver() {
  editingReceiver.value = !editingReceiver.value
  if (editingReceiver.value && !addresses.value.length) {
    addresses.value = await memberApi.fetchAddresses().catch(() => [])
  }
}

function pickSavedAddress(a: Address) {
  receiverForm.value = {
    receiverName: a.receiverName,
    receiverPhone: a.receiverPhone,
    receiverProvince: a.province,
    receiverCity: a.city,
    receiverRegion: a.region,
    receiverDetailAddress: a.detailAddress,
  }
}

async function submitReceiver() {
  if (!order.value || busy.value) return
  busy.value = true
  try {
    await tradeApi.updateOrderReceiver(order.value.orderSn, receiverForm.value)
    ui.toast('收货信息已更新')
    editingReceiver.value = false
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '修改收货信息失败')
  } finally {
    busy.value = false
  }
}

function toggleReturnForm(item: OrderItem) {
  if (!item.id) return
  if (activeReturnItemId.value === item.id) {
    activeReturnItemId.value = null
    return
  }
  activeReturnItemId.value = item.id
  returnForm.value = { reason: '7天无理由退货', description: '' }
}

async function submitReturn(itemId: number) {
  if (!order.value || busy.value) return
  if (!returnForm.value.reason.trim()) {
    ui.toast('请填写退货原因')
    return
  }
  busy.value = true
  try {
    await tradeApi.applyReturn(order.value.orderSn, {
      orderItemId: itemId,
      reason: returnForm.value.reason.trim(),
      description: returnForm.value.description.trim() || undefined,
    })
    ui.toast('售后申请已提交')
    activeReturnItemId.value = null
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '申请退货失败')
  } finally {
    busy.value = false
  }
}

async function hide() {
  if (!order.value || busy.value) return
  if (!window.confirm('确认隐藏这条订单记录？隐藏后可在后台查看。')) return
  busy.value = true
  try {
    await tradeApi.hideOrder(order.value.orderSn)
    ui.toast('已隐藏订单')
    void router.replace({ name: 'orders' })
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '操作失败')
  } finally {
    busy.value = false
  }
}

/**
 * 对齐 booth-swarm：先拿支付凭证，再进收银台/支付宝页；本接口不改订单状态。
 * mock://pay/{sn} → 站内收银台；HTML 表单 → 写页跳支付宝；http(s) → 外链。
 */
async function pay() {
  if (!order.value || busy.value) return
  busy.value = true
  try {
    const payUrl = await tradeApi.payOrder(order.value.orderSn)
    const sn = order.value.orderSn
    if (!payUrl) {
      ui.toast('未返回支付凭证')
      return
    }
    if (payUrl.startsWith('mock://pay/')) {
      await router.push({ name: 'order-pay', params: { orderSn: sn } })
      return
    }
    if (payUrl.includes('<form') || payUrl.includes('<FORM')) {
      const win = window.open('', '_blank')
      if (!win) {
        ui.toast('请允许弹窗以打开支付页')
        return
      }
      win.document.open()
      win.document.write(payUrl)
      win.document.close()
      return
    }
    if (/^https?:\/\//i.test(payUrl)) {
      window.location.href = payUrl
      return
    }
    ui.toast('无法识别的支付凭证')
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '发起支付失败')
  } finally {
    busy.value = false
  }
}

async function cancel() {
  if (!order.value || busy.value) return
  busy.value = true
  try {
    await tradeApi.cancelOrder(order.value.orderSn)
    ui.toast('订单已取消')
    if (window.history.length > 1) router.back()
    else void router.replace({ name: 'orders' })
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '取消失败')
  } finally {
    busy.value = false
  }
}

async function receive() {
  if (!order.value || busy.value) return
  busy.value = true
  try {
    await tradeApi.receiveOrder(order.value.orderSn)
    ui.toast('已确认收货')
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '操作失败')
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  try {
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '订单不存在')
    void router.replace({ name: 'orders' })
  }
})
</script>

<template>
  <div v-if="order" class="container page">
    <h1>订单详情</h1>
    <section class="card block">
      <div class="head">
        <p class="status">{{ orderStatusLabel(order.status) }}</p>
        <button
          v-if="order.status === 'WAIT_DELIVER'"
          class="btn ghost"
          type="button"
          @click="openEditReceiver"
        >
          {{ editingReceiver ? '取消改地址' : '修改收货地址' }}
        </button>
      </div>
      <p>订单号 {{ order.orderSn }}</p>
      <p class="muted">下单时间 {{ order.createTime }}</p>
      <p v-if="order.deliveryCompany || order.deliverySn" class="muted">
        物流：{{ order.deliveryCompany || '—' }} · 单号 {{ order.deliverySn || '—' }}
      </p>
      <p v-if="order.closeReason" class="muted">关闭原因：{{ order.closeReason }}</p>
      <p>
        {{ order.receiverName }} {{ order.receiverPhone }}<br />
        {{ order.receiverProvince }}{{ order.receiverCity }}{{ order.receiverRegion }}{{ order.receiverDetailAddress }}
      </p>

      <div v-if="editingReceiver && order.status === 'WAIT_DELIVER'" class="edit-box">
        <div v-if="addresses.length" class="saved-addrs">
          <span class="muted">快速填充已存地址：</span>
          <button
            v-for="a in addresses"
            :key="a.id"
            type="button"
            class="chip"
            @click="pickSavedAddress(a)"
          >
            {{ a.receiverName }} · {{ a.city }}{{ a.region }}
          </button>
        </div>
        <form class="recv-form" @submit.prevent="submitReceiver">
          <input v-model="receiverForm.receiverName" required placeholder="收货人" />
          <input v-model="receiverForm.receiverPhone" required placeholder="手机号" />
          <input v-model="receiverForm.receiverProvince" required placeholder="省" />
          <input v-model="receiverForm.receiverCity" required placeholder="市" />
          <input v-model="receiverForm.receiverRegion" required placeholder="区" />
          <input v-model="receiverForm.receiverDetailAddress" required placeholder="详细地址" />
          <button class="btn" type="submit" :disabled="busy">保存收货地址</button>
        </form>
      </div>
    </section>

    <section class="card block">
      <div v-for="(item, idx) in order.items" :key="idx" class="goods-wrap">
        <article class="goods">
          <img :src="item.pic || placeholderPic(item.skuId)" alt="" />
          <div>
            <h3>{{ item.productName }}</h3>
            <p class="muted">{{ specsText(item.specs) }} × {{ item.quantity }}</p>
            <p class="price">¥{{ money(item.price) }}</p>
          </div>
          <button
            v-if="order.status === 'COMPLETED' && item.id"
            class="btn ghost"
            type="button"
            @click="toggleReturnForm(item)"
          >
            {{ activeReturnItemId === item.id ? '收起' : '申请退货' }}
          </button>
        </article>
        <form
          v-if="order.status === 'COMPLETED' && item.id && activeReturnItemId === item.id"
          class="ret-form"
          @submit.prevent="submitReturn(item.id)"
        >
          <input v-model="returnForm.reason" required maxlength="64" placeholder="退货原因（如 7天无理由 / 商品破损）" />
          <input v-model="returnForm.description" maxlength="500" placeholder="问题描述（可选）" />
          <button class="btn" type="submit" :disabled="busy">提交退货申请</button>
        </form>
      </div>

      <div class="sum">
        <div><span>商品总额</span><span>¥{{ money(order.totalAmount) }}</span></div>
        <div><span>运费</span><span>¥{{ money(order.freightAmount) }}</span></div>
        <div v-if="Number(order.couponAmount) > 0">
          <span>优惠券抵扣</span><span class="ok">-¥{{ money(order.couponAmount) }}</span>
        </div>
        <div v-if="Number(order.integrationAmount) > 0">
          <span>积分抵扣</span><span class="ok">-¥{{ money(order.integrationAmount) }}</span>
        </div>
      </div>

      <div class="pay">应付 <span class="price lg">¥{{ money(order.payAmount) }}</span></div>
      <div class="actions">
        <button v-if="order.status === 'WAIT_PAY'" class="btn" type="button" :disabled="busy" @click="pay">去支付</button>
        <button v-if="order.status === 'WAIT_PAY'" class="btn ghost" type="button" :disabled="busy" @click="cancel">取消订单</button>
        <button v-if="order.status === 'DELIVERED' || order.status === 'WAIT_RECEIVE'" class="btn" type="button" :disabled="busy" @click="receive">确认收货</button>
        <RouterLink class="btn ghost" :to="supportLink">找客服</RouterLink>
        <button
          v-if="order.status === 'COMPLETED' || order.status === 'CLOSED'"
          class="btn ghost"
          type="button"
          :disabled="busy"
          @click="hide"
        >
          隐藏记录
        </button>
      </div>
    </section>
  </div>
</template>

<style scoped>
.page { padding-top: 24px; max-width: 860px; }
.block { padding: 18px; margin-bottom: 14px; }
.head { display: flex; justify-content: space-between; align-items: center; gap: 10px; }
.status { color: var(--brand); font-size: 1.2rem; font-weight: 700; margin: 0 0 8px; }
.edit-box {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--line);
}
.saved-addrs { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin-bottom: 10px; }
.chip {
  border: 1px solid var(--line);
  background: #fff;
  border-radius: 999px;
  padding: 4px 10px;
  font-size: .82rem;
}
.recv-form { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.recv-form input, .ret-form input {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 8px 10px;
}
.recv-form .btn { grid-column: 1 / -1; }
.goods-wrap { border-bottom: 1px solid var(--line); padding: 10px 0; }
.goods {
  display: grid;
  grid-template-columns: 72px 1fr auto;
  gap: 12px;
  align-items: center;
}
.goods img { width: 72px; height: 72px; object-fit: cover; border-radius: 8px; }
.goods h3 { margin: 0; font-size: .95rem; font-weight: 500; }
.ret-form {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}
.ret-form input { flex: 1; min-width: 180px; }
.sum { margin: 14px 0 8px; display: grid; gap: 6px; }
.sum div { display: flex; justify-content: space-between; font-size: .92rem; }
.ok { color: var(--ok); }
.pay { margin: 12px 0 16px; text-align: right; }
.actions { display: flex; gap: 10px; flex-wrap: wrap; }
@media (max-width: 640px) {
  .recv-form { grid-template-columns: 1fr; }
}
</style>
