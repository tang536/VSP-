import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './index.css'
import App from './App.tsx'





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


if ('serviceWorker' in navigator) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('/sw.js').catch(() => {})
  })
}
