<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import * as adminApi from '@/api/admin'
import PaginationBar from '@/components/PaginationBar.vue'
import type { BrandItem, CategoryTree, ProductDetail, ProductListItem } from '@/types/api'
import { money, placeholderPic, specsText } from '@/utils/format'
import { useAdminStore } from '@/stores/admin'
import { useUiStore } from '@/stores/ui'

const PAGE_SIZE = 20

const admin = useAdminStore()
const ui = useUiStore()
const list = ref<ProductListItem[]>([])
const total = ref(0)
const pageNum = ref(1)
const keyword = ref('')
const status = ref('')
const loading = ref(false)
const busy = ref(false)
const selected = ref<number[]>([])

const categories = ref<CategoryTree[]>([])
const brands = ref<BrandItem[]>([])

const showCreate = ref(false)
const createForm = ref({
  categoryId: 0,
  brandId: 0,
  productSn: '',
  name: '',
  subTitle: '',
  pic: '',
  originalPrice: '',
  detailHtml: '',
  skuCode: '',
  specKey: '规格',
  specValue: '标准版',
  skuPrice: 99,
  skuStock: 100,
  skuLowStock: 5,
})

const editingDetail = ref<ProductDetail | null>(null)
const editForm = ref({
  categoryId: 0,
  brandId: 0,
  productSn: '',
  name: '',
  subTitle: '',
  pic: '',
  originalPrice: '',
  detailHtml: '',
})
const skuEdits = reactive<Record<number, { price: number; lowStock: number; stock: number }>>({})
const newSkuForm = ref({
  skuCode: '',
  specKey: '规格',
  specValue: '',
  price: 99,
  stock: 50,
  lowStock: 5,
})

const flatCategories = computed(() => {
  const out: { id: number; label: string }[] = []
  const walk = (nodes: CategoryTree[], prefix = '') => {
    for (const n of nodes) {
      out.push({ id: n.id, label: prefix ? `${prefix} / ${n.name}` : n.name })
      if (n.children?.length) walk(n.children, prefix ? `${prefix} / ${n.name}` : n.name)
    }
  }
  walk(categories.value)
  return out
})

async function ensureMetaLoaded() {
  if (!categories.value.length) {
    categories.value = (await adminApi.adminCategoryTree().catch(() => [])) || []
  }
  if (!brands.value.length) {
    const bPage = await adminApi.adminBrands({ pageNum: 1, pageSize: 100 }).catch(() => null)
    brands.value = bPage?.list || []
  }
}

async function load(resetPage = false) {
  if (resetPage) pageNum.value = 1
  loading.value = true
  try {
    const page = await adminApi.adminProducts({
      pageNum: pageNum.value,
      pageSize: PAGE_SIZE,
      keyword: keyword.value.trim() || undefined,
      publishStatus: status.value || undefined,
    })
    list.value = page.list || []
    total.value = page.total || 0
    selected.value = []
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

function toggle(id: number, on: boolean) {
  if (on) selected.value = [...new Set([...selected.value, id])]
  else selected.value = selected.value.filter((x) => x !== id)
}

async function publish(next: 'ON_SHELF' | 'OFF_SHELF') {
  if (!selected.value.length) {
    ui.toast('请先勾选商品')
    return
  }
  if (next === 'ON_SHELF') {
    const ok = window.confirm(
      `即将上架 ${selected.value.length} 件商品。请确认：标题/卖点无虚假承诺、库存与价格正确、售后政策可在店内客服知识库中说明。继续？`,
    )
    if (!ok) return
  }
  try {
    await adminApi.adminPublishProducts(selected.value, next)
    ui.toast(next === 'ON_SHELF' ? '已上架' : '已下架')
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '操作失败')
  }
}

async function remove(id: number) {
  if (!window.confirm('确认删除该商品？上架商品需先下架。')) return
  try {
    await adminApi.adminDeleteProduct(id)
    ui.toast('已删除')
    if (editingDetail.value?.id === id) editingDetail.value = null
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '删除失败（上架商品需先下架）')
  }
}

async function rebuildIndex() {
  if (!window.confirm('确认触发全量重建 Elasticsearch 商品索引并切换别名？')) return
  busy.value = true
  try {
    await adminApi.adminRebuildSearchIndex()
    ui.toast('搜索索引重建成功')
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '重建索引失败')
  } finally {
    busy.value = false
  }
}

