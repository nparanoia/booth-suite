<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import * as tradeApi from '@/api/trade'
import * as memberApi from '@/api/member'
import type { Address, OrderConfirm } from '@/types/api'
import { money, placeholderPic, specsText } from '@/utils/format'
import { useUiStore } from '@/stores/ui'
import { useCartStore } from '@/stores/cart'

const route = useRoute()
const router = useRouter()
const ui = useUiStore()
const cart = useCartStore()

const confirm = ref<OrderConfirm | null>(null)
const addresses = ref<Address[]>([])
const addressId = ref<number | null>(null)
const selectedMemberCouponId = ref<number | null>(null)
const useIntegration = ref<number>(0)
const note = ref('')
const busy = ref(false)
const recalculating = ref(false)
const showAddrForm = ref(false)
const form = ref({
  receiverName: '',
  receiverPhone: '',
  province: '北京市',
  city: '北京市',
  region: '朝阳区',
  detailAddress: '',
  isDefault: true,
})

const source = (String(route.query.source || 'CART').toUpperCase() === 'DIRECT' ? 'DIRECT' : 'CART') as 'CART' | 'DIRECT'

function directItems() {
  if (source !== 'DIRECT') return undefined
  const skuId = Number(route.query.skuId)
  const quantity = Number(route.query.quantity || 1)
  return [{ skuId, quantity }]
}

function normalizedIntegration() {
  const max = confirm.value?.maxUseIntegration ?? 0
  const n = Math.floor(Number(useIntegration.value || 0))
  if (!Number.isFinite(n) || n <= 0) return 0
  return Math.min(n, max)
}

async function recalculate() {
  recalculating.value = true
  try {
    const reqIntegration = normalizedIntegration()
    const c = await tradeApi.confirmOrder({
      source,
      items: directItems(),
      memberCouponId: selectedMemberCouponId.value ?? undefined,
      useIntegration: reqIntegration > 0 ? reqIntegration : undefined,
    })
    confirm.value = c
    useIntegration.value = c.useIntegration ?? reqIntegration
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '优惠核算失败')
  } finally {
    recalculating.value = false
  }
}

async function load() {
  const reqIntegration = normalizedIntegration()
  const [c, a] = await Promise.all([
    tradeApi.confirmOrder({
      source,
      items: directItems(),
      memberCouponId: selectedMemberCouponId.value ?? undefined,
      useIntegration: reqIntegration > 0 ? reqIntegration : undefined,
    }),
    memberApi.fetchAddresses(),
  ])
  confirm.value = c
  useIntegration.value = c.useIntegration ?? 0
  addresses.value = a
  addressId.value = a.find((x) => x.isDefault)?.id || a[0]?.id || null
  if (!a.length) showAddrForm.value = true
}

function onCouponChange() {
  void recalculate()
}

function applyAllIntegration() {
  if (!confirm.value) return
  useIntegration.value = confirm.value.maxUseIntegration
  void recalculate()
}

function clearIntegration() {
  useIntegration.value = 0
  void recalculate()
}

async function saveAddress() {
  busy.value = true
  try {
    const id = await memberApi.createAddress(form.value)
    addresses.value = await memberApi.fetchAddresses()
    addressId.value = id
    showAddrForm.value = false
    ui.toast('地址已保存')
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '保存失败')
  } finally {
    busy.value = false
  }
}

async function submit() {
  if (!confirm.value || !addressId.value) {
    ui.toast('请选择收货地址')
    return
  }
  busy.value = true
  try {
    const reqIntegration = normalizedIntegration()
    const orderSn = await tradeApi.submitOrder({
      source,
      items: directItems(),
      addressId: addressId.value,
      memberCouponId: selectedMemberCouponId.value ?? undefined,
      useIntegration: reqIntegration > 0 ? reqIntegration : undefined,
      note: note.value || undefined,
      submitToken: confirm.value.submitToken,
    })
    await cart.refresh()
    ui.toast('下单成功')
    router.replace({ name: 'order-detail', params: { orderSn } })
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '提交失败')
    try { await load() } catch { /* ignore */ }
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  try {
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '确认订单失败')
  }
})
</script>

