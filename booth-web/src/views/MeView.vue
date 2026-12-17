<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useCartStore } from '@/stores/cart'
import { useUiStore } from '@/stores/ui'
import { BRAND } from '@/config/brand'
import * as memberApi from '@/api/member'
import * as tradeApi from '@/api/trade'
import type { Address, ReturnApplyItem } from '@/types/api'
import { money } from '@/utils/format'

const RETURN_STATUS: Record<string, string> = {
  PENDING: '待处理',
  RETURNING: '退货中',
  COMPLETED: '已完成',
  REJECTED: '已拒绝',
}

const user = useUserStore()
const cart = useCartStore()
const ui = useUiStore()
const router = useRouter()
const brand = BRAND

const activeTab = ref<'addresses' | 'profile' | 'returns'>('addresses')
const addresses = ref<Address[]>([])
const returns = ref<ReturnApplyItem[]>([])
const busy = ref(false)
const showAddrForm = ref(false)
const editingAddrId = ref<number | null>(null)

const addrForm = ref({
  receiverName: '',
  receiverPhone: '',
  province: '北京市',
  city: '北京市',
  region: '朝阳区',
  detailAddress: '',
  postCode: '',
  isDefault: false,
})

const profileForm = ref({
  nickname: '',
  gender: 'UNKNOWN' as 'UNKNOWN' | 'MALE' | 'FEMALE',
  birthday: '',
})

function syncProfileForm() {
  if (!user.profile) return
  profileForm.value.nickname = user.profile.nickname || ''
  profileForm.value.gender = (user.profile.gender as 'UNKNOWN' | 'MALE' | 'FEMALE') || 'UNKNOWN'
  profileForm.value.birthday = user.profile.birthday || ''
}

async function loadAddresses() {
  if (!user.loggedIn) return
  addresses.value = (await memberApi.fetchAddresses()) || []
}

async function loadReturns() {
  if (!user.loggedIn) return
  returns.value = (await tradeApi.fetchMyReturns()) || []
}

function openCreateAddr() {
  editingAddrId.value = null
  addrForm.value = {
    receiverName: '',
    receiverPhone: '',
    province: '北京市',
    city: '北京市',
    region: '朝阳区',
    detailAddress: '',
    postCode: '',
    isDefault: !addresses.value.length,
  }
  showAddrForm.value = true
}

function openEditAddr(a: Address) {
  editingAddrId.value = a.id
  addrForm.value = {
    receiverName: a.receiverName,
    receiverPhone: a.receiverPhone,
    province: a.province,
    city: a.city,
    region: a.region,
    detailAddress: a.detailAddress,
    postCode: a.postCode || '',
    isDefault: Boolean(a.isDefault),
  }
  showAddrForm.value = true
}

async function saveAddress() {
  busy.value = true
  try {
    const payload = {
      ...addrForm.value,
      postCode: addrForm.value.postCode.trim() || undefined,
    }
    if (editingAddrId.value !== null) {
      await memberApi.updateAddress(editingAddrId.value, payload)
      ui.toast('地址已更新')
    } else {
      await memberApi.createAddress(payload)
      ui.toast('地址已新增')
    }
    showAddrForm.value = false
    editingAddrId.value = null
    await loadAddresses()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '保存地址失败')
  } finally {
    busy.value = false
  }
}

async function setDefault(id: number) {
  busy.value = true
  try {
    await memberApi.setDefaultAddress(id)
    ui.toast('已设为默认地址')
    await loadAddresses()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '设置失败')
  } finally {
    busy.value = false
  }
}

async function deleteAddress(id: number) {
  if (!window.confirm('确认删除这条收货地址？')) return
  busy.value = true
  try {
    await memberApi.removeAddress(id)
    ui.toast('已删除')
    await loadAddresses()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '删除失败')
  } finally {
    busy.value = false
  }
}

