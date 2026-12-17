import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from './api/http'
import { setAdminUnauthorizedHandler } from './api/adminHttp'
import { useUserStore } from './stores/user'
import { useAdminStore } from './stores/admin'
import './styles/base.css'

const app = createApp(App)
const pinia = createPinia()
app.use(pinia)
app.use(router)

setUnauthorizedHandler(() => {
  const user = useUserStore(pinia)
  user.setToken('')
  user.profile = null
  const current = router.currentRoute.value
  if (current.name !== 'login' && !current.path.startsWith('/admin')) {
    void router.replace({ name: 'login', query: { redirect: current.fullPath } })
  }
})

setAdminUnauthorizedHandler(() => {
  const admin = useAdminStore(pinia)
  admin.token = ''
  admin.profile = null
  const current = router.currentRoute.value
  if (current.name !== 'admin-login' && current.path.startsWith('/admin')) {
    void router.replace({ name: 'admin-login', query: { redirect: current.fullPath } })
  }
})

app.mount('#app')