async function openCreate() {
  await ensureMetaLoaded()
  createForm.value = {
    categoryId: flatCategories.value[0]?.id || 0,
    brandId: brands.value[0]?.id || 0,
    productSn: `SPU${Date.now().toString().slice(-6)}`,
    name: '',
    subTitle: '',
    pic: '',
    originalPrice: '',
    detailHtml: '',
    skuCode: `SKU${Date.now().toString().slice(-6)}`,
    specKey: '规格',
    specValue: '标准版',
    skuPrice: 99,
    skuStock: 100,
    skuLowStock: 5,
  }
  showCreate.value = true
  editingDetail.value = null
}

async function submitCreate() {
  if (!createForm.value.categoryId || !createForm.value.brandId) {
    ui.toast('请先创建并选择分类与品牌')
    return
  }
  busy.value = true
  try {
    await adminApi.adminCreateProduct({
      product: {
        categoryId: createForm.value.categoryId,
        brandId: createForm.value.brandId,
        productSn: createForm.value.productSn.trim(),
        name: createForm.value.name.trim(),
        subTitle: createForm.value.subTitle.trim() || null,
        pic: createForm.value.pic.trim() || null,
        originalPrice: createForm.value.originalPrice ? Number(createForm.value.originalPrice) : null,
        detailHtml: createForm.value.detailHtml.trim() || null,
      },
      skus: [
        {
          skuCode: createForm.value.skuCode.trim(),
          specs: [{ key: createForm.value.specKey.trim() || '规格', value: createForm.value.specValue.trim() || '标准' }],
          price: Number(createForm.value.skuPrice),
          stock: Number(createForm.value.skuStock),
          lowStock: Number(createForm.value.skuLowStock || 0),
        },
      ],
    })
    ui.toast('商品已创建（默认下架，可勾选上架）')
    showCreate.value = false
    await load(true)
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '创建商品失败')
  } finally {
    busy.value = false
  }
}

async function openEdit(id: number) {
  await ensureMetaLoaded()
  busy.value = true
  try {
    const detail = await adminApi.adminProductDetail(id)
    editingDetail.value = detail
    showCreate.value = false
    editForm.value = {
      categoryId: detail.categoryId,
      brandId: detail.brandId || brands.value[0]?.id || 0,
      productSn: detail.name ? String(list.value.find((x) => x.id === id)?.productSn || `SPU-${id}`) : `SPU-${id}`,
      name: detail.name,
      subTitle: detail.subTitle || '',
      pic: detail.pic || '',
      originalPrice: detail.originalPrice != null ? String(detail.originalPrice) : '',
      detailHtml: detail.detailHtml || '',
    }
    for (const s of detail.skus || []) {
      skuEdits[s.id] = {
        price: Number(s.price),
        lowStock: 5,
        stock: Number(s.availableStock ?? 0),
      }
    }
    newSkuForm.value = {
      skuCode: `SKU${Date.now().toString().slice(-6)}`,
      specKey: '规格',
      specValue: '',
      price: Number(detail.price || 99),
      stock: 50,
      lowStock: 5,
    }
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '加载商品详情失败')
  } finally {
    busy.value = false
  }
}

async function submitEditProduct() {
  if (!editingDetail.value) return
  busy.value = true
  try {
    await adminApi.adminUpdateProduct(editingDetail.value.id, {
      categoryId: editForm.value.categoryId,
      brandId: editForm.value.brandId,
      productSn: editForm.value.productSn.trim(),
      name: editForm.value.name.trim(),
      subTitle: editForm.value.subTitle.trim() || null,
      pic: editForm.value.pic.trim() || null,
      originalPrice: editForm.value.originalPrice ? Number(editForm.value.originalPrice) : null,
      detailHtml: editForm.value.detailHtml.trim() || null,
    })
    ui.toast('商品信息已保存')
    await openEdit(editingDetail.value.id)
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '保存失败')
  } finally {
    busy.value = false
  }
}

async function saveSkuPrice(skuId: number) {
  const row = skuEdits[skuId]
  if (!row || !editingDetail.value) return
  busy.value = true
  try {
    await adminApi.adminUpdateSku(skuId, { price: Number(row.price), lowStock: Number(row.lowStock) })
    ui.toast('SKU 价格已更新')
    await openEdit(editingDetail.value.id)
    await load()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '更新 SKU 失败')
  } finally {
    busy.value = false
  }
}

async function saveSkuStock(skuId: number) {
  const row = skuEdits[skuId]
  if (!row || !editingDetail.value) return
  busy.value = true
  try {
    await adminApi.adminUpdateSkuStock(skuId, Number(row.stock))
    ui.toast('库存已更新')
    await openEdit(editingDetail.value.id)
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '更新库存失败')
  } finally {
    busy.value = false
  }
}

