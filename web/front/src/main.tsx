import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './index.css'
import App from './App.tsx'

// 可选访问令牌：VSP_WEB_TOKEN 启用后，后端 /api/* 需要令牌。
// 优先从 ?token= 读取并记住，其次 localStorage；遇到 401 时弹框输入后自动重试。
const TOKEN_KEY = 'vsp_web_token'
let webToken = ''
try {
  const fromUrl = new URLSearchParams(location.search).get('token') || ''
  if (fromUrl) {
    webToken = fromUrl.trim()
    localStorage.setItem(TOKEN_KEY, webToken)
    // 清掉地址栏里的令牌，避免留在历史记录 / 截图里
    const clean = new URL(location.href)
    clean.searchParams.delete('token')
    history.replaceState(null, '', clean.pathname + clean.search + clean.hash)
  } else {
    webToken = localStorage.getItem(TOKEN_KEY) || ''
  }
} catch {
  webToken = ''
}
let authPrompt: Promise<string> | null = null
function requestAuthToken(): Promise<string> {
  // 多个并发请求同时 401 时共用一次弹框，避免除第一个外都直接失败。
  if (!authPrompt) {
    authPrompt = Promise.resolve()
      .then(() => (window.prompt('此 VSP Web 已启用访问令牌，请输入令牌（留空取消）：') || '').trim())
      .finally(() => { authPrompt = null })
  }
  return authPrompt
}
const nativeFetch = window.fetch.bind(window)
window.fetch = async (input: RequestInfo | URL, init?: RequestInit) => {
  const url = typeof input === 'string'
    ? input
    : input instanceof URL
      ? input.toString()
      : input.url
  const isApi = url.startsWith('/api/') || url.includes('/api/')
  if (!isApi) return nativeFetch(input, init)
  const send = (token: string) => {
    const headers = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined))
    if (token) headers.set('Authorization', `Bearer ${token}`)
    return nativeFetch(input, { ...init, headers })
  }
  let res = await send(webToken)
  if (res.status === 401) {
    const entered = await requestAuthToken()
    if (!entered) return res
    if (entered !== webToken) {
      webToken = entered
      try { localStorage.setItem(TOKEN_KEY, webToken) } catch { /* 隐私模式忽略 */ }
    }
    res = await send(webToken)
  }
  return res
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)

// PWA：注册离线应用外壳（仅 HTTPS / localhost 生效，失败不影响正常使用）
if ('serviceWorker' in navigator) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('/sw.js').catch(() => {})
  })
}
