<script setup lang="ts">
import { onMounted, ref } from 'vue'
import * as adminApi from '@/api/admin'
import PaginationBar from '@/components/PaginationBar.vue'
import type { BrandItem, CategoryTree } from '@/types/api'
import { useAdminStore } from '@/stores/admin'
import { useUiStore } from '@/stores/ui'

const BRAND_PAGE_SIZE = 20

const admin = useAdminStore()
const ui = useUiStore()
const activeTab = ref<'categories' | 'brands'>('categories')
const busy = ref(false)

const categories = ref<CategoryTree[]>([])
const catForm = ref({
  id: null as number | null,
  parentId: null as number | null,
  name: '',
  keywords: '',
  sort: 0,
  navStatus: true,
  showStatus: true,
})

const brandList = ref<BrandItem[]>([])
const brandTotal = ref(0)
const brandPage = ref(1)
const brandKeyword = ref('')
const brandForm = ref({
  id: null as number | null,
  name: '',
  firstLetter: 'B',
  logo: '',
  story: '',
  sort: 0,
  showStatus: true,
})

async function loadCategories() {
  try {
    categories.value = (await adminApi.adminCategoryTree()) || []
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '分类加载失败')
  }
}

async function loadBrands(resetPage = false) {
  if (resetPage) brandPage.value = 1
  try {
    const page = await adminApi.adminBrands({
      pageNum: brandPage.value,
      pageSize: BRAND_PAGE_SIZE,
      keyword: brandKeyword.value.trim() || undefined,
    })
    brandList.value = page.list || []
    brandTotal.value = page.total || 0
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '品牌加载失败')
  }
}

function editCategory(node: CategoryTree) {
  catForm.value = {
    id: node.id,
    parentId: node.parentId,
    name: node.name,
    keywords: node.keywords || '',
    sort: node.sort ?? 0,
    navStatus: node.navStatus ?? true,
    showStatus: node.showStatus ?? true,
  }
}

function resetCategoryForm(parentId: number | null = null) {
  catForm.value = {
    id: null,
    parentId,
    name: '',
    keywords: '',
    sort: 0,
    navStatus: true,
    showStatus: true,
  }
}

async function saveCategory() {
  if (!catForm.value.name.trim()) return
  busy.value = true
  try {
    if (catForm.value.id !== null) {
      await adminApi.adminUpdateCategory(catForm.value.id, {
        name: catForm.value.name.trim(),
        keywords: catForm.value.keywords.trim() || null,
        sort: Number(catForm.value.sort || 0),
        navStatus: catForm.value.navStatus,
        showStatus: catForm.value.showStatus,
      })
      ui.toast('分类已更新')
    } else {
      await adminApi.adminCreateCategory({
        parentId: catForm.value.parentId,
        name: catForm.value.name.trim(),
        keywords: catForm.value.keywords.trim() || null,
        sort: Number(catForm.value.sort || 0),
        navStatus: catForm.value.navStatus,
        showStatus: catForm.value.showStatus,
      })
      ui.toast('分类已新增')
    }
    resetCategoryForm()
    await loadCategories()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '分类保存失败')
  } finally {
    busy.value = false
  }
}

async function deleteCategory(id: number) {
  if (!window.confirm('确认删除此分类？（有子分类或商品时无法删除）')) return
  busy.value = true
  try {
    await adminApi.adminDeleteCategory(id)
    ui.toast('分类已删除')
    await loadCategories()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '删除失败')
  } finally {
    busy.value = false
  }
}

function editBrand(b: BrandItem) {
  brandForm.value = {
    id: b.id,
    name: b.name,
    firstLetter: b.firstLetter || 'B',
    logo: b.logo || '',
    story: b.story || '',
    sort: b.sort ?? 0,
    showStatus: b.showStatus ?? true,
  }
}

function resetBrandForm() {
  brandForm.value = {
    id: null,
    name: '',
    firstLetter: 'B',
    logo: '',
    story: '',
    sort: 0,
    showStatus: true,
  }
}

