<script setup lang="ts">
import { onMounted, ref } from 'vue'
import * as adminApi from '@/api/admin'
import PaginationBar from '@/components/PaginationBar.vue'
import type { AdminUserItem, PermissionNode, RoleItem } from '@/types/api'
import { useAdminStore } from '@/stores/admin'
import { useUiStore } from '@/stores/ui'

const PAGE_SIZE = 20

const admin = useAdminStore()
const ui = useUiStore()
const activeTab = ref<'users' | 'roles'>('users')
const busy = ref(false)

const users = ref<AdminUserItem[]>([])
const userTotal = ref(0)
const userPage = ref(1)
const userKeyword = ref('')
const userForm = ref({ username: '', password: '', nickname: '', email: '' })
const editingUser = ref<AdminUserItem | null>(null)
const userRoleSelection = ref<number[]>([])

const roles = ref<RoleItem[]>([])
const permissions = ref<PermissionNode[]>([])
const roleForm = ref({ code: '', name: '', description: '', sort: 0 })
const editingRole = ref<RoleItem | null>(null)
const rolePermSelection = ref<number[]>([])

async function loadUsers(resetPage = false) {
  if (resetPage) userPage.value = 1
  try {
    const page = await adminApi.adminUsers({
      pageNum: userPage.value,
      pageSize: PAGE_SIZE,
      keyword: userKeyword.value.trim() || undefined,
    })
    users.value = page.list || []
    userTotal.value = page.total || 0
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '管理员列表加载失败')
  }
}

async function loadRolesAndPerms() {
  try {
    const [rList, pTree] = await Promise.all([adminApi.adminRoles(), adminApi.adminPermissions()])
    roles.value = rList || []
    permissions.value = pTree || []
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '角色权限加载失败')
  }
}

async function createUser() {
  busy.value = true
  try {
    await adminApi.adminCreateUser({
      username: userForm.value.username.trim(),
      password: userForm.value.password,
      nickname: userForm.value.nickname.trim() || undefined,
      email: userForm.value.email.trim() || undefined,
    })
    userForm.value = { username: '', password: '', nickname: '', email: '' }
    ui.toast('管理员已创建，请分配角色')
    await loadUsers(true)
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '创建管理员失败')
  } finally {
    busy.value = false
  }
}

async function toggleUserStatus(u: AdminUserItem) {
  const next = u.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  busy.value = true
  try {
    await adminApi.adminUpdateUserStatus(u.id, next)
    ui.toast(next === 'ENABLED' ? '已启用' : '已禁用并踢下线')
    await loadUsers()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '修改状态失败')
  } finally {
    busy.value = false
  }
}

function openAssignRoles(u: AdminUserItem) {
  editingUser.value = u
  userRoleSelection.value = [...(u.roleIds || [])]
}

async function saveUserRoles() {
  if (!editingUser.value) return
  busy.value = true
  try {
    await adminApi.adminAssignUserRoles(editingUser.value.id, userRoleSelection.value)
    ui.toast('角色已保存')
    editingUser.value = null
    await loadUsers()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '保存角色失败')
  } finally {
    busy.value = false
  }
}

async function createRole() {
  busy.value = true
  try {
    await adminApi.adminCreateRole({
      code: roleForm.value.code.trim().toUpperCase(),
      name: roleForm.value.name.trim(),
      description: roleForm.value.description.trim() || undefined,
      sort: Number(roleForm.value.sort || 0),
    })
    roleForm.value = { code: '', name: '', description: '', sort: 0 }
    ui.toast('角色已创建')
    await loadRolesAndPerms()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '创建角色失败')
  } finally {
    busy.value = false
  }
}

async function openEditRole(r: RoleItem) {
  editingRole.value = r
  busy.value = true
  try {
    rolePermSelection.value = (await adminApi.adminRolePermissionIds(r.id)) || []
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '加载角色权限失败')
  } finally {
    busy.value = false
  }
}

