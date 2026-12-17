<script setup lang="ts">
import { computed, ref } from 'vue'
import type { CategoryTree } from '@/types/api'

const props = defineProps<{
  categories: CategoryTree[]
}>()

const activeId = ref<number | null>(null)

const roots = computed(() => props.categories.slice(0, 10))

const active = computed(() => roots.value.find((c) => c.id === activeId.value) || null)

const panelChildren = computed(() => {
  if (!active.value) return [] as CategoryTree[]
  return active.value.children?.length ? active.value.children : [active.value]
})

function open(id: number) {
  activeId.value = id
}

function close() {
  activeId.value = null
}
</script>

<template>
  <aside class="side" @mouseleave="close">
    <div v-if="!roots.length" class="empty-hint muted">暂无分类</div>
    <ul v-else class="list">
      <li
        v-for="c in roots"
        :key="c.id"
        :class="{ on: activeId === c.id }"
        @mouseenter="open(c.id)"
      >
        <RouterLink
          class="row"
          :to="{ name: 'category', query: { id: c.id } }"
        >
          <div class="label-col">
            <span class="name">{{ c.name }}</span>
            <span v-if="c.children?.length" class="sub-names">
              {{ c.children.slice(0, 2).map((ch) => ch.name).join(' / ') }}
            </span>
          </div>
          <span class="arrow">›</span>
        </RouterLink>
      </li>
    </ul>

    <div class="side-foot">
      <RouterLink class="foot-link" to="/seckill">限时秒杀<span>›</span></RouterLink>
      <RouterLink class="foot-link" to="/coupons">领券中心<span>›</span></RouterLink>
      <RouterLink class="foot-link" to="/search">全部商品<span>›</span></RouterLink>
    </div>

    <div v-if="active" class="panel" @mouseenter="open(active.id)">
      <div class="panel-head">
        <strong>{{ active.name }}</strong>
        <RouterLink :to="{ name: 'category', query: { id: active.id } }">
          查看全部 ›
        </RouterLink>
      </div>
      <div class="panel-grid">
        <RouterLink
          v-for="child in panelChildren"
          :key="child.id"
          class="chip"
          :to="{ name: 'category', query: { id: child.id } }"
        >
          {{ child.name }}
        </RouterLink>
      </div>
    </div>
  </aside>
</template>

<style scoped>
.side {
  position: relative;
  width: 234px;
  flex-shrink: 0;
  background: #181615;
  color: #fff;
  z-index: 3;
  display: flex;
  flex-direction: column;
  border-right: 1px solid rgba(255, 255, 255, 0.08);
}
.list {
  list-style: none;
  margin: 0;
  padding: 12px 0;
  flex: 1;
  overflow: hidden;
  box-sizing: border-box;
}
.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 18px 10px 20px;
  border-left: 3px solid transparent;
  color: #fff;
  font-size: .92rem;
  transition: background-color .15s ease, border-color .15s ease, color .15s ease;
}
.label-col {
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding-right: 8px;
}
.sub-names {
  font-size: .74rem;
  color: rgba(255,255,255,.5);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin-top: 2px;
}
.list li.on .row,
.list li:hover .row {
  background: rgba(255, 255, 255, 0.08);
  border-left-color: var(--brand);
  color: #ffd6b8;
}
.name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.arrow { opacity: .55; font-size: 1.1rem; line-height: 1; }
.side-foot {
  border-top: 1px solid rgba(255,255,255,.1);
  padding: 8px 0 10px;
}
.foot-link {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 7px 18px 7px 22px;
  font-size: .84rem;
  color: rgba(255,255,255,.78);
}
.foot-link:hover {
  background: rgba(255,255,255,.08);
  color: #ffd6b8;
}
.empty-hint {
  flex: 1;
  padding: 24px 18px;
  color: rgba(255,255,255,.7);
  font-size: .9rem;
}
.panel {
  position: absolute;
  left: 100%;
  top: 0;
  bottom: 0;
  width: min(520px, 48vw);
  background: #fff;
  color: var(--ink);
  box-shadow: 8px 0 28px rgba(0,0,0,.12);
  padding: 20px 22px;
  z-index: 4;
}
.panel-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 14px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--line);
}
.panel-head a {
  color: var(--muted);
  font-size: .85rem;
}
.panel-head a:hover { color: var(--brand); }
.panel-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px 12px;
}
.chip {
  padding: 10px 12px;
  border-radius: 8px;
  background: #f5f5f4;
  font-size: .88rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.chip:hover {
  background: #fff7ed;
  color: var(--brand);
}
@media (max-width: 900px) {
  .side { display: none; }
}
</style>
