<script setup lang="ts">
import { onMounted, ref } from 'vue'
import * as adminApi from '@/api/admin'
import PaginationBar from '@/components/PaginationBar.vue'
import type {
  AdminCouponItem,
  SeckillActivityItem,
  SeckillReconcileResult,
  SeckillSessionAdminItem,
  SeckillSkuAdminItem,
} from '@/types/api'
import { money } from '@/utils/format'
import { useAdminStore } from '@/stores/admin'
import { useUiStore } from '@/stores/ui'

const PAGE_SIZE = 15

const admin = useAdminStore()
const ui = useUiStore()
const activeTab = ref<'coupons' | 'seckill'>('coupons')
const busy = ref(false)

const coupons = ref<AdminCouponItem[]>([])
const couponTotal = ref(0)
const couponPage = ref(1)
const couponStatus = ref('')
const couponKeyword = ref('')
const couponForm = ref({
  name: '',
  amount: 20,
  minPoint: 100,
  useType: 0,
  totalCount: 100,
  perLimit: 1,
  receiveStartTime: '',
  receiveEndTime: '',
  useStartTime: '',
  useEndTime: '',
  note: '',
})

const activities = ref<SeckillActivityItem[]>([])
const activityTotal = ref(0)
const activityPage = ref(1)
const actForm = ref({ title: '', startDate: '', endDate: '' })

const sessions = ref<SeckillSessionAdminItem[]>([])
const sessForm = ref({ name: '', startTime: '10:00:00', endTime: '12:00:00', status: true })

const skus = ref<SeckillSkuAdminItem[]>([])
const skuActivityFilter = ref<number | undefined>(undefined)
const skuForm = ref({
  activityId: 0,
  sessionId: 0,
  skuId: 0,
  seckillPrice: 19.9,
  seckillStock: 50,
  perLimit: 1,
  sort: 0,
})
const reconcileResult = ref<{ skuId: number; result: SeckillReconcileResult } | null>(null)

function toLocalDateTimeStr(val: string): string {
  if (!val) return ''
  const normalized = val.trim().replace('T', ' ')
  return normalized.length === 16 ? `${normalized}:00` : normalized
}

function pad2(n: number): string {
  return String(n).padStart(2, '0')
}

function initDefaultDates() {
  const now = new Date()
  const plus7 = new Date(now.getTime() + 7 * 86400_000)
  const fmtD = (d: Date) => `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`
  const fmtDt = (d: Date) => `${fmtD(d)}T${pad2(d.getHours())}:${pad2(d.getMinutes())}`
  if (!couponForm.value.receiveStartTime) {
    couponForm.value.receiveStartTime = fmtDt(now)
    couponForm.value.receiveEndTime = fmtDt(plus7)
    couponForm.value.useStartTime = fmtDt(now)
    couponForm.value.useEndTime = fmtDt(plus7)
  }
  if (!actForm.value.startDate) {
    actForm.value.startDate = fmtD(now)
    actForm.value.endDate = fmtD(plus7)
  }
}

async function loadCoupons(resetPage = false) {
  if (resetPage) couponPage.value = 1
  try {
    const page = await adminApi.adminCoupons({
      pageNum: couponPage.value,
      pageSize: PAGE_SIZE,
      keyword: couponKeyword.value.trim() || undefined,
      status: couponStatus.value || undefined,
    })
    coupons.value = page.list || []
    couponTotal.value = page.total || 0
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '优惠券加载失败')
  }
}

async function createCoupon() {
  busy.value = true
  try {
    await adminApi.adminCreateCoupon({
      name: couponForm.value.name.trim(),
      amount: Number(couponForm.value.amount),
      minPoint: Number(couponForm.value.minPoint),
      useType: Number(couponForm.value.useType),
      totalCount: Number(couponForm.value.totalCount),
      perLimit: Number(couponForm.value.perLimit),
      receiveStartTime: toLocalDateTimeStr(couponForm.value.receiveStartTime),
      receiveEndTime: toLocalDateTimeStr(couponForm.value.receiveEndTime),
      useStartTime: toLocalDateTimeStr(couponForm.value.useStartTime),
      useEndTime: toLocalDateTimeStr(couponForm.value.useEndTime),
      note: couponForm.value.note.trim() || null,
    })
    couponForm.value.name = ''
    ui.toast('优惠券草稿已创建')
    await loadCoupons(true)
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '创建优惠券失败')
  } finally {
    busy.value = false
  }
}