function togglePermId(id: number, checked: boolean) {
  if (checked) {
    if (!rolePermSelection.value.includes(id)) rolePermSelection.value = [...rolePermSelection.value, id]
  } else {
    rolePermSelection.value = rolePermSelection.value.filter((x) => x !== id)
  }
}

async function saveRolePermissions() {
  if (!editingRole.value) return
  busy.value = true
  try {
    await adminApi.adminAssignRolePermissions(editingRole.value.id, rolePermSelection.value)
    ui.toast('角色权限已更新')
    editingRole.value = null
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '保存权限失败')
  } finally {
    busy.value = false
  }
}

async function toggleRoleStatus(r: RoleItem) {
  const next = r.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  busy.value = true
  try {
    await adminApi.adminUpdateRole(r.id, {
      name: r.name,
      description: r.description || undefined,
      sort: r.sort ?? 0,
      status: next,
    })
    ui.toast('角色状态已更新')
    await loadRolesAndPerms()
  } catch (e) {
    ui.toast(e instanceof Error ? e.message : '更新角色失败')
  } finally {
    busy.value = false
  }
}

function roleNames(roleIds: number[]): string {
  if (!roleIds?.length) return '无角色'
  const map = new Map(roles.value.map((r) => [r.id, r.name]))
  return roleIds.map((id) => map.get(id) || `#${id}`).join('、')
}

onMounted(async () => {
  await Promise.all([loadUsers(false), loadRolesAndPerms()])
})
</script>