async function saveProfile() {
  busy.value = true
  try {
    await memberApi.updateMe({
      nickname: profileForm.value.nickname.trim() || undefined,
      gender: profileForm.value.gender,
      birthday: profileForm.value.birthday || null,
    })
    await user.refreshProfile()
    syncProfileForm()
    ui.toast('资料已更新')
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '资料更新失败')
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  if (!user.loggedIn) return
  await user.refreshProfile()
  syncProfileForm()
  await Promise.all([loadAddresses().catch(() => {}), loadReturns().catch(() => {})])
})

async function logout() {
  await user.logout()
  cart.cart = null
  ui.toast('已退出')
  void router.push('/')
}
</script>

<template>
  <div class="container page">
    <section class="hero card">
      <template v-if="user.loggedIn && user.profile">
        <div class="avatar">{{ (user.displayName || '青').slice(0, 1) }}</div>
        <div>
          <h1>{{ user.displayName }}</h1>
          <p class="muted">{{ user.profile.phone }} · 积分 {{ user.profile.integration }}</p>
        </div>
      </template>
      <template v-else>
        <div>
          <h1>欢迎来到 {{ brand }}</h1>
          <p class="muted">个人自营小店 · 登录后同步购物车与订单</p>
          <RouterLink class="btn" to="/login">去登录</RouterLink>
        </div>
      </template>
    </section>

    <section class="grid">
      <RouterLink class="tile card" to="/orders">我的订单</RouterLink>
      <RouterLink class="tile card" to="/cart">购物车</RouterLink>
      <RouterLink class="tile card" to="/coupons">优惠券</RouterLink>
      <RouterLink class="tile card" to="/seckill">限时秒杀</RouterLink>
      <RouterLink class="tile card" to="/support">店内客服</RouterLink>
      <button v-if="user.loggedIn" class="tile card" type="button" @click="logout">退出登录</button>
    </section>

    <section v-if="user.loggedIn" class="card manage">
      <div class="tabs" role="tablist">
        <button
          type="button"
          class="tab"
          :class="{ on: activeTab === 'addresses' }"
          @click="activeTab = 'addresses'"
        >
          收货地址（{{ addresses.length }}）
        </button>
        <button
          type="button"
          class="tab"
          :class="{ on: activeTab === 'profile' }"
          @click="activeTab = 'profile'"
        >
          个人资料
        </button>
        <button
          type="button"
          class="tab"
          :class="{ on: activeTab === 'returns' }"
          @click="activeTab = 'returns'; loadReturns()"
        >
          我的售后（{{ returns.length }}）
        </button>
      </div>

      <div v-if="activeTab === 'addresses'" class="panel">
        <div class="panel-head">
          <h2>收货地址管理</h2>
          <button class="btn" type="button" @click="showAddrForm ? (showAddrForm = false) : openCreateAddr()">
            {{ showAddrForm ? '收起表单' : '新增地址' }}
          </button>
        </div>
        <form v-if="showAddrForm" class="addr-form" @submit.prevent="saveAddress">
          <input v-model="addrForm.receiverName" required placeholder="收货人" />
          <input v-model="addrForm.receiverPhone" required placeholder="手机号" />
          <input v-model="addrForm.province" required placeholder="省" />
          <input v-model="addrForm.city" required placeholder="市" />
          <input v-model="addrForm.region" required placeholder="区" />
          <input v-model="addrForm.detailAddress" required placeholder="详细地址" />
          <input v-model="addrForm.postCode" placeholder="邮编（可选）" />
          <label class="check">
            <input v-model="addrForm.isDefault" type="checkbox" /> 设为默认地址
          </label>
          <button class="btn" type="submit" :disabled="busy">
            {{ editingAddrId !== null ? '保存修改' : '保存地址' }}
          </button>
        </form>
        <div v-if="!addresses.length" class="muted">暂无收货地址</div>
        <div v-else class="addr-list">
          <article v-for="a in addresses" :key="a.id" class="addr-item">
            <div>
              <strong>{{ a.receiverName }} {{ a.receiverPhone }}</strong>
              <span v-if="a.isDefault" class="default-tag">默认</span>
              <p class="muted">{{ a.province }}{{ a.city }}{{ a.region }}{{ a.detailAddress }}</p>
            </div>
            <div class="addr-ops">
              <button v-if="!a.isDefault" class="btn ghost" type="button" :disabled="busy" @click="setDefault(a.id)">
                设为默认
              </button>
              <button class="btn ghost" type="button" :disabled="busy" @click="openEditAddr(a)">编辑</button>
              <button class="btn ghost" type="button" :disabled="busy" @click="deleteAddress(a.id)">删除</button>
            </div>
          </article>
        </div>
      </div>

      <form v-else-if="activeTab === 'profile'" class="panel profile-form" @submit.prevent="saveProfile">
        <h2>个人资料</h2>
        <label>
          <span class="muted">昵称</span>
          <input v-model="profileForm.nickname" maxlength="64" placeholder="昵称" />
        </label>
        <label>
          <span class="muted">性别</span>
          <select v-model="profileForm.gender">
            <option value="UNKNOWN">保密</option>
            <option value="MALE">男</option>
            <option value="FEMALE">女</option>
          </select>
        </label>
        <label>
          <span class="muted">生日</span>
          <input v-model="profileForm.birthday" type="date" />
        </label>
        <button class="btn" type="submit" :disabled="busy">保存资料</button>
      </form>

      <div v-else class="panel">
        <h2>售后记录</h2>
        <div v-if="!returns.length" class="muted">暂无售后记录</div>
        <div v-else class="ret-list">
          <article v-for="r in returns" :key="r.id" class="ret-item">
            <div class="ret-top">
              <RouterLink class="link" :to="`/orders/${r.orderSn}`">订单 {{ r.orderSn }}</RouterLink>
              <span class="ret-badge">{{ RETURN_STATUS[r.status] || r.status }}</span>
            </div>
            <p>原因：{{ r.reason }} · 退款金额 <strong class="price">¥{{ money(r.returnAmount) }}</strong></p>
            <p v-if="r.description" class="muted">说明：{{ r.description }}</p>
            <p v-if="r.handleNote" class="muted">商家备注：{{ r.handleNote }}</p>
            <p class="muted">{{ r.createTime }}</p>
          </article>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.page { padding-top: 24px; }