async function couponAction(kind: 'publish' | 'offline' | 'delete', id: number) {
  if (kind === 'delete' && !window.confirm('确认删除此优惠券草稿？')) return
  busy.value = true
  try {
    if (kind === 'publish') await adminApi.adminPublishCoupon(id)
    if (kind === 'offline') await adminApi.adminOfflineCoupon(id)
    if (kind === 'delete') await adminApi.adminDeleteCoupon(id)
    ui.toast('操作成功')
    await loadCoupons()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '操作失败')
  } finally {
    busy.value = false
  }
}

async function loadSeckill() {
  try {
    const [actPage, sessList, skuList] = await Promise.all([
      adminApi.adminSeckillActivities({ pageNum: activityPage.value, pageSize: 10 }),
      adminApi.adminSeckillSessions(),
      adminApi.adminSeckillSkus(skuActivityFilter.value),
    ])
    activities.value = actPage.list || []
    activityTotal.value = actPage.total || 0
    sessions.value = sessList || []
    skus.value = skuList || []
    if (!skuForm.value.activityId && activities.value[0]) {
      skuForm.value.activityId = activities.value[0].id
    }
    if (!skuForm.value.sessionId && sessions.value[0]) {
      skuForm.value.sessionId = sessions.value[0].id
    }
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '秒杀配置加载失败')
  }
}

async function createActivity() {
  busy.value = true
  try {
    await adminApi.adminCreateSeckillActivity({
      title: actForm.value.title.trim(),
      startDate: actForm.value.startDate,
      endDate: actForm.value.endDate,
    })
    actForm.value.title = ''
    ui.toast('秒杀活动已创建')
    await loadSeckill()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '创建活动失败')
  } finally {
    busy.value = false
  }
}

async function activityAction(kind: 'publish' | 'offline' | 'delete', id: number) {
  if (kind === 'delete' && !window.confirm('确认删除草稿活动？')) return
  busy.value = true
  try {
    if (kind === 'publish') await adminApi.adminPublishSeckillActivity(id)
    if (kind === 'offline') await adminApi.adminOfflineSeckillActivity(id)
    if (kind === 'delete') await adminApi.adminDeleteSeckillActivity(id)
    ui.toast('活动状态已更新')
    await loadSeckill()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '操作失败')
  } finally {
    busy.value = false
  }
}

async function createSession() {
  busy.value = true
  try {
    await adminApi.adminCreateSeckillSession({
      name: sessForm.value.name.trim(),
      startTime: sessForm.value.startTime,
      endTime: sessForm.value.endTime,
      status: sessForm.value.status,
    })
    sessForm.value.name = ''
    ui.toast('场次已新增')
    await loadSeckill()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '创建场次失败')
  } finally {
    busy.value = false
  }
}

async function deleteSession(id: number) {
  if (!window.confirm('确认删除该秒杀场次？')) return
  busy.value = true
  try {
    await adminApi.adminDeleteSeckillSession(id)
    ui.toast('场次已删除')
    await loadSeckill()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '删除场次失败')
  } finally {
    busy.value = false
  }
}

async function createSeckillSku() {
  busy.value = true
  try {
    await adminApi.adminCreateSeckillSku({
      activityId: Number(skuForm.value.activityId),
      sessionId: Number(skuForm.value.sessionId),
      skuId: Number(skuForm.value.skuId),
      seckillPrice: Number(skuForm.value.seckillPrice),
      seckillStock: Number(skuForm.value.seckillStock),
      perLimit: Number(skuForm.value.perLimit),
      sort: Number(skuForm.value.sort || 0),
    })
    ui.toast('秒杀商品已绑定')
    await loadSeckill()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '绑定秒杀商品失败')
  } finally {
    busy.value = false
  }
}

async function deleteSeckillSku(id: number) {
  if (!window.confirm('确认移除此秒杀商品？（仅草稿活动可删）')) return
  busy.value = true
  try {
    await adminApi.adminDeleteSeckillSku(id)
    ui.toast('已移除')
    await loadSeckill()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '移除失败')
  } finally {
    busy.value = false
  }
}

