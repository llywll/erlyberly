import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import './styles/apple.css'

const app = createApp(App)
// 兜底：渲染/computed 抛异常时只降级报错，不让整页白屏
app.config.errorHandler = (err, _instance, info) => {
  console.error('[vue errorHandler]', info, err)
}
app.use(createPinia()).use(router).mount('#app')