async function saveBrand() {
  if (!brandForm.value.name.trim()) return
  busy.value = true
  try {
    const letter = brandForm.value.firstLetter.trim().toUpperCase()
    const payload = {
      name: brandForm.value.name.trim(),
      firstLetter: /^[A-Z]$/.test(letter) ? letter : undefined,
      logo: brandForm.value.logo.trim() || null,
      story: brandForm.value.story.trim() || null,
      sort: Number(brandForm.value.sort || 0),
      showStatus: brandForm.value.showStatus,
    }
    if (brandForm.value.id !== null) {
      await adminApi.adminUpdateBrand(brandForm.value.id, payload)
      ui.toast('品牌已更新')
    } else {
      await adminApi.adminCreateBrand(payload)
      ui.toast('品牌已新增')
    }
    resetBrandForm()
    await loadBrands()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '品牌保存失败')
  } finally {
    busy.value = false
  }
}

async function deleteBrand(id: number) {
  if (!window.confirm('确认删除此品牌？（品牌下有商品时不可删除）')) return
  busy.value = true
  try {
    await adminApi.adminDeleteBrand(id)
    ui.toast('品牌已删除')
    await loadBrands()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '删除失败')
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  await Promise.all([loadCategories(), loadBrands(false)])
})
</script>

<template>
  <div>
    <h1 style="margin:0 0 16px;font-size:1.35rem">分类与品牌</h1>
    <div class="admin-tabs" role="tablist">
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeTab === 'categories' }"
        @click="activeTab = 'categories'"
      >
        分类管理
      </button>
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeTab === 'brands' }"
        @click="activeTab = 'brands'"
      >
        品牌管理（{{ brandTotal }}）
      </button>
    </div>

    <template v-if="activeTab === 'categories'">
      <section v-if="admin.can('product:category:edit')" class="admin-card" style="margin-bottom:14px">
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px">
          <h2 style="margin:0;font-size:1rem">
            {{ catForm.id !== null ? `编辑分类 #${catForm.id}` : '新增分类' }}
          </h2>
          <button class="btn ghost" type="button" @click="resetCategoryForm()">重置为一级分类</button>
        </div>
        <form class="admin-toolbar" @submit.prevent="saveCategory">
          <select v-if="catForm.id === null" v-model="catForm.parentId">
            <option :value="null">一级分类</option>
            <option v-for="c in categories" :key="c.id" :value="c.id">子分类（归属：{{ c.name }}）</option>
          </select>
          <input v-model="catForm.name" required placeholder="分类名称" />
          <input v-model="catForm.keywords" placeholder="关键词（可选）" />
          <input v-model.number="catForm.sort" type="number" placeholder="排序" style="width:90px" />
          <label><input v-model="catForm.showStatus" type="checkbox" /> 显示</label>
          <label><input v-model="catForm.navStatus" type="checkbox" /> 导航栏</label>
          <button class="btn" type="submit" :disabled="busy">保存</button>
        </form>
      </section>

      <div class="admin-card" style="padding:0;overflow:auto">
        <table class="admin-table">
          <thead>
            <tr><th>ID</th><th>分类名称</th><th>层级</th><th>排序</th><th>状态</th><th>操作</th></tr>
          </thead>
          <tbody>
            <template v-for="root in categories" :key="root.id">
              <tr>
                <td>{{ root.id }}</td>
                <td><strong>{{ root.name }}</strong></td>
                <td>一级</td>
                <td>{{ root.sort }}</td>
                <td><span class="tag" :class="root.showStatus ? 'on' : 'off'">{{ root.showStatus ? '显示' : '隐藏' }}</span></td>
                <td style="display:flex;gap:6px;flex-wrap:wrap">
                  <button
                    v-if="admin.can('product:category:edit')"
                    class="btn ghost"
                    type="button"
                    style="padding:4px 8px"
                    @click="resetCategoryForm(root.id)"
                  >
                    +子分类
                  </button>
                  <button
                    v-if="admin.can('product:category:edit')"
                    class="btn ghost"
                    type="button"
                    style="padding:4px 8px"
                    @click="editCategory(root)"
                  >
                    编辑
                  </button>
                  <button
                    v-if="admin.can('product:category:edit')"
                    class="btn ghost"
                    type="button"
                    style="padding:4px 8px"
                    @click="deleteCategory(root.id)"
                  >
                    删除
                  </button>
                </td>
              </tr>
              <tr v-for="child in root.children || []" :key="child.id">
                <td>{{ child.id }}</td>
                <td style="padding-left:28px">└ {{ child.name }}</td>
                <td>二级</td>
                <td>{{ child.sort }}</td>
                <td><span class="tag" :class="child.showStatus ? 'on' : 'off'">{{ child.showStatus ? '显示' : '隐藏' }}</span></td>
                <td style="display:flex;gap:6px;flex-wrap:wrap">
                  <button
                    v-if="admin.can('product:category:edit')"
                    class="btn ghost"
                    type="button"
                    style="padding:4px 8px"
                    @click="editCategory(child)"
                  >
                    编辑
                  </button>
                  <button
                    v-if="admin.can('product:category:edit')"
                    class="btn ghost"
                    type="button"
                    style="padding:4px 8px"
                    @click="deleteCategory(child.id)"
                  >
                    删除
                  </button>
                </td>
              </tr>
            </template>
            <tr v-if="!categories.length"><td colspan="6" class="muted">暂无分类</td></tr>
          </tbody>
        </table>
      </div>
    </template>

    <template v-else>
      <section v-if="admin.can('product:brand:edit')" class="admin-card" style="margin-bottom:14px">
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px">
          <h2 style="margin:0;font-size:1rem">{{ brandForm.id !== null ? `编辑品牌 #${brandForm.id}` : '新增品牌' }}</h2>
          <button class="btn ghost" type="button" @click="resetBrandForm">清空</button>
        </div>
        <form class="admin-toolbar" @submit.prevent="saveBrand">
          <input v-model="brandForm.name" required placeholder="品牌名称" />
          <input v-model="brandForm.firstLetter" maxlength="1" placeholder="首字母 A-Z" style="width:90px" />
          <input v-model="brandForm.logo" placeholder="Logo URL（可选）" />
          <input v-model.number="brandForm.sort" type="number" placeholder="排序" style="width:80px" />
          <label><input v-model="brandForm.showStatus" type="checkbox" /> 展示</label>
          <button class="btn" type="submit" :disabled="busy">保存品牌</button>
        </form>
      </section>

      <div class="admin-toolbar">
        <input v-model="brandKeyword" placeholder="搜索品牌名" @keyup.enter="loadBrands(true)" />
        <button class="btn" type="button" @click="loadBrands(true)">查询</button>
      </div>
      <div class="admin-card" style="padding:0;overflow:auto">
        <table class="admin-table">
          <thead>
            <tr><th>ID</th><th>品牌</th><th>首字母</th><th>排序</th><th>状态</th><th>操作</th></tr>
          </thead>
          <tbody>
            <tr v-for="b in brandList" :key="b.id">
              <td>{{ b.id }}</td>
              <td>{{ b.name }}</td>
              <td>{{ b.firstLetter || '—' }}</td>
              <td>{{ b.sort ?? 0 }}</td>
              <td><span class="tag" :class="b.showStatus ? 'on' : 'off'">{{ b.showStatus ? '展示' : '隐藏' }}</span></td>
              <td style="display:flex;gap:6px;flex-wrap:wrap">
                <button
                  v-if="admin.can('product:brand:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="editBrand(b)"
                >
                  编辑
                </button>
                <button
                  v-if="admin.can('product:brand:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="deleteBrand(b.id)"
                >
                  删除
                </button>
              </td>
            </tr>
            <tr v-if="!brandList.length"><td colspan="6" class="muted">暂无品牌</td></tr>
          </tbody>
        </table>
      </div>
      <PaginationBar
        :page-num="brandPage"
        :page-size="BRAND_PAGE_SIZE"
        :total="brandTotal"
        @change="(p) => { brandPage = p; loadBrands(false) }"
      />
    </template>
  </div>
</template>