async function runReconcile(id: number, repair: boolean) {
  if (repair && !window.confirm(`确认对秒杀 SKU #${id} 执行对账并按 DB 剩余库存自动修复 Redis？`)) {
    return
  }
  busy.value = true
  try {
    const res = await adminApi.adminReconcileSeckillSku(id, repair)
    reconcileResult.value = { skuId: id, result: res }
    ui.toast(res.matched ? '对账一致' : repair ? '对账并修复完成' : '发现账实差异')
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '对账失败')
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  initDefaultDates()
  await Promise.all([loadCoupons(false), loadSeckill()])
})
</script>

<template>
  <div>
    <h1 style="margin:0 0 16px;font-size:1.35rem">营销与秒杀</h1>
    <div class="admin-tabs" role="tablist">
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeTab === 'coupons' }"
        @click="activeTab = 'coupons'"
      >
        优惠券管理（{{ couponTotal }}）
      </button>
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeTab === 'seckill' }"
        @click="activeTab = 'seckill'"
      >
        秒杀活动与对账
      </button>
    </div>

    <template v-if="activeTab === 'coupons'">
      <section v-if="admin.can('trade:coupon:edit')" class="admin-card" style="margin-bottom:14px">
        <h2 style="margin:0 0 10px;font-size:1rem">新增优惠券</h2>
        <form class="form-grid" @submit.prevent="createCoupon">
          <input v-model="couponForm.name" required placeholder="券名称" />
          <input v-model.number="couponForm.amount" required type="number" min="0.01" step="0.01" placeholder="面额（元）" />
          <input v-model.number="couponForm.minPoint" required type="number" min="0" step="0.01" placeholder="使用门槛（元）" />
          <input v-model.number="couponForm.totalCount" required type="number" min="1" placeholder="发行总张数" />
          <input v-model.number="couponForm.perLimit" required type="number" min="1" placeholder="每人限领" />
          <select v-model.number="couponForm.useType">
            <option :value="0">全场通用</option>
            <option :value="1">指定分类</option>
            <option :value="2">指定商品</option>
          </select>
          <label class="dt">领券开始 <input v-model="couponForm.receiveStartTime" required type="datetime-local" /></label>
          <label class="dt">领券结束 <input v-model="couponForm.receiveEndTime" required type="datetime-local" /></label>
          <label class="dt">使用开始 <input v-model="couponForm.useStartTime" required type="datetime-local" /></label>
          <label class="dt">使用结束 <input v-model="couponForm.useEndTime" required type="datetime-local" /></label>
          <input v-model="couponForm.note" placeholder="备注（可选）" />
          <button class="btn" type="submit" :disabled="busy">创建草稿</button>
        </form>
      </section>

      <div class="admin-toolbar">
        <input v-model="couponKeyword" placeholder="优惠券名称" @keyup.enter="loadCoupons(true)" />
        <select v-model="couponStatus">
          <option value="">全部状态</option>
          <option value="DRAFT">草稿</option>
          <option value="RELEASED">已发布</option>
          <option value="OFFLINE">已下线</option>
        </select>
        <button class="btn" type="button" @click="loadCoupons(true)">查询</button>
      </div>

      <div class="admin-card" style="padding:0;overflow:auto">
        <table class="admin-table">
          <thead>
            <tr><th>ID</th><th>名称</th><th>面额/门槛</th><th>剩余/总量</th><th>状态</th><th>操作</th></tr>
          </thead>
          <tbody>
            <tr v-for="c in coupons" :key="c.id">
              <td>{{ c.id }}</td>
              <td>{{ c.name }}</td>
              <td>¥{{ money(c.amount) }} / 满 ¥{{ money(c.minPoint) }}</td>
              <td>{{ c.remainCount }} / {{ c.totalCount }}</td>
              <td><span class="tag" :class="c.status === 'RELEASED' ? 'on' : ''">{{ c.status }}</span></td>
              <td style="display:flex;gap:6px;flex-wrap:wrap">
                <button
                  v-if="admin.can('trade:coupon:edit') && c.status !== 'RELEASED'"
                  class="btn"
                  type="button"
                  style="padding:4px 8px"
                  :disabled="busy"
                  @click="couponAction('publish', c.id)"
                >
                  发布
                </button>
                <button
                  v-if="admin.can('trade:coupon:edit') && c.status === 'RELEASED'"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  :disabled="busy"
                  @click="couponAction('offline', c.id)"
                >
                  下线
                </button>
                <button
                  v-if="admin.can('trade:coupon:edit') && c.status === 'DRAFT'"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  :disabled="busy"
                  @click="couponAction('delete', c.id)"
                >
                  删除
                </button>
              </td>
            </tr>
            <tr v-if="!coupons.length"><td colspan="6" class="muted">暂无优惠券</td></tr>
          </tbody>
        </table>
      </div>
      <PaginationBar
        :page-num="couponPage"
        :page-size="PAGE_SIZE"
        :total="couponTotal"
        @change="(p) => { couponPage = p; loadCoupons(false) }"
      />
    </template>

    <template v-else>
      <section class="admin-card" style="margin-bottom:14px">
        <h2 style="margin:0 0 10px;font-size:1rem">秒杀活动</h2>
        <form v-if="admin.can('trade:seckill:edit')" class="admin-toolbar" @submit.prevent="createActivity">
          <input v-model="actForm.title" required placeholder="活动标题" />
          <input v-model="actForm.startDate" required type="date" />
          <input v-model="actForm.endDate" required type="date" />
          <button class="btn" type="submit" :disabled="busy">创建活动</button>
        </form>
        <table class="admin-table">
          <thead>
            <tr><th>ID</th><th>标题</th><th>日期</th><th>状态</th><th>操作</th></tr>
          </thead>
          <tbody>
            <tr v-for="a in activities" :key="a.id">
              <td>{{ a.id }}</td>
              <td>{{ a.title }}</td>
              <td>{{ a.startDate }} ~ {{ a.endDate }}</td>
              <td><span class="tag" :class="a.status === 'RELEASED' ? 'on' : ''">{{ a.status }}</span></td>
              <td style="display:flex;gap:6px;flex-wrap:wrap">
                <button
                  v-if="admin.can('trade:seckill:edit') && a.status !== 'RELEASED'"
                  class="btn"
                  type="button"
                  style="padding:4px 8px"
                  @click="activityAction('publish', a.id)"
                >
                  发布预热
                </button>
                <button
                  v-if="admin.can('trade:seckill:edit') && a.status === 'RELEASED'"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="activityAction('offline', a.id)"
                >
                  下线
                </button>
                <button
                  v-if="admin.can('trade:seckill:edit') && a.status === 'DRAFT'"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="activityAction('delete', a.id)"
                >
                  删除
                </button>
              </td>
            </tr>
          </tbody>
        </table>
        <PaginationBar
          :page-num="activityPage"
          :page-size="10"
          :total="activityTotal"
          @change="(p) => { activityPage = p; loadSeckill() }"
        />
      </section>

      <section class="admin-card" style="margin-bottom:14px">
        <h2 style="margin:0 0 10px;font-size:1rem">每日时间场次</h2>
        <form v-if="admin.can('trade:seckill:edit')" class="admin-toolbar" @submit.prevent="createSession">
          <input v-model="sessForm.name" required placeholder="场次名（如 10:00 档）" />
          <input v-model="sessForm.startTime" required placeholder="HH:mm:ss" style="width:110px" />
          <input v-model="sessForm.endTime" required placeholder="HH:mm:ss" style="width:110px" />
          <label><input v-model="sessForm.status" type="checkbox" /> 启用</label>
          <button class="btn" type="submit" :disabled="busy">新增场次</button>
        </form>
        <table class="admin-table">
          <thead><tr><th>ID</th><th>场次名称</th><th>时段</th><th>状态</th><th></th></tr></thead>
          <tbody>
            <tr v-for="s in sessions" :key="s.id">
              <td>{{ s.id }}</td>
              <td>{{ s.name }}</td>
              <td>{{ s.startTime }} - {{ s.endTime }}</td>
              <td><span class="tag" :class="s.status ? 'on' : 'off'">{{ s.status ? '启用' : '停用' }}</span></td>
              <td>
                <button
                  v-if="admin.can('trade:seckill:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="deleteSession(s.id)"
                >
                  删除
                </button>
              </td>
            </tr>
          </tbody>
        </table>
        <PaginationBar
          :page-num="activityPage"
          :page-size="10"
          :total="activityTotal"
          @change="(p) => { activityPage = p; loadSeckill() }"
        />
      </section>

      <section class="admin-card">
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px;flex-wrap:wrap;gap:8px">
          <h2 style="margin:0;font-size:1rem">秒杀商品配置与库存对账</h2>
          <select v-model="skuActivityFilter" @change="loadSeckill">
            <option :value="undefined">全部活动</option>
            <option v-for="a in activities" :key="a.id" :value="a.id">{{ a.title }}</option>
          </select>
        </div>
        <form v-if="admin.can('trade:seckill:edit')" class="admin-toolbar" @submit.prevent="createSeckillSku">
          <select v-model.number="skuForm.activityId" required>
            <option v-for="a in activities" :key="a.id" :value="a.id">活动: {{ a.title }}</option>
          </select>
          <select v-model.number="skuForm.sessionId" required>
            <option v-for="s in sessions" :key="s.id" :value="s.id">场次: {{ s.name }}</option>
          </select>
          <input v-model.number="skuForm.skuId" required type="number" min="1" placeholder="SKU ID" style="width:100px" />
          <input v-model.number="skuForm.seckillPrice" required type="number" min="0.01" step="0.01" placeholder="秒杀价" style="width:100px" />
          <input v-model.number="skuForm.seckillStock" required type="number" min="1" placeholder="活动库存" style="width:100px" />
          <input v-model.number="skuForm.perLimit" required type="number" min="1" placeholder="限购" style="width:80px" />
          <button class="btn" type="submit" :disabled="busy">添加商品</button>
        </form>

        <div v-if="reconcileResult" class="reconcile-box">
          <strong>SKU #{{ reconcileResult.skuId }} 对账结果：</strong>
          <span class="tag" :class="reconcileResult.result.matched ? 'on' : 'warn'">
            {{ reconcileResult.result.matched ? '账实一致' : '存在差异' }}
          </span>
          <span class="muted">
            Redis 已售 {{ reconcileResult.result.redisSold }} ·
            DB 已售 {{ reconcileResult.result.dbSold }} ·
            DB 预占 {{ reconcileResult.result.dbReserved }} ·
            未关单据 {{ reconcileResult.result.openOrderQuantity }}
          </span>
          <span v-if="reconcileResult.result.repairActions?.length" class="muted">
            修复动作：{{ reconcileResult.result.repairActions.join('；') }}
          </span>
        </div>

        <table class="admin-table">
          <thead>
            <tr><th>ID</th><th>商品</th><th>SKU ID</th><th>秒杀价</th><th>剩余/初始库存</th><th>操作</th></tr>
          </thead>
          <tbody>
            <tr v-for="sku in skus" :key="sku.id">
              <td>{{ sku.id }}</td>
              <td>{{ sku.productName }}</td>
              <td>{{ sku.skuId }}</td>
              <td>¥{{ money(sku.seckillPrice) }}</td>
              <td>{{ sku.seckillStock }} / {{ sku.seckillStockInitial }}</td>
              <td style="display:flex;gap:6px;flex-wrap:wrap">
                <button
                  v-if="admin.can('trade:seckill:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  :disabled="busy"
                  @click="runReconcile(sku.id, false)"
                >
                  对账
                </button>
                <button
                  v-if="admin.can('trade:seckill:edit')"
                  class="btn"
                  type="button"
                  style="padding:4px 8px"
                  :disabled="busy"
                  @click="runReconcile(sku.id, true)"
                >
                  对账并修复
                </button>
                <button
                  v-if="admin.can('trade:seckill:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  :disabled="busy"
                  @click="deleteSeckillSku(sku.id)"
                >
                  移除
                </button>
              </td>
            </tr>
            <tr v-if="!skus.length"><td colspan="6" class="muted">暂无秒杀商品</td></tr>
          </tbody>
        </table>
        <PaginationBar
          :page-num="activityPage"
          :page-size="10"
          :total="activityTotal"
          @change="(p) => { activityPage = p; loadSeckill() }"
        />
      </section>
    </template>
  </div>
</template>

<style scoped>
.form-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 8px;
}
.form-grid input,
.form-grid select {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 8px 10px;
}
.dt {
  display: grid;
  gap: 4px;
  font-size: .82rem;
  color: var(--muted);
}
.reconcile-box {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  padding: 10px 12px;
  margin-bottom: 12px;
  border-radius: 8px;
  background: #fafafa;
  border: 1px solid var(--line);
}
@media (max-width: 900px) {
  .form-grid { grid-template-columns: 1fr; }
}
</style>
