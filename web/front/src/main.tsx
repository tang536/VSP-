import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './index.css'
import App from './App.tsx'

// 可选访问令牌：VSP_WEB_TOKEN 启用后，后端 /api/* 需要令牌。
// 令牌只保存在本页内存中，不写入 localStorage / sessionStorage，也不通过查询参数发送给后端。
// 只接受地址栏片段 #token=...（不会进入服务器访问日志），读取后立即从地址栏清除；
// 之后靠 HttpOnly Cookie 或 401 弹框输入。
let webToken = ''
try {
  const hash = new URL(location.href).hash
  if (hash.startsWith('#token=')) {
    webToken = decodeURIComponent(hash.slice('#token='.length)).trim()
    history.replaceState(null, '', location.pathname + location.search)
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
    return nativeFetch(input, { ...init, headers, credentials: 'same-origin' })
  }
  let res = await send(webToken)
  if (res.status === 401) {
    const entered = await requestAuthToken()
    if (!entered) return res
    webToken = entered
    res = await send(webToken)
    if (res.status === 401) {
      webToken = ''
      return res
    }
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
