<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useUiStore } from '@/stores/ui'

const route = useRoute()
const router = useRouter()
const user = useUserStore()
const ui = useUiStore()

function openSupport() {
  if (!user.loggedIn) {
    ui.toast('请先登录后再使用客服')
    void router.push({ name: 'login', query: { redirect: '/support' } })
    return
  }
  void router.push('/support')
}
</script>

<template>
  <button
    v-if="route.path !== '/support'"
    class="fab"
    type="button"
    aria-label="智能客服"
    @click="openSupport"
  >
    <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
      <path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" />
    </svg>
    <span>智能客服</span>
  </button>
</template>

<style scoped>
.fab {
  position: fixed;
  right: 22px;
  bottom: 22px;
  z-index: 40;
  height: 44px;
  padding: 0 16px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, .24);
  background: linear-gradient(135deg, #fb7c29, var(--brand));
  color: #fff;
  font-size: .88rem;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  box-shadow: 0 10px 26px rgba(232, 93, 4, .32), 0 2px 6px rgba(28, 25, 23, .12);
  transition: transform .18s ease, box-shadow .18s ease, filter .18s ease;
}
.fab:hover {
  transform: translateY(-2px);
  box-shadow: 0 14px 32px rgba(232, 93, 4, .4), 0 4px 10px rgba(28, 25, 23, .14);
  filter: brightness(1.03);
}
.fab:active {
  transform: translateY(0);
}
@media (max-width: 768px) {
  .fab {
    right: 14px;
    bottom: 16px;
    height: 40px;
    padding: 0 14px;
    font-size: .84rem;
  }
}
</style>