<template>
  <div>
    <h1 style="margin:0 0 16px;font-size:1.35rem">账号与权限</h1>
    <div class="admin-tabs" role="tablist">
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeTab === 'users' }"
        @click="activeTab = 'users'"
      >
        管理员账号（{{ userTotal }}）
      </button>
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeTab === 'roles' }"
        @click="activeTab = 'roles'"
      >
        角色与权限（{{ roles.length }}）
      </button>
    </div>

    <template v-if="activeTab === 'users'">
      <section v-if="admin.can('user:admin:edit')" class="admin-card" style="margin-bottom:14px">
        <h2 style="margin:0 0 10px;font-size:1rem">新增管理员</h2>
        <form class="admin-toolbar" @submit.prevent="createUser">
          <input v-model="userForm.username" required placeholder="用户名（4-32 位字母数字下划线）" />
          <input v-model="userForm.password" required type="password" minlength="8" placeholder="密码（8-32 位）" />
          <input v-model="userForm.nickname" placeholder="昵称（可选）" />
          <input v-model="userForm.email" type="email" placeholder="邮箱（可选）" />
          <button class="btn" type="submit" :disabled="busy">创建账号</button>
        </form>
      </section>

      <div class="admin-toolbar">
        <input v-model="userKeyword" placeholder="搜索用户名 / 昵称" @keyup.enter="loadUsers(true)" />
        <button class="btn" type="button" @click="loadUsers(true)">查询</button>
      </div>

      <section v-if="editingUser" class="admin-card" style="margin-bottom:14px">
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px">
          <h2 style="margin:0;font-size:1rem">为「{{ editingUser.username }}」分配角色</h2>
          <button class="btn ghost" type="button" @click="editingUser = null">关闭</button>
        </div>
        <div style="display:flex;flex-wrap:wrap;gap:12px;margin-bottom:12px">
          <label v-for="r in roles" :key="r.id">
            <input v-model="userRoleSelection" type="checkbox" :value="r.id" />
            {{ r.name }} ({{ r.code }})
          </label>
        </div>
        <button class="btn" type="button" :disabled="busy" @click="saveUserRoles">保存角色分配</button>
      </section>

      <div class="admin-card" style="padding:0;overflow:auto">
        <table class="admin-table">
          <thead>
            <tr><th>ID</th><th>账号</th><th>昵称</th><th>角色</th><th>状态</th><th>操作</th></tr>
          </thead>
          <tbody>
            <tr v-for="u in users" :key="u.id">
              <td>{{ u.id }}</td>
              <td>{{ u.username }}</td>
              <td>{{ u.nickname || '—' }}</td>
              <td>{{ roleNames(u.roleIds) }}</td>
              <td><span class="tag" :class="u.status === 'ENABLED' ? 'on' : 'off'">{{ u.status === 'ENABLED' ? '启用' : '禁用' }}</span></td>
              <td style="display:flex;gap:6px;flex-wrap:wrap">
                <button
                  v-if="admin.can('user:admin:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="openAssignRoles(u)"
                >
                  分配角色
                </button>
                <button
                  v-if="admin.can('user:admin:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="toggleUserStatus(u)"
                >
                  {{ u.status === 'ENABLED' ? '禁用' : '启用' }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <PaginationBar
        :page-num="userPage"
        :page-size="PAGE_SIZE"
        :total="userTotal"
        @change="(p) => { userPage = p; loadUsers(false) }"
      />
    </template>

    <template v-else>
      <section v-if="admin.can('user:role:edit')" class="admin-card" style="margin-bottom:14px">
        <h2 style="margin:0 0 10px;font-size:1rem">新增角色</h2>
        <form class="admin-toolbar" @submit.prevent="createRole">
          <input v-model="roleForm.code" required placeholder="角色编码（如 OPS_STAFF）" />
          <input v-model="roleForm.name" required placeholder="角色名称" />
          <input v-model="roleForm.description" placeholder="描述（可选）" />
          <button class="btn" type="submit" :disabled="busy">创建角色</button>
        </form>
      </section>

      <div class="admin-card" style="padding:0;overflow:auto;margin-bottom:14px">
        <table class="admin-table">
          <thead><tr><th>ID</th><th>编码</th><th>名称</th><th>描述</th><th>状态</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="r in roles" :key="r.id">
              <td>{{ r.id }}</td>
              <td>{{ r.code }}</td>
              <td>{{ r.name }}</td>
              <td class="muted">{{ r.description || '—' }}</td>
              <td><span class="tag" :class="r.status === 'ENABLED' ? 'on' : 'off'">{{ r.status === 'ENABLED' ? '启用' : '禁用' }}</span></td>
              <td style="display:flex;gap:6px;flex-wrap:wrap">
                <button
                  v-if="admin.can('user:role:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="openEditRole(r)"
                >
                  配置权限
                </button>
                <button
                  v-if="admin.can('user:role:edit')"
                  class="btn ghost"
                  type="button"
                  style="padding:4px 8px"
                  @click="toggleRoleStatus(r)"
                >
                  {{ r.status === 'ENABLED' ? '禁用' : '启用' }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <section v-if="editingRole" class="admin-card">
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px">
          <h2 style="margin:0;font-size:1rem">配置「{{ editingRole.name }}」权限</h2>
          <button class="btn ghost" type="button" @click="editingRole = null">关闭</button>
        </div>
        <div class="perm-groups">
          <div v-for="group in permissions" :key="group.id" class="perm-group">
            <label class="perm-parent">
              <input
                type="checkbox"
                :checked="rolePermSelection.includes(group.id)"
                @change="togglePermId(group.id, ($event.target as HTMLInputElement).checked)"
              />
              <strong>{{ group.name }}</strong>
              <span class="muted">({{ group.code }})</span>
            </label>
            <div class="perm-kids">
              <label v-for="child in group.children" :key="child.id">
                <input
                  type="checkbox"
                  :checked="rolePermSelection.includes(child.id)"
                  @change="togglePermId(child.id, ($event.target as HTMLInputElement).checked)"
                />
                {{ child.name }} <span class="muted">({{ child.code }})</span>
              </label>
            </div>
          </div>
        </div>
        <button class="btn" type="button" style="margin-top:12px" :disabled="busy" @click="saveRolePermissions">
          保存权限分配
        </button>
      </section>
    </template>
  </div>
</template>

<style scoped>
.perm-groups {
  display: grid;
  gap: 12px;
}
.perm-group {
  border: 1px solid var(--line);
  border-radius: 10px;
  padding: 10px 12px;
}
.perm-parent {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.perm-kids {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  padding-left: 22px;
  font-size: .9rem;
}
</style>