async function addSku() {
  if (!editingDetail.value || !newSkuForm.value.specValue.trim()) {
    ui.toast('请填写新 SKU 规格值')
    return
  }
  busy.value = true
  try {
    await adminApi.adminAddSku(editingDetail.value.id, {
      skuCode: newSkuForm.value.skuCode.trim(),
      specs: [{ key: newSkuForm.value.specKey.trim() || '规格', value: newSkuForm.value.specValue.trim() }],
      price: Number(newSkuForm.value.price),
      stock: Number(newSkuForm.value.stock),
      lowStock: Number(newSkuForm.value.lowStock || 0),
    })
    ui.toast('SKU 已新增')
    await openEdit(editingDetail.value.id)
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '新增 SKU 失败')
  } finally {
    busy.value = false
  }
}

onMounted(() => void load(false))
</script>

<template>
  <div>
    <h1 style="margin:0 0 16px;font-size:1.35rem">商品管理</h1>
    <div class="admin-toolbar">
      <input v-model="keyword" placeholder="搜索商品名" @keyup.enter="load(true)" />
      <select v-model="status">
        <option value="">全部状态</option>
        <option value="ON_SHELF">上架</option>
        <option value="OFF_SHELF">下架</option>
      </select>
      <button class="btn" type="button" @click="load(true)">查询</button>
      <button v-if="admin.can('product:product:edit')" class="btn" type="button" @click="openCreate">新建商品</button>
      <button class="btn ghost" type="button" @click="publish('ON_SHELF')">批量上架</button>
      <button class="btn ghost" type="button" @click="publish('OFF_SHELF')">批量下架</button>
      <button
        v-if="admin.can('search:index:edit')"
        class="btn ghost"
        type="button"
        :disabled="busy"
        @click="rebuildIndex"
      >
        重建搜索索引
      </button>
      <span class="muted">共 {{ total }} 件</span>
    </div>

    <section v-if="showCreate" class="admin-card" style="margin-bottom:14px">
      <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px">
        <h2 style="margin:0;font-size:1.05rem">新建商品</h2>
        <button class="btn ghost" type="button" @click="showCreate = false">关闭</button>
      </div>
      <form class="form-grid" @submit.prevent="submitCreate">
        <select v-model="createForm.categoryId" required>
          <option v-for="c in flatCategories" :key="c.id" :value="c.id">{{ c.label }}</option>
        </select>
        <select v-model="createForm.brandId" required>
          <option v-for="b in brands" :key="b.id" :value="b.id">{{ b.name }}</option>
        </select>
        <input v-model="createForm.productSn" required placeholder="货号" />
        <input v-model="createForm.name" required placeholder="商品名称" />
        <input v-model="createForm.subTitle" placeholder="副标题" />
        <input v-model="createForm.pic" placeholder="主图 URL" />
        <input v-model="createForm.originalPrice" type="number" step="0.01" placeholder="划线价（可选）" />
        <input v-model="createForm.skuCode" required placeholder="初始 SKU 编码" />
        <input v-model="createForm.specKey" required placeholder="规格名（如 颜色）" />
        <input v-model="createForm.specValue" required placeholder="规格值（如 琥珀金）" />
        <input v-model.number="createForm.skuPrice" required type="number" min="0.01" step="0.01" placeholder="售价" />
        <input v-model.number="createForm.skuStock" required type="number" min="0" placeholder="初始库存" />
        <textarea v-model="createForm.detailHtml" rows="2" placeholder="详情 HTML（可选）" style="grid-column:1/-1" />
        <button class="btn" type="submit" :disabled="busy" style="grid-column:1/-1">保存并创建商品</button>
      </form>
    </section>

    <section v-if="editingDetail" class="admin-card" style="margin-bottom:14px">
      <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px">
        <h2 style="margin:0;font-size:1.05rem">编辑商品 #{{ editingDetail.id }} · {{ editingDetail.name }}</h2>
        <button class="btn ghost" type="button" @click="editingDetail = null">关闭</button>
      </div>
      <form class="form-grid" @submit.prevent="submitEditProduct">
        <select v-model="editForm.categoryId" required>
          <option v-for="c in flatCategories" :key="c.id" :value="c.id">{{ c.label }}</option>
        </select>
        <select v-model="editForm.brandId" required>
          <option v-for="b in brands" :key="b.id" :value="b.id">{{ b.name }}</option>
        </select>
        <input v-model="editForm.productSn" required placeholder="货号" />
        <input v-model="editForm.name" required placeholder="商品名称" />
        <input v-model="editForm.subTitle" placeholder="副标题" />
        <input v-model="editForm.pic" placeholder="主图 URL" />
        <input v-model="editForm.originalPrice" type="number" step="0.01" placeholder="划线价（可选）" />
        <textarea v-model="editForm.detailHtml" rows="2" placeholder="详情 HTML（可选）" style="grid-column:1/-1" />
        <button class="btn" type="submit" :disabled="busy" style="grid-column:1/-1">保存基础信息</button>
      </form>

      <h3 style="margin:16px 0 8px;font-size:.98rem">SKU 与库存</h3>
      <table class="admin-table">
        <thead>
          <tr><th>SKU 编码</th><th>规格</th><th>售价</th><th>可用库存</th><th>操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="s in editingDetail.skus" :key="s.id">
            <td>{{ s.skuCode }}</td>
            <td>{{ specsText(s.specs) || '—' }}</td>
            <td>
              <input v-model.number="skuEdits[s.id].price" type="number" min="0.01" step="0.01" style="width:90px" />
            </td>
            <td>
              <input v-model.number="skuEdits[s.id].stock" type="number" min="0" style="width:90px" />
            </td>
            <td style="display:flex;gap:6px;flex-wrap:wrap">
              <button class="btn ghost" type="button" style="padding:4px 8px" :disabled="busy" @click="saveSkuPrice(s.id)">改价</button>
              <button
                v-if="admin.can('product:stock:edit')"
                class="btn"
                type="button"
                style="padding:4px 8px"
                :disabled="busy"
                @click="saveSkuStock(s.id)"
              >
                改库存
              </button>
            </td>
          </tr>
        </tbody>
      </table>

      <form class="admin-toolbar" style="margin-top:10px" @submit.prevent="addSku">
        <input v-model="newSkuForm.skuCode" required placeholder="新 SKU 编码" />
        <input v-model="newSkuForm.specKey" required placeholder="规格名" style="width:90px" />
        <input v-model="newSkuForm.specValue" required placeholder="规格值" style="width:110px" />
        <input v-model.number="newSkuForm.price" required type="number" min="0.01" step="0.01" placeholder="价格" style="width:90px" />
        <input v-model.number="newSkuForm.stock" required type="number" min="0" placeholder="库存" style="width:90px" />
        <button class="btn" type="submit" :disabled="busy">新增 SKU</button>
      </form>
    </section>

    <div class="admin-card" style="padding:0;overflow:auto">
      <table class="admin-table">
        <thead>
          <tr>
            <th style="width:40px"></th>
            <th>商品</th>
            <th>价格</th>
            <th>销量</th>
            <th>状态</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-if="loading"><td colspan="6" class="muted">加载中…</td></tr>
          <tr v-for="p in list" :key="p.id">
            <td>
              <input
                type="checkbox"
                :checked="selected.includes(p.id)"
                @change="toggle(p.id, ($event.target as HTMLInputElement).checked)"
              />
            </td>
            <td>
              <div style="display:flex;gap:10px;align-items:center">
                <img :src="p.pic || placeholderPic(p.id)" alt="" style="width:48px;height:48px;object-fit:cover;border-radius:8px" />
                <div>
                  <div>{{ p.name }}</div>
                  <div class="muted" style="font-size:.8rem">{{ p.productSn }}</div>
                </div>
              </div>
            </td>
            <td>¥{{ money(p.price) }}</td>
            <td>{{ p.sale }}</td>
            <td>
              <span class="tag" :class="p.publishStatus === 'ON_SHELF' ? 'on' : 'off'">
                {{ p.publishStatus === 'ON_SHELF' ? '上架' : '下架' }}
              </span>
            </td>
            <td style="display:flex;gap:6px;flex-wrap:wrap">
              <button class="btn ghost" type="button" style="padding:4px 10px" @click="openEdit(p.id)">编辑/SKU</button>
              <button class="btn ghost" type="button" style="padding:4px 10px" @click="remove(p.id)">删除</button>
            </td>
          </tr>
          <tr v-if="!loading && !list.length"><td colspan="6" class="muted">暂无商品</td></tr>
        </tbody>
      </table>
    </div>
    <PaginationBar :page-num="pageNum" :page-size="PAGE_SIZE" :total="total" @change="goPage" />
  </div>
</template>

<style scoped>
.form-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 8px;
}
.form-grid input,
.form-grid select,
.form-grid textarea {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 8px 10px;
}
@media (max-width: 900px) {
  .form-grid { grid-template-columns: 1fr; }
}
</style>