<template>
  <div class="container page">
    <h1>确认订单</h1>
    <section class="card block">
      <div class="head">
        <h2>收货地址</h2>
        <button type="button" class="link" @click="showAddrForm = !showAddrForm">
          {{ showAddrForm ? '收起' : '新增地址' }}
        </button>
      </div>
      <div v-if="showAddrForm" class="addr-form">
        <input v-model="form.receiverName" placeholder="收货人" />
        <input v-model="form.receiverPhone" placeholder="手机号" />
        <input v-model="form.province" placeholder="省" />
        <input v-model="form.city" placeholder="市" />
        <input v-model="form.region" placeholder="区" />
        <input v-model="form.detailAddress" placeholder="详细地址" />
        <button class="btn" type="button" :disabled="busy" @click="saveAddress">保存地址</button>
      </div>
      <div v-else-if="!addresses.length" class="muted">还没有地址，请先新增。</div>
      <label v-for="a in addresses" :key="a.id" class="addr">
        <input v-model="addressId" type="radio" :value="a.id" />
        <div>
          <strong>{{ a.receiverName }} {{ a.receiverPhone }}</strong>
          <p class="muted">{{ a.province }}{{ a.city }}{{ a.region }}{{ a.detailAddress }}</p>
        </div>
      </label>
    </section>

    <section v-if="confirm" class="card block">
      <h2>商品清单</h2>
      <article v-for="(item, idx) in confirm.items" :key="idx" class="goods">
        <img :src="item.pic || placeholderPic(item.skuId)" alt="" />
        <div>
          <h3>{{ item.productName }}</h3>
          <p class="muted">{{ specsText(item.specs) }} × {{ item.quantity }}</p>
          <p class="price">¥{{ money(item.price) }}</p>
        </div>
      </article>
      <textarea v-model="note" rows="2" placeholder="订单备注（可选）" />
    </section>

    <section v-if="confirm" class="card block">
      <h2>优惠与积分</h2>
      <div class="promo-group">
        <h3>优惠券</h3>
        <label class="coupon-opt">
          <input
            v-model="selectedMemberCouponId"
            type="radio"
            :value="null"
            :disabled="recalculating"
            @change="onCouponChange"
          />
          <span>不使用优惠券</span>
        </label>
        <label
          v-for="c in confirm.coupons"
          :key="c.memberCouponId"
          class="coupon-opt"
          :class="{ disabled: !c.usable }"
        >
          <input
            v-model="selectedMemberCouponId"
            type="radio"
            :value="c.memberCouponId"
            :disabled="!c.usable || recalculating"
            @change="onCouponChange"
          />
          <span>
            <strong>{{ c.name }}</strong>
            <span class="muted"> · 减 ¥{{ money(c.amount) }}（满 ¥{{ money(c.minPoint) }} 可用）</span>
          </span>
          <span v-if="!c.usable" class="muted">未达门槛</span>
        </label>
      </div>

      <div class="promo-group">
        <h3>积分抵扣</h3>
        <p class="muted">
          当前可用积分 {{ confirm.integration }}，本单最多可使用 {{ confirm.maxUseIntegration }} 积分
        </p>
        <div class="points-row">
          <input
            v-model.number="useIntegration"
            type="number"
            min="0"
            :max="confirm.maxUseIntegration"
            :disabled="recalculating || confirm.maxUseIntegration <= 0"
            aria-label="使用积分"
          />
          <button
            class="btn ghost"
            type="button"
            :disabled="recalculating || confirm.maxUseIntegration <= 0"
            @click="recalculate"
          >
            应用积分
          </button>
          <button
            class="btn ghost"
            type="button"
            :disabled="recalculating || confirm.maxUseIntegration <= 0"
            @click="applyAllIntegration"
          >
            全部使用
          </button>
          <button
            v-if="useIntegration > 0"
            class="btn ghost"
            type="button"
            :disabled="recalculating"
            @click="clearIntegration"
          >
            清空
          </button>
        </div>
      </div>

      <div class="sum">
        <div><span>商品金额</span><span>¥{{ money(confirm.goodsAmount) }}</span></div>
        <div><span>运费</span><span>¥{{ money(confirm.freightAmount) }}</span></div>
        <div v-if="Number(confirm.couponAmount) > 0">
          <span>优惠券抵扣</span><span class="ok">-¥{{ money(confirm.couponAmount) }}</span>
        </div>
        <div v-if="Number(confirm.integrationAmount) > 0">
          <span>积分抵扣</span><span class="ok">-¥{{ money(confirm.integrationAmount) }}</span>
        </div>
        <div class="pay"><span>应付</span><span class="price lg">¥{{ money(confirm.payAmount) }}</span></div>
      </div>
      <button class="btn lg block" type="button" :disabled="busy || recalculating" @click="submit">
        {{ recalculating ? '正在核算优惠…' : '提交订单' }}
      </button>
    </section>
  </div>
</template>

<style scoped>
.page { padding-top: 24px; max-width: 860px; }
.block { padding: 18px; margin-bottom: 16px; }
.head { display: flex; justify-content: space-between; align-items: center; }
h1 { margin: 0 0 16px; }
h2 { margin: 0 0 12px; font-size: 1.05rem; }
h3 { margin: 0 0 8px; font-size: .95rem; }
.link { border: 0; background: none; color: var(--brand); }
.addr {
  display: flex;
  gap: 10px;
  padding: 12px 0;
  border-bottom: 1px solid var(--line);
}
.addr-form {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin-bottom: 12px;
}
.addr-form input, textarea {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 10px 12px;
  width: 100%;
}
.addr-form .btn { grid-column: 1 / -1; }
.goods {
  display: grid;
  grid-template-columns: 72px 1fr;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid var(--line);
}
.goods img {
  width: 72px; height: 72px; object-fit: cover; border-radius: 8px;
}
.goods h3 { margin: 0; font-size: .95rem; font-weight: 500; }
textarea { margin-top: 12px; }
.promo-group { padding: 10px 0; border-bottom: 1px solid var(--line); }
.coupon-opt {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 0;
}
.coupon-opt.disabled { opacity: .55; }
.points-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  align-items: center;
  margin-top: 8px;
}
.points-row input {
  width: 140px;
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 8px 10px;
}
.sum { margin: 16px 0; display: grid; gap: 8px; }
.sum div { display: flex; justify-content: space-between; }
.ok { color: var(--ok); }
.pay { align-items: baseline; }
@media (max-width: 640px) {
  .addr-form { grid-template-columns: 1fr; }
}
</style>
