import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { ensureSession } from './api/client'
import './styles/apple.css'

const app = createApp(App)
// 兜底：渲染/computed 抛异常时只降级报错，不让整页白屏
app.config.errorHandler = (err, _instance, info) => {
  console.error('[vue errorHandler]', info, err)
}
// 会话 id 必须在首次 API/WS 请求前确定（新窗口继承/占用校验），挂载后 App.vue 才会发起请求
ensureSession().finally(() => {
  app.use(createPinia()).use(router).mount('#app')
})
