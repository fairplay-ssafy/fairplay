import { createApp } from 'vue'
import { createPinia } from 'pinia'

import { setUnauthorizedHandler } from './api/client'
import App from './App.vue'
import router from './router'
import { createUnauthorizedHandler } from './router/guard'
import '@fontsource-variable/pretendard/dynamic-subset.css'
import './styles/main.css'

const app = createApp(App)

app.use(createPinia())
setUnauthorizedHandler(createUnauthorizedHandler(router))
app.use(router)

app.mount('#app')