.hero {
  padding: 24px;
  display: flex;
  gap: 16px;
  align-items: center;
  margin-bottom: 16px;
  background: linear-gradient(120deg, #fff7f0, #fff 50%);
}
.avatar {
  width: 64px;
  height: 64px;
  border-radius: 50%;
  background: var(--brand);
  color: #fff;
  display: grid;
  place-items: center;
  font-size: 1.4rem;
  font-weight: 700;
}
h1 { margin: 0 0 6px; font-size: 1.4rem; }
h2 { margin: 0 0 12px; font-size: 1.05rem; }
.grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 12px;
}
.tile {
  padding: 22px 18px;
  text-align: left;
  border: 0;
  font-size: 1rem;
  font-weight: 500;
}
.tile:hover { color: var(--brand); }
.manage { margin-top: 18px; padding: 18px; }
.tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--line);
}
.tab {
  border: 1px solid var(--line);
  background: #fff;
  border-radius: 999px;
  padding: 6px 14px;
}
.tab.on {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.panel { padding-top: 14px; }
.panel-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.addr-form, .profile-form {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin-bottom: 14px;
}
.profile-form { max-width: 480px; grid-template-columns: 1fr; }
.profile-form label { display: grid; gap: 4px; }
.addr-form input, .profile-form input, .profile-form select {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 9px 12px;
}
.check { display: flex; align-items: center; gap: 6px; }
.addr-form .btn { grid-column: 1 / -1; }
.addr-list, .ret-list { display: grid; gap: 10px; }
.addr-item, .ret-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 0;
  border-bottom: 1px solid var(--line);
}
.ret-item { display: block; }
.ret-top { display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px; }
.link { color: var(--brand); font-weight: 600; }
.default-tag, .ret-badge {
  display: inline-block;
  margin-left: 8px;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: .78rem;
  background: #ecfdf5;
  color: #047857;
}
.addr-ops { display: flex; gap: 8px; flex-wrap: wrap; }
@media (max-width: 700px) {
  .grid { grid-template-columns: 1fr 1fr; }
  .addr-form { grid-template-columns: 1fr; }
}
</style>
