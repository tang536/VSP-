import { useEffect, useRef, useState, type ClipboardEvent, type DragEvent } from 'react'
import MeNetworkPanel from './MeNetworkPanel.tsx'
import './App.css'

type Format = {
  formatId: string
  ext: string
  vcodec: string | null
  acodec: string | null
  width: number | null
  height: number | null
  quality: string
  bitrate: number
  size: string
  url: string
  container: string
}

type ParseResult = {
  title: string
  id: string
  uploader: string
  duration: number
  thumbnail: string
  description: string
  webpageUrl: string
  source?: string
  playlistCount?: number
  pageCount?: number
  subtitles?: SubtitleOption[]
  videos: Format[]
  audios: Format[]
  images: Format[]
}

type TaskStatus = 'queued' | 'running' | 'paused' | 'done' | 'error'

type Task = {
  taskId: string
  url: string
  title: string
  savePath: string
  status: TaskStatus
  progress: number
  speed: string
  eta: string
  filename: string
  error: string
  queuePosition?: number
  canPause?: boolean
  canResume?: boolean
  canMoveUp?: boolean
  canMoveDown?: boolean
  ephemeral?: boolean
}

type HistoryEntry = {
  url: string
  title: string
  uploader: string
  source: string
  time: string
  favorite: boolean
}

type SyncDevice = {
  id: string
  name: string
  kind: string
  ip: string
  port: number
  paired?: boolean
}

type SyncStatus = {
  enabled: boolean
  syncing: boolean
  local: { id: string; name: string; ip: string; port: number }
  paired: SyncDevice | null
  devices: SyncDevice[]
  lastSyncAt: number
  lastMessage: string
}

type PlaylistItem = {
  url: string
  title: string
  source: string
}

type SubtitleOption = {
  code: string
  name: string
  auto?: boolean
}

function preferredSubtitleIndex(items: SubtitleOption[]): number {
  if (!items.length) return -1
  const prefs = ['zh-hans', 'zh-cn', 'zh', 'ai-zh', 'zh-hant', 'en', 'en-us', 'en-gb']
  for (const pref of prefs) {
    const idx = items.findIndex(it => {
      const code = (it.code || '').toLowerCase()
      return code === pref || (pref.length <= 5 && code.startsWith(pref))
    })
    if (idx >= 0) return idx
  }
  return 0
}

const API = ''
const GH_RELEASES = 'https://github.com/tang536/VSP-/releases'
const GITEE_RELEASES = 'https://gitee.com/tang-rongqiang/VSP/releases'

// 判断是否为直链媒体（可走 Range 代理秒开），HLS 走流式管道
function isDirectMedia(u: string): boolean {
  return !!u && !/\.m3u8(\?|$)/i.test(u) && !/^https?:\/\/[^/]+\/api\/proxy/i.test(u)
}

/**
 * 速度统一格式化。vsp 引擎上报的是字节/秒的浮点数（3399260.49），
 * 直接拼到界面上就是那串裸数字，这里换算成 3.2 MB/s 这类可读写法。
 */
function fmtSpeed(v: string | number | null | undefined): string {
  const n = typeof v === 'number' ? v : Number(String(v ?? '').trim())
  if (!v || !isFinite(n) || n <= 0) return typeof v === 'string' && v.trim() && !isFinite(Number(v)) ? v.trim() : ''
  const units = ['B/s', 'KB/s', 'MB/s', 'GB/s']
  let val = n
  let i = 0
  while (val >= 1024 && i < units.length - 1) {
    val /= 1024
    i++
  }
  return `${val.toFixed(val < 10 && i > 0 ? 1 : 0)} ${units[i]}`
}

/**
 * 先读文本再解析 JSON。
 * 以前直接 r.json()，服务端返回空响应体（引擎被杀、服务重启、请求被截断）时
 * 浏览器会抛「Unexpected end of JSON input」，界面上就是「JSON 意外结束」。
 * 这里把空响应和非 JSON 都翻译成用户能看懂、能据此操作的提示。
 */
async function readJson(r: Response): Promise<any> {
  const text = await r.text()
  if (!text.trim()) {
    throw new Error('服务端没有返回数据（解析引擎可能超时或服务刚重启），请重试')
  }
  try {
    return JSON.parse(text)
  } catch {
    throw new Error(text.trim().slice(0, 200))
  }
}

function fmtDuration(s: number): string {
  if (!s) return ''
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const sec = Math.floor(s % 60)
  return h > 0
    ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}`
    : `${m}:${String(sec).padStart(2, '0')}`
}

function fmtHistoryTime(s: string): string {
  if (!s) return ''
  const d = new Date(s)
  if (isNaN(d.getTime())) return s
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

function proxyUrl(url: string, referer: string): string {
  return `/api/proxy?url=${encodeURIComponent(url)}&referer=${encodeURIComponent(referer)}`
}

const URL_CHARS = "A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%"
const SCHEME_URL_RE = new RegExp(`https?://[${URL_CHARS}]+`, 'gi')
const BARE_URL_RE = new RegExp(
  `(?:www\\.|b23\\.tv|bili2233\\.cn|bilibili\\.com|m\\.bilibili\\.com|youtu\\.be|youtube\\.com|douyin\\.com|v\\.douyin\\.com|iesdouyin\\.com)/[${URL_CHARS}]+`,
  'gi',
)

/** 从任意文本里提取链接（支持分享文案、换行、txt/url/m3u 列表），自动去重与清理尾部标点。 */
function extractUrls(text: string): string[] {
  const src = (text || '').trim()
  if (!src) return []
  const out: string[] = []
  const seen = new Set<string>()
  const push = (raw: string) => {
    let u = raw.trim().replace(/[)\]}>.,;:!?'"]+$/g, '')
    if (!u) return
    try {
      const parsed = new URL(u)
      if (!parsed.hostname || !parsed.hostname.includes('.')) return
      u = parsed.toString().replace(/\/$/, '')
    } catch {
      return
    }
    const key = u.toLowerCase()
    if (seen.has(key)) return
    seen.add(key)
    out.push(u)
  }
  for (const m of src.matchAll(SCHEME_URL_RE)) push(m[0])
  const rest = src.replace(SCHEME_URL_RE, ' ')
  for (const m of rest.matchAll(BARE_URL_RE)) push('https://' + m[0])
  return out
}

const Icon = {
  home: (
    <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d="M3 10.5 12 3l9 7.5" /><path d="M5 9.5V21h14V9.5" />
    </svg>
  ),
  user: (
    <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <circle cx="12" cy="8" r="4" /><path d="M4 21c0-4 3.5-6.5 8-6.5s8 2.5 8 6.5" />
    </svg>
  ),
  folder: (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d="M3 6a2 2 0 0 1 2-2h4l2 3h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6Z" />
    </svg>
  ),
  subtitle: (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <rect x="3" y="5" width="18" height="14" rx="2" /><path d="M7 11h4M7 15h6M15 11h2M15 15h2" />
    </svg>
  ),
  concurrent: (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d="M4 7h16M4 12h10M4 17h13" />
    </svg>
  ),
  moon: (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d="M21 12.8A9 9 0 1 1 11.2 3a7 7 0 0 0 9.8 9.8Z" />
    </svg>
  ),
  sun: (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <circle cx="12" cy="12" r="4" /><path d="M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4" />
    </svg>
  ),
  close: (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
      <path d="M18 6 6 18M6 6l12 12" />
    </svg>
  ),
  trash: (
    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d="M3 6h18M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6" />
    </svg>
  ),
  bolt: (
    <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d="M13 2 4 14h7l-1 8 9-12h-7l1-8Z" />
    </svg>
  ),
  queue: (
    <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d="M12 3v12m0 0 4-4m-4 4-4-4M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2" />
    </svg>
  ),
  install: (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <rect x="6" y="2" width="12" height="20" rx="2" /><path d="M12 7v7m0 0 3-3m-3 3-3-3M10 18h4" />
    </svg>
  ),
  sync: (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d="M20 11a8 8 0 0 0-14.6-4.5M4 4v4h4M4 13a8 8 0 0 0 14.6 4.5M20 20v-4h-4" />
    </svg>
  ),
}

function App() {
  const [url, setUrl] = useState('')
  const [parsing, setParsing] = useState(false)
  const [result, setResult] = useState<ParseResult | null>(null)
  const [error, setError] = useState('')
  const [tab, setTab] = useState<'videos' | 'audios' | 'images'>('videos')
  const [tasks, setTasks] = useState<Task[]>([])
  const [preview, setPreview] = useState<{ kind: string; url: string; title: string } | null>(null)
  const [dark, setDark] = useState(() => localStorage.getItem('theme') !== 'light')
  const [accentTheme, setAccentTheme] = useState<'amber' | 'pink'>('amber')
  const [syncEnabled, setSyncEnabled] = useState(true)
  const [syncStatus, setSyncStatus] = useState<SyncStatus | null>(null)
  const [syncDevices, setSyncDevices] = useState<SyncDevice[]>([])
  const [syncHost, setSyncHost] = useState('')
  const [syncBusy, setSyncBusy] = useState('')
  const [syncError, setSyncError] = useState('')
  const [page, setPage] = useState<'home' | 'me'>('home')
  const [saveDir, setSaveDir] = useState('')
  // 本次解析的原始链接，以及合集/频道选条目面板
  const [parsedUrl, setParsedUrl] = useState('')
  const [playlistItems, setPlaylistItems] = useState<PlaylistItem[] | null>(null)
  const [playlistChecked, setPlaylistChecked] = useState<boolean[]>([])
  const [playlistLoading, setPlaylistLoading] = useState(false)
  const [playlistAdding, setPlaylistAdding] = useState(false)
  // 在线字幕语言列表 / 勾选 / 自动保存设置
  const [subtitleItems, setSubtitleItems] = useState<SubtitleOption[] | null>(null)
  const [subtitleChecked, setSubtitleChecked] = useState<boolean[]>([])
  const [subtitleLoading, setSubtitleLoading] = useState(false)
  const [subtitleDownloading, setSubtitleDownloading] = useState(false)
  const [autoSubtitles, setAutoSubtitles] = useState(true)
  // 跨端同步的安全设置：命名模板 / 解析缓存 / 字幕样式 / 播放队列
  const [nameTemplate, setNameTemplate] = useState('{title} [{quality}]')
  const [parseTtlSeconds, setParseTtlSeconds] = useState(600)
  const [subtitleDelayMs, setSubtitleDelayMs] = useState(0)
  const [subtitleFontScalePct, setSubtitleFontScalePct] = useState(100)
  const [subtitleStroke, setSubtitleStroke] = useState(true)
  const [subtitleBg, setSubtitleBg] = useState(true)
  const [subtitleBottomPct, setSubtitleBottomPct] = useState(46)
  const [queueMode, setQueueMode] = useState(0)
  // 批量链接 / 一键入队 / 批量粘贴 / 拖拽导入 / PWA 离线与安装
  const [batchLinks, setBatchLinks] = useState<string[]>([])
  const [batchChecked, setBatchChecked] = useState<boolean[]>([])
  const [quickQueueing, setQuickQueueing] = useState(false)
  const [pasteOpen, setPasteOpen] = useState(false)
  const [pasteText, setPasteText] = useState('')
  const [online, setOnline] = useState(() => (typeof navigator === 'undefined' ? true : navigator.onLine !== false))
  const [dragging, setDragging] = useState(false)
  const dragDepth = useRef(0)
  const inboundHandled = useRef(false)
  const [installPrompt, setInstallPrompt] = useState<any>(null)
  const [isStandalone, setIsStandalone] = useState(() => {
    try {
      return (
        window.matchMedia('(display-mode: standalone)').matches ||
        (navigator as any).standalone === true
      )
    } catch {
      return false
    }
  })
  // 每一行格式对应的下载任务，点「下载」立刻能看到进度，不用切到「我的」
  const [rowTasks, setRowTasks] = useState<Record<string, string>>({})
  const [history, setHistory] = useState<HistoryEntry[]>([])
  const [historyQuery, setHistoryQuery] = useState('')
  const [favoriteOnly, setFavoriteOnly] = useState(false)
  const [androidVersion, setAndroidVersion] = useState('')
  const [androidVersionCode, setAndroidVersionCode] = useState(0)
  const [maxConcurrent, setMaxConcurrent] = useState(2)
  const [toast, setToast] = useState('')

  const androidTag = androidVersion ? `v${androidVersion.replace(/^v/, '')}` : ''
  const apkUrl = androidTag
    ? `https://github.com/tang536/VSP-/releases/download/${androidTag}/VSP-Parse-${androidTag}.apk`
    : ''

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', dark ? 'dark' : 'light')
    document.documentElement.setAttribute('data-accent', accentTheme)
    localStorage.setItem('theme', dark ? 'dark' : 'light')
  }, [dark, accentTheme])

  useEffect(() => {
    if (!toast) return
    const t = setTimeout(() => setToast(''), 2500)
    return () => clearTimeout(t)
  }, [toast])

  const applyConfig = (d: any) => {
    if (!d || typeof d !== 'object') return
    setSaveDir(d.saveDir || '')
    if (typeof d.maxConcurrentDownloads === 'number') {
      setMaxConcurrent(Math.min(6, Math.max(1, d.maxConcurrentDownloads)))
    }
    if (typeof d.autoSubtitles === 'boolean') setAutoSubtitles(d.autoSubtitles)
    if (typeof d.theme === 'string') setDark(d.theme === 'dark')
    if (d.accentTheme === 'pink' || d.accentTheme === 'amber') setAccentTheme(d.accentTheme)
    if (typeof d.syncEnabled === 'boolean') setSyncEnabled(d.syncEnabled)
    if (typeof d.nameTemplate === 'string') setNameTemplate(d.nameTemplate)
    if (typeof d.parseTtlSeconds === 'number') setParseTtlSeconds(d.parseTtlSeconds)
    if (typeof d.subtitleDelayMs === 'number') setSubtitleDelayMs(d.subtitleDelayMs)
    if (typeof d.subtitleFontScalePct === 'number') setSubtitleFontScalePct(d.subtitleFontScalePct)
    if (typeof d.subtitleStroke === 'boolean') setSubtitleStroke(d.subtitleStroke)
    if (typeof d.subtitleBg === 'boolean') setSubtitleBg(d.subtitleBg)
    if (typeof d.subtitleBottomPct === 'number') setSubtitleBottomPct(d.subtitleBottomPct)
    if (typeof d.queueMode === 'number') setQueueMode(d.queueMode)
    if (typeof d.androidVersion === 'string') setAndroidVersion(d.androidVersion)
    if (typeof d.androidVersionCode === 'number') setAndroidVersionCode(d.androidVersionCode)
  }

  const refreshConfig = () => {
    return fetch(`${API}/api/config`)
      .then(r => r.json())
      .then(applyConfig)
      .catch(() => {})
  }

  useEffect(() => {
    refreshConfig()
  }, [])

  // 浏览器扩展 / 书签小工具打开：?url=... 或 ?text=... 自动填入并解析一次，
  // 随后清掉地址栏参数，避免刷新页面时重复解析。
  useEffect(() => {
    if (inboundHandled.current) return
    inboundHandled.current = true
    const params = new URLSearchParams(location.search)
    const rawUrl = (params.get('url') || '').trim()
    const rawText = (params.get('text') || params.get('title') || '').trim()
    if (!rawUrl && !rawText) return
    params.delete('url')
    params.delete('text')
    params.delete('title')
    const rest = params.toString()
    try {
      window.history.replaceState(null, '', location.pathname + (rest ? `?${rest}` : '') + location.hash)
    } catch { /* 忽略受限环境下的历史记录改写 */ }
    let link = ''
    if (/^https?:\/\//i.test(rawUrl)) {
      try { link = new URL(rawUrl).toString() } catch { /* 交给下方通用提取 */ }
    }
    if (!link) link = extractUrls(rawText || rawUrl)[0] || ''
    if (!link) {
      setToast('没有从传入内容中识别到链接')
      return
    }
    setUrl(link)
    setPage('home')
    parseTarget(link)
  }, [])
  // 首次渲染时旧 localStorage 主题先别闪：由服务端配置为准，失败时保持本地主题。
  // eslint-disable-next-line react-hooks/exhaustive-deps

  const applySyncStatus = (data: any) => {
    if (!data || typeof data !== 'object') return
    setSyncStatus(data as SyncStatus)
    if (typeof data.enabled === 'boolean') setSyncEnabled(data.enabled)
    if (Array.isArray(data.devices)) setSyncDevices(data.devices as SyncDevice[])
  }

  const refreshSyncStatus = () => {
    return fetch(`${API}/api/sync/status`)
      .then(r => r.json())
      .then(applySyncStatus)
      .catch(() => {})
  }

  const refreshTasks = () => {
    fetch(`${API}/api/tasks`)
      .then(r => r.json())
      .then((d: Task[]) => setTasks(Array.isArray(d) ? d : []))
      .catch(() => {})
  }

  const refreshHistory = () => {
    fetch(`${API}/api/history`)
      .then(r => r.json())
      .then((d: HistoryEntry[]) => setHistory(Array.isArray(d) ? d : []))
      .catch(() => {})
  }

  useEffect(() => {
    refreshTasks()
    refreshHistory()
    const t = setInterval(refreshTasks, 1000)
    return () => clearInterval(t)
  }, [])


  useEffect(() => {
    if (page === 'me') refreshSyncStatus()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [page])

  // 离线 / 在线状态与 PWA 安装提示
  useEffect(() => {
    const goOnline = () => {
      setOnline(true)
      setToast('网络已恢复')
      refreshTasks()
    }
    const goOffline = () => {
      setOnline(false)
      setToast('已进入离线模式：已缓存页面可查看，解析和下载需要联网')
    }
    window.addEventListener('online', goOnline)
    window.addEventListener('offline', goOffline)
    return () => {
      window.removeEventListener('online', goOnline)
      window.removeEventListener('offline', goOffline)
    }
  }, [])

  useEffect(() => {
    const onPrompt = (e: Event) => {
      e.preventDefault()
      setInstallPrompt(e)
    }
    const onInstalled = () => {
      setInstallPrompt(null)
      setIsStandalone(true)
      setToast('已安装到主屏幕')
    }
    window.addEventListener('beforeinstallprompt', onPrompt)
    window.addEventListener('appinstalled', onInstalled)
    const resetDrag = () => {
      dragDepth.current = 0
      setDragging(false)
    }
    window.addEventListener('dragend', resetDrag)
    window.addEventListener('blur', resetDrag)
    return () => {
      window.removeEventListener('beforeinstallprompt', onPrompt)
      window.removeEventListener('appinstalled', onInstalled)
      window.removeEventListener('dragend', resetDrag)
      window.removeEventListener('blur', resetDrag)
    }
  }, [])

  async function parseTarget(target: string) {
    const link = target.trim()
    if (!link || parsing) return
    setError('')
    setResult(null)
    setParsedUrl(link)
    setPlaylistItems(null)
    setPlaylistChecked([])
    setSubtitleItems(null)
    setSubtitleChecked([])
    setTab('videos')
    setParsing(true)
    const ask = () =>
      fetch(`${API}/api/parse`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ url: link }),
      })
    try {
      let r = await ask()
      let data: any
      try {
        data = await readJson(r)
      } catch {
        // 空响应/被截断：多半是那一刻引擎没吐出结果或服务刚重启，自动重发一次
        r = await ask()
        data = await readJson(r)
      }
      if (!r.ok) throw new Error(data?.detail || '解析失败')
      setResult(data)
      setPlaylistItems(null)
      setPlaylistChecked([])
      setSubtitleItems(null)
      setSubtitleChecked([])
      refreshHistory()
    } catch (e: any) {
      setError(
        navigator.onLine === false
          ? '当前处于离线状态，联网后才能解析链接'
          : (e?.message || '解析失败'),
      )
    } finally {
      setParsing(false)
    }
  }

  function onParse() {
    if (url.trim()) parseTarget(url)
  }

  function onUseHistory(entry: HistoryEntry) {
    setUrl(entry.url)
    setPage('home')
    window.scrollTo({ top: 0, behavior: 'smooth' })
    parseTarget(entry.url)
  }

  // ---------------- 批量链接 / 批量粘贴 / 拖拽导入 / 一键入队 ----------------

  function addBatchLinks(links: string[]): number {
    if (!links.length) return 0
    const existing = new Set(batchLinks.map(l => l.toLowerCase()))
    const fresh: string[] = []
    for (const raw of links) {
      if (batchLinks.length + fresh.length >= 60) break
      const link = (raw || '').trim()
      if (!link) continue
      const key = link.toLowerCase()
      if (existing.has(key)) continue
      existing.add(key)
      fresh.push(link)
    }
    if (fresh.length === 0) return 0
    const next = [...batchLinks, ...fresh]
    setBatchLinks(next)
    setBatchChecked(next.map((_, i) => (i < batchLinks.length ? batchChecked[i] ?? true : true)))
    setTimeout(() => {
      document.getElementById('batch-panel')?.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
    }, 80)
    return fresh.length
  }

  function toggleBatchItem(index: number) {
    setBatchChecked(prev => prev.map((v, i) => (i === index ? !(v ?? true) : v)))
  }

  function removeBatchItem(index: number) {
    setBatchLinks(prev => prev.filter((_, i) => i !== index))
    setBatchChecked(prev => prev.filter((_, i) => i !== index))
  }

  function onParseBatchItem(link: string) {
    setUrl(link)
    setPage('home')
    window.scrollTo({ top: 0, behavior: 'smooth' })
    parseTarget(link)
  }

  function onParseSelectedBatch() {
    const first = batchLinks.find((_, i) => batchChecked[i] ?? true)
    if (first) onParseBatchItem(first)
  }

  async function queueUrls(targets: string[], fromBatch: boolean) {
    const links: string[] = []
    const seen = new Set<string>()
    for (const t of targets) {
      const u = (t || '').trim()
      if (!/^https?:\/\//i.test(u)) continue
      const key = u.toLowerCase()
      if (seen.has(key)) continue
      seen.add(key)
      links.push(u)
    }
    if (links.length === 0) {
      setToast('没有可入队的 http/https 链接')
      return null
    }
    setQuickQueueing(true)
    try {
      if (!navigator.onLine) throw new Error('当前处于离线状态，联网后才能加入下载队列')
      const r = await fetch(`${API}/api/quick-download`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ urls: links.slice(0, 12), saveDir, kind: 'video' }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '加入下载队列失败')
      const parts: string[] = []
      if (data.count > 0) parts.push(`已加入 ${data.count} 个下载任务`)
      if (data.skipped > 0) parts.push(`${data.skipped} 个已在队列`)
      if (data.failed > 0) parts.push(`${data.failed} 个失败`)
      if (parts.length === 0) parts.push('没有新增下载任务')
      setToast(parts.join('，') + (data.count > 0 ? '（进度见顶部「下载中」或「我的」）' : ''))
      if (data.failed > 0 && data.error) setError(`部分链接入队失败：${data.error}`)
      if (fromBatch && data.failed === 0) {
        const remaining = batchLinks.filter((_, i) => !(batchChecked[i] ?? true))
        setBatchLinks(remaining)
        setBatchChecked(remaining.map(() => true))
      }
      refreshTasks()
      return data
    } catch (e: any) {
      setToast(`入队失败：${e?.message || '请重试'}`)
      return null
    } finally {
      setQuickQueueing(false)
    }
  }

  async function onQuickQueue() {
    const typed = extractUrls(url)
    if (typed.length > 1) {
      addBatchLinks(typed)
      await queueUrls(typed, false)
      return
    }
    const targets = typed.length > 0
      ? typed
      : batchLinks.filter((_, i) => batchChecked[i] ?? true)
    if (targets.length === 0) {
      setToast('请先粘贴链接，或勾选批量列表里的链接')
      return
    }
    await queueUrls(targets, typed.length === 0)
  }

  async function onQueueSelectedBatch() {
    const picked = batchLinks.filter((_, i) => batchChecked[i] ?? true)
    if (picked.length === 0) {
      setToast('请至少勾选一条链接')
      return
    }
    await queueUrls(picked, true)
  }

  function onQuickDownloadBest() {
    if (!result) return
    const video = result.videos[0]
    if (video) { onDownload(video, 'video'); return }
    const audio = result.audios[0]
    if (audio) { onDownload(audio, 'audio'); return }
    const image = result.images[0]
    if (image) { onDownload(image, 'image'); return }
    setToast('该页面没有可下载的格式')
  }

  function onUrlPaste(e: ClipboardEvent<HTMLInputElement>) {
    const text = e.clipboardData?.getData('text') || ''
    if (!text.trim()) return
    const found = extractUrls(text)
    if (found.length === 0) return
    if (found.length > 1) {
      e.preventDefault()
      const added = addBatchLinks(found)
      setToast(added > 0 ? `识别到 ${found.length} 条链接，已加入批量列表` : '这些链接已在批量列表中')
      return
    }
    // 单条链接但剪贴板里夹着分享文案：只保留链接本身
    if (text.trim() !== found[0]) {
      e.preventDefault()
      setUrl(found[0])
    }
  }

  function onConfirmPaste() {
    const links = extractUrls(pasteText)
    if (links.length === 0) {
      setToast('没有识别到链接')
      return
    }
    setPasteOpen(false)
    setPasteText('')
    setPage('home')
    if (links.length === 1) {
      setUrl(links[0])
      setToast('已导入链接并开始解析')
      parseTarget(links[0])
      return
    }
    const added = addBatchLinks(links)
    setToast(added > 0 ? `已导入 ${added} 条链接，可批量解析或一键入队` : '这些链接已在批量列表中')
  }

  function dragHasPayload(e: DragEvent<HTMLDivElement>): boolean {
    const types = Array.from(e.dataTransfer?.types || [])
    return types.includes('Files') || types.includes('text/uri-list') || types.includes('text/plain') || types.includes('text/html')
  }

  function onDragEnter(e: DragEvent<HTMLDivElement>) {
    if (!dragHasPayload(e)) return
    e.preventDefault()
    dragDepth.current += 1
    if (!dragging) setDragging(true)
  }

  function onDragOver(e: DragEvent<HTMLDivElement>) {
    if (!dragHasPayload(e)) return
    e.preventDefault()
    if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy'
  }

  function onDragLeave(e: DragEvent<HTMLDivElement>) {
    if (!dragHasPayload(e)) return
    dragDepth.current = Math.max(0, dragDepth.current - 1)
    if (dragDepth.current === 0) setDragging(false)
  }

  async function onDrop(e: DragEvent<HTMLDivElement>) {
    if (!dragHasPayload(e)) return
    e.preventDefault()
    dragDepth.current = 0
    setDragging(false)
    const dt = e.dataTransfer
    if (!dt) return
    let text = dt.getData('text/uri-list') || dt.getData('text/plain') || ''
    if (!text) {
      const html = dt.getData('text/html')
      if (html) {
        try {
          const doc = new DOMParser().parseFromString(html, 'text/html')
          text = Array.from(doc.querySelectorAll('a[href]')).map(a => a.getAttribute('href') || '').join('\n')
          if (!text) {
            const media = doc.querySelector('img[src], video[src], source[src]')
            if (media) text = media.getAttribute('src') || ''
          }
        } catch {}
      }
    }
    const parts = [text]
    const files = Array.from(dt.files || [])
    for (const f of files.slice(0, 10)) {
      if (f.size > 2 * 1024 * 1024) continue
      if (f.type.startsWith('text/') || /\.(txt|url|csv|m3u|m3u8|list)$/i.test(f.name)) {
        try { parts.push(await f.text()) } catch {}
      }
    }
    const links = extractUrls(parts.join('\n')).slice(0, 60)
    if (links.length === 0) {
      setToast(files.length ? '没有在文件中找到链接（支持 txt / url / m3u 列表）' : '没有识别到链接')
      return
    }
    setPage('home')
    if (links.length === 1) {
      setUrl(links[0])
      setToast('已导入拖入的链接并开始解析')
      parseTarget(links[0])
    } else {
      const added = addBatchLinks(links)
      setToast(`已从拖入内容识别 ${links.length} 条链接${added > 0 ? `，新增 ${added} 条到批量列表` : ''}`)
    }
  }

  async function onInstallClick() {
    if (installPrompt) {
      try {
        await installPrompt.prompt()
        const choice = await installPrompt.userChoice
        if (choice?.outcome === 'accepted') setToast('正在安装到主屏幕…')
        else setToast('已取消安装')
      } catch {
        setToast('安装提示不可用，请从浏览器菜单添加到主屏幕')
      }
      setInstallPrompt(null)
      return
    }
    setToast('请在浏览器菜单选择「添加到主屏幕」/「安装应用」')
  }

  async function requestSubtitleDownload(langs: string[], quality: string): Promise<any> {
    if (!result) throw new Error('请先解析页面')
    const r = await fetch(`${API}/api/subtitles/download`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        url: result.webpageUrl || parsedUrl || url,
        title: result.title || '',
        langs,
        saveDir,
        quality,
        uploader: result.uploader || '',
        mediaId: result.id || '',
        source: result.source || '',
      }),
    })
    const data = await readJson(r)
    if (!r.ok) throw new Error(data?.detail || '字幕下载失败')
    return data
  }

  async function onLoadSubtitles() {
    if (!result) return
    const target = (result.webpageUrl || parsedUrl || url).trim()
    if (!target) return
    setSubtitleLoading(true)
    try {
      let items: SubtitleOption[] = []
      try {
        const r = await fetch(`${API}/api/subtitles`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ url: target }),
        })
        const data = await readJson(r)
        if (!r.ok) throw new Error(data?.detail || '读取在线字幕失败')
        items = Array.isArray(data.items) ? data.items : []
      } catch (e) {
        if (!(result.subtitles && result.subtitles.length)) throw e
        items = result.subtitles
      }
      if (items.length === 0 && result.subtitles && result.subtitles.length > 0) items = result.subtitles
      if (items.length === 0 && (result.source || '').toLowerCase().includes('bili')) {
        items = [{ code: '', name: '自动选择（优先中文）' }]
      }
      setSubtitleItems(items)
      const checked = items.map(() => false)
      const pref = preferredSubtitleIndex(items)
      if (pref >= 0) checked[pref] = true
      setSubtitleChecked(checked)
      setToast(items.length > 0 ? `可用字幕 ${items.length} 种，勾选后下载` : '该站点没有可用字幕')
    } catch (e: any) {
      setToast(`读取在线字幕失败：${e?.message || '请重试'}`)
    } finally {
      setSubtitleLoading(false)
    }
  }

  function toggleSubtitleItem(index: number) {
    setSubtitleChecked(prev => prev.map((v, i) => (i === index ? !v : v)))
  }

  function setAllSubtitles(value: boolean) {
    setSubtitleChecked((subtitleItems || []).map(() => value))
  }

  async function onDownloadSelectedSubtitles() {
    if (!subtitleItems) return
    const picked = subtitleItems.filter((_, i) => subtitleChecked[i]).map(it => it.code)
    if (picked.length === 0) {
      setToast('请至少选择一种字幕')
      return
    }
    setSubtitleDownloading(true)
    try {
      const data = await requestSubtitleDownload(picked, '')
      const files: string[] = Array.isArray(data.files)
        ? data.files.map((f: any) => f.name).filter(Boolean)
        : []
      const extra = data.failed > 0 ? `（${data.failed} 个失败：${data.error || '部分语言不可用'}）` : ''
      setToast(
        files.length > 0
          ? `字幕已保存：${files.slice(0, 2).join('、')}${files.length > 2 ? ` 等 ${files.length} 个` : ''}${extra}`
          : `字幕下载失败：${data.error || '请重试'}`,
      )
    } catch (e: any) {
      setToast(`字幕下载失败：${e?.message || '请重试'}`)
    } finally {
      setSubtitleDownloading(false)
    }
  }

  async function onToggleAutoSubtitles() {
    const next = !autoSubtitles
    setAutoSubtitles(next)
    try {
      const r = await fetch(`${API}/api/config`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ autoSubtitles: next }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存失败')
      if (typeof data.autoSubtitles === 'boolean') setAutoSubtitles(data.autoSubtitles)
      setToast(data.autoSubtitles ? '已开启：下载视频时自动保存首选字幕' : '已关闭随视频自动保存字幕')
    } catch (e: any) {
      setAutoSubtitles(!next)
      setToast(`保存失败：${e?.message || '请重试'}`)
    }
  }

  async function onDownload(fmt: Format, kind: 'video' | 'audio' | 'image') {
    if (!result) return
    const key = rowKey(fmt)
    try {
      const r = await fetch(`${API}/api/download`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          url: result.webpageUrl || parsedUrl || url,
          formatId: fmt.formatId,
          kind,
          directUrl: fmt.url,
          title: result.title,
          saveDir,
          mediaId: result.id || '',
          uploader: result.uploader || '',
          source: result.source || '',
        }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '下载启动失败')
      setRowTasks(m => ({ ...m, [key]: data.taskId }))
      setToast('已加入下载队列，进度就在这一行')
      refreshTasks()
      if (kind === 'video' && autoSubtitles && result.subtitles && result.subtitles.length > 0) {
        const idx = preferredSubtitleIndex(result.subtitles)
        const lang = idx >= 0 ? result.subtitles[idx].code : ''
        requestSubtitleDownload([lang], fmt.quality || '')
          .then(sd => {
            if (sd.count > 0) {
              const nm = sd.files?.[0]?.name || ''
              setToast(`已加入下载队列${nm ? `；已自动保存字幕：${nm}` : ''}`)
            }
          })
          .catch(() => {})
      }
    } catch (e: any) {
      setToast(`下载失败：${e.message}`)
    }
  }

  async function onLoadPlaylist() {
    const target = (result?.webpageUrl || parsedUrl || url).trim()
    if (!target) return
    setPlaylistLoading(true)
    try {
      const r = await fetch(`${API}/api/playlist`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ url: target, limit: 200 }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '读取合集失败')
      const items: PlaylistItem[] = Array.isArray(data.items) ? data.items : []
      setPlaylistItems(items)
      setPlaylistChecked(items.map(() => true))
      setToast(items.length > 0 ? `已读取 ${items.length} 个条目，可勾选后加入队列` : '这个链接没有可选的合集条目')
    } catch (e: any) {
      setToast(`读取合集失败：${e?.message || '请重试'}`)
    } finally {
      setPlaylistLoading(false)
    }
  }

  function togglePlaylistItem(index: number) {
    setPlaylistChecked(prev => prev.map((v, i) => (i === index ? !v : v)))
  }

  function setAllPlaylist(value: boolean) {
    setPlaylistChecked((playlistItems || []).map(() => value))
  }

  async function onAddSelectedPlaylist() {
    if (!playlistItems) return
    const picked = playlistItems.filter((_, i) => playlistChecked[i])
    if (picked.length === 0) {
      setToast('请至少选择一个条目')
      return
    }
    setPlaylistAdding(true)
    try {
      const r = await fetch(`${API}/api/playlist/download`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ items: picked, saveDir, kind: 'video' }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '加入队列失败')
      const parts = [`已加入 ${data.count ?? 0} 个合集条目`]
      if (data.skipped > 0) parts.push(`${data.skipped} 个已在队列`)
      if (data.failed > 0) parts.push(`${data.failed} 个失败`)
      setToast(parts.join('，'))
      if (data.error) setError(`部分合集条目加入失败：${data.error}`)
      refreshTasks()
    } catch (e: any) {
      setToast(`加入队列失败：${e?.message || '请重试'}`)
    } finally {
      setPlaylistAdding(false)
    }
  }

  function onPreview(fmt: Format, kind: string) {
    if (!result) return
    const pageUrl = result.webpageUrl || parsedUrl || url
    if (kind === 'images') {
      setPreview({ kind, url: proxyUrl(fmt.url, pageUrl), title: result.title })
      return
    }
    // 直链（mp4/m4a 等）走代理：支持 Range，点开就能拖进度条
    if (isDirectMedia(fmt.url)) {
      setPreview({ kind, url: proxyUrl(fmt.url, pageUrl), title: result.title })
      return
    }
    // HLS 分片源：交给后端流式管道（自动合并）
    const params = new URLSearchParams({
      kind: kind === 'audios' ? 'audio' : 'video',
      url: pageUrl,
      title: result.title,
      formatId: fmt.formatId,
      preview: '1',
    })
    setPreview({ kind, url: `${API}/api/download-stream?${params.toString()}`, title: result.title })
  }

  async function postTask(path: string): Promise<any | null> {
    try {
      const r = await fetch(`${API}${path}`, { method: 'POST' })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '操作失败')
      return data
    } catch (e: any) {
      setToast(`操作失败：${e?.message || '请重试'}`)
      return null
    } finally {
      refreshTasks()
    }
  }

  async function onCancelTask(taskId: string) {
    setTasks(prev => prev.map(t => (t.taskId === taskId ? { ...t, status: 'error' as TaskStatus, error: '已取消', speed: '' } : t)))
    const data = await postTask(`/api/cancel?taskId=${encodeURIComponent(taskId)}`)
    if (data) setToast('已取消下载')
  }

  async function onPauseTask(taskId: string) {
    setTasks(prev =>
      prev.map(t => (t.taskId === taskId ? { ...t, status: 'paused' as TaskStatus, speed: '', canPause: false, canResume: true } : t)),
    )
    const data = await postTask(`/api/pause?taskId=${encodeURIComponent(taskId)}`)
    if (data) setToast('已暂停下载')
  }

  async function onResumeTask(taskId: string) {
    setTasks(prev =>
      prev.map(t => (t.taskId === taskId ? { ...t, status: 'running' as TaskStatus, error: '', canPause: true, canResume: false } : t)),
    )
    const data = await postTask(`/api/resume?taskId=${encodeURIComponent(taskId)}`)
    if (data) setToast('继续下载')
  }

  async function onRetryTask(taskId: string) {
    setTasks(prev =>
      prev.map(t =>
        t.taskId === taskId
          ? { ...t, status: 'queued' as TaskStatus, error: '', progress: 0, speed: '', canPause: false, canResume: false }
          : t,
      ),
    )
    const data = await postTask(`/api/retry?taskId=${encodeURIComponent(taskId)}`)
    if (data) setToast('已重新加入下载队列')
  }

  async function onMoveTask(taskId: string, delta: number) {
    await postTask(`/api/move?taskId=${encodeURIComponent(taskId)}&delta=${delta}`)
  }

  async function onRetryFailed() {
    try {
      const r = await fetch(`${API}/api/tasks/retry-failed`, { method: 'POST' })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '操作失败')
      setToast(data.count > 0 ? `已重试 ${data.count} 个失败任务` : '没有可重试的失败任务')
    } catch (e: any) {
      setToast(`操作失败：${e?.message || '请重试'}`)
    }
    refreshTasks()
  }

  async function onClearFinished() {
    try {
      const r = await fetch(`${API}/api/tasks/clear-finished`, { method: 'POST' })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '操作失败')
      setToast('已清理结束的任务')
    } catch (e: any) {
      setToast(`操作失败：${e?.message || '请重试'}`)
    }
    refreshTasks()
  }

  async function onDeleteTask(taskId: string) {
    setTasks(prev => prev.filter(t => t.taskId !== taskId))
    setRowTasks(m => {
      const next: Record<string, string> = {}
      for (const [k, v] of Object.entries(m)) if (v !== taskId) next[k] = v
      return next
    })
    try {
      const r = await fetch(`${API}/api/tasks/${encodeURIComponent(taskId)}`, { method: 'DELETE' })
      if (!r.ok) throw new Error('删除失败')
      setToast('已删除任务及文件')
    } catch {
      setToast('删除失败')
    }
    refreshTasks()
  }

  async function onConcurrencyChange(value: string) {
    const next = Number(value)
    if (!Number.isFinite(next)) return
    setMaxConcurrent(next)
    try {
      const r = await fetch(`${API}/api/config`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ maxConcurrentDownloads: next }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存失败')
      if (typeof data.maxConcurrentDownloads === 'number') setMaxConcurrent(data.maxConcurrentDownloads)
      setToast(`同时下载数已调整为 ${data.maxConcurrentDownloads ?? next}`)
      refreshTasks()
    } catch (e: any) {
      setToast(`保存失败：${e?.message || '请重试'}`)
    }
  }

  async function onToggleTheme() {
    const next = !dark
    setDark(next)
    try {
      const r = await fetch(`${API}/api/config`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ theme: next ? 'dark' : 'light' }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存失败')
      if (typeof data.theme === 'string') setDark(data.theme === 'dark')
      setToast(data.theme === 'dark' ? '已切换为深色外观' : '已切换为浅色外观')
    } catch (e: any) {
      setDark(!next)
      setToast(`保存失败：${e?.message || '请重试'}`)
    }
  }

  async function onAccentChange(value: string) {
    const next: 'amber' | 'pink' = value === 'pink' ? 'pink' : 'amber'
    if (next === accentTheme) return
    const prev = accentTheme
    setAccentTheme(next)
    try {
      const r = await fetch(`${API}/api/config`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ accentTheme: next }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存失败')
      if (data.accentTheme === 'pink' || data.accentTheme === 'amber') setAccentTheme(data.accentTheme)
      setToast(next === 'pink' ? '主题色已切换为樱花粉' : '主题色已切换为琥珀黄')
    } catch (e: any) {
      setAccentTheme(prev)
      setToast(`保存失败：${e?.message || '请重试'}`)
    }
  }

  async function onToggleSyncEnabled() {
    const next = !syncEnabled
    setSyncEnabled(next)
    try {
      const r = await fetch(`${API}/api/config`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ syncEnabled: next }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存失败')
      if (typeof data.syncEnabled === 'boolean') setSyncEnabled(data.syncEnabled)
      setToast(next ? '已开启跨设备同步' : '已关闭跨设备同步')
      refreshSyncStatus()
    } catch (e: any) {
      setSyncEnabled(!next)
      setToast(`保存失败：${e?.message || '请重试'}`)
    }
  }

  async function saveSafeConfig(patch: Record<string, unknown>, okText: string) {
    try {
      const r = await fetch(`${API}/api/config`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(patch),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存失败')
      applyConfig(data)
      setToast(okText)
    } catch (e: any) {
      setToast(`保存失败：${e?.message || '请重试'}`)
      refreshConfig()
    }
  }

  function onToggleSubtitleOption(key: 'subtitleStroke' | 'subtitleBg') {
    const next = key === 'subtitleStroke' ? !subtitleStroke : !subtitleBg
    if (key === 'subtitleStroke') setSubtitleStroke(next)
    else setSubtitleBg(next)
    saveSafeConfig({ [key]: next }, next ? '字幕样式已开启' : '字幕样式已关闭')
  }

  function onConfigImported() {
    refreshConfig()
    refreshHistory()
    refreshSyncStatus()
    refreshTasks()
  }

  async function onSyncDiscover() {
    if (syncBusy) return
    setSyncBusy('discover')
    setSyncError('')
    try {
      const host = syncHost.trim()
      const r = await fetch(`${API}/api/sync/discover`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(host ? { host } : {}),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '发现设备失败')
      const list: SyncDevice[] = Array.isArray(data.devices) ? data.devices : []
      setSyncDevices(list)
      if (data.error) {
        setSyncError(String(data.error))
      } else {
        setSyncError('')
        setToast(`发现 ${list.length} 台设备`)
      }
      refreshSyncStatus()
    } catch (e: any) {
      setSyncError(e?.message || '发现设备失败')
      setToast(`发现失败：${e?.message || '请重试'}`)
    } finally {
      setSyncBusy('')
    }
  }

  async function onSyncPair(deviceId?: string, host?: string) {
    if (syncBusy) return
    if (!syncEnabled) {
      setToast('同步已关闭，请先开启')
      return
    }
    const targetHost = (host || '').trim()
    if (!deviceId && !targetHost) {
      setToast('请先发现设备或输入对方 IP')
      return
    }
    setSyncBusy('pair')
    setSyncError('')
    try {
      const payload = deviceId ? { deviceId } : { host: targetHost }
      const r = await fetch(`${API}/api/sync/pair`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      })
      const data = await readJson(r)
      if (data?.status) applySyncStatus(data.status)
      if (!r.ok) throw new Error(data?.detail || '配对失败')
      setToast(data.message || '已配对并完成同步')
      setSyncError('')
      setSyncHost('')
      await Promise.all([refreshConfig(), Promise.resolve(refreshHistory()), refreshSyncStatus()])
    } catch (e: any) {
      setSyncError(e?.message || '配对失败')
      setToast(`配对失败：${e?.message || '请重试'}`)
      refreshSyncStatus()
    } finally {
      setSyncBusy('')
    }
  }

  async function onSyncRun(deviceId?: string) {
    if (syncBusy) return
    if (!syncEnabled) {
      setToast('同步已关闭，请先开启')
      return
    }
    setSyncBusy('run')
    setSyncError('')
    try {
      const payload: any = {}
      if (deviceId) payload.deviceId = deviceId
      else if (syncHost.trim()) payload.host = syncHost.trim()
      const r = await fetch(`${API}/api/sync/run`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      })
      const data = await readJson(r)
      if (data?.status) applySyncStatus(data.status)
      if (!r.ok) throw new Error(data?.detail || '同步失败')
      setToast(data.message || '同步完成')
      setSyncError('')
      await Promise.all([refreshConfig(), Promise.resolve(refreshHistory()), refreshSyncStatus()])
    } catch (e: any) {
      setSyncError(e?.message || '同步失败')
      setToast(`同步失败：${e?.message || '请重试'}`)
      refreshSyncStatus()
    } finally {
      setSyncBusy('')
    }
  }

  async function onSyncUnpair() {
    if (syncBusy) return
    setSyncBusy('unpair')
    try {
      const r = await fetch(`${API}/api/sync/unpair`, { method: 'POST' })
      const data = await readJson(r)
      if (data?.status) applySyncStatus(data.status)
      if (!r.ok) throw new Error(data?.detail || '断开失败')
      setToast('已断开同步配对')
      setSyncError('')
      refreshSyncStatus()
    } catch (e: any) {
      setSyncError(e?.message || '断开失败')
      setToast(`断开失败：${e?.message || '请重试'}`)
    } finally {
      setSyncBusy('')
    }
  }

  function syncDeviceKind(kind: string) {
    if (kind === 'android') return '手机'
    if (kind === 'web') return '网页'
    if (kind === 'pc' || kind === 'desktop') return '电脑'
    return '设备'
  }

  async function onToggleFavorite(entry: HistoryEntry) {
    setHistory(prev => prev.map(h => (h.url === entry.url ? { ...h, favorite: !h.favorite } : h)))
    try {
      const r = await fetch(`${API}/api/history/favorite`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ url: entry.url }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '操作失败')
      if (typeof data.favorite === 'boolean') {
        setHistory(prev => prev.map(h => (h.url === entry.url ? { ...h, favorite: data.favorite } : h)))
      }
    } catch (e: any) {
      setToast(`操作失败：${e?.message || '请重试'}`)
      refreshHistory()
    }
  }

  async function onRemoveHistory(entry: HistoryEntry) {
    setHistory(prev => prev.filter(h => h.url !== entry.url))
    try {
      const r = await fetch(`${API}/api/history/remove`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ url: entry.url }),
      })
      if (!r.ok) throw new Error('删除失败')
    } catch (e: any) {
      setToast(`删除失败：${e?.message || '请重试'}`)
      refreshHistory()
    }
  }

  async function onClearHistory() {
    if (!history.length) return
    if (!window.confirm('确定清空全部解析历史吗？')) return
    try {
      const r = await fetch(`${API}/api/history/clear`, { method: 'POST' })
      if (!r.ok) throw new Error('清空失败')
      setHistory([])
      setToast('已清空解析历史')
    } catch (e: any) {
      setToast(`清空失败：${e?.message || '请重试'}`)
      refreshHistory()
    }
  }

  async function onClearUnfavorited() {
    if (!history.some(h => !h.favorite)) {
      setToast('没有未收藏的历史记录')
      return
    }
    if (!window.confirm('确定清除所有未收藏的历史记录吗？')) return
    try {
      const r = await fetch(`${API}/api/history/clear-unfavorited`, { method: 'POST' })
      if (!r.ok) throw new Error('操作失败')
      setToast('已清除未收藏的历史记录')
    } catch (e: any) {
      setToast(`操作失败：${e?.message || '请重试'}`)
    }
    refreshHistory()
  }

  function onExportHistory() {
    if (!history.length) {
      setToast('暂无可导出的历史记录')
      return
    }
    const a = document.createElement('a')
    a.href = `${API}/api/history/export`
    a.download = ''
    document.body.appendChild(a)
    a.click()
    a.remove()
    setToast('正在导出 CSV…')
  }

  function openLink(target: string) {
    if (target) window.open(target, '_blank', 'noopener,noreferrer')
  }

  function rowKey(f: Format) {
    return `${tab}|${f.formatId}|${f.quality}`
  }

  function taskStatusText(t: Task): string {
    if (t.status === 'queued') return t.queuePosition ? `排队中 · 第 ${t.queuePosition} 位` : '排队中'
    if (t.status === 'running') {
      const sp = fmtSpeed(t.speed)
      return `${t.progress.toFixed(0)}%${sp ? ` · ${sp}` : ''}${t.eta ? ` · 剩余 ${t.eta}` : ''}`
    }
    if (t.status === 'paused') return `已暂停 · ${t.progress.toFixed(0)}%`
    if (t.status === 'done') return '已完成'
    return t.error || '失败'
  }

  const filteredHistory = history.filter(h => {
    if (favoriteOnly && !h.favorite) return false
    const q = historyQuery.trim().toLowerCase()
    if (!q) return true
    return [h.title, h.url, h.uploader, h.source].some(v => (v || '').toLowerCase().includes(q))
  })

  const lists: { key: typeof tab; label: string; data: Format[] }[] = [
    { key: 'videos', label: `视频 ${result?.videos.length ? `(${result.videos.length})` : ''}`, data: result?.videos || [] },
    { key: 'audios', label: `音频 ${result?.audios.length ? `(${result.audios.length})` : ''}`, data: result?.audios || [] },
    { key: 'images', label: `图片 ${result?.images.length ? `(${result.images.length})` : ''}`, data: result?.images || [] },
  ]
  const selectedPlaylistCount = playlistChecked.filter(Boolean).length
  const selectedSubtitleCount = subtitleChecked.filter(Boolean).length
  const canFetchSubtitles = !!result && ((result.subtitles?.length ?? 0) > 0
    || (result.source || '').toLowerCase().includes('bili'))
  const selectedBatchCount = batchLinks.filter((_, i) => batchChecked[i] ?? true).length
  const activeTaskCount = tasks.filter(
    t => !t.ephemeral && (t.status === 'running' || t.status === 'queued' || t.status === 'paused'),
  ).length
  const hasAnyFormat = !!result && (
    result.videos.length > 0 || result.audios.length > 0 || result.images.length > 0
  )

  return (
    <div
      className={`shell ${dragging ? 'is-dragging' : ''}`}
      onDragEnter={onDragEnter}
      onDragOver={onDragOver}
      onDragLeave={onDragLeave}
      onDrop={onDrop}
    >
      <header className="topbar">
        <div className="brand" onClick={() => setPage('home')} style={{ cursor: 'pointer' }}>
          <span className="brand-mark">V</span>
          <span className="brand-name">VSP 解析</span>
        </div>
        <div className="topbar-actions">
          {!online && <span className="net-chip offline">离线</span>}
          {activeTaskCount > 0 && (
            <button className="queue-chip" onClick={() => setPage('me')} title="查看下载队列">
              {Icon.queue}
              <span>下载中 {activeTaskCount}</span>
            </button>
          )}
          <button className="icon-btn desktop-only" onClick={() => setPage('me')} title="我的">
            {Icon.user}
          </button>
        </div>
      </header>

      {!online && (
        <div className="offline-banner">
          离线模式：已缓存页面仍可查看，解析、字幕与下载需要恢复网络
        </div>
      )}

      {page === 'home' && (
        <main className="main">
          <section className="search">
            <input
              className="url-input"
              placeholder="粘贴视频 / 图片 / 音频页面链接，或直接粘贴多条链接"
              value={url}
              onChange={e => setUrl(e.target.value)}
              onPaste={onUrlPaste}
              onKeyDown={e => { if (e.key === 'Enter' && url.trim()) onParse() }}
            />
            <button className="primary-btn parse-btn" onClick={onParse} disabled={parsing || !url.trim()}>
              {parsing ? '解析中…' : '解析'}
            </button>
            <button
              className="ghost-btn quick-queue-btn"
              onClick={onQuickQueue}
              disabled={quickQueueing || (!url.trim() && selectedBatchCount === 0)}
              title="不挑选格式，按最佳画质（自动展开合集/频道）立即加入下载队列"
            >
              {Icon.bolt}
              <span>{quickQueueing ? '入队中…' : '一键入队'}</span>
            </button>
          </section>
          <div className="search-tools">
            <button className="link-btn" onClick={() => setPasteOpen(true)}>批量粘贴</button>
            <span className="search-tip">可把链接、分享文本或 txt / url / m3u 列表拖到页面任意位置</span>
          </div>

          {error && <section className="error">{error}</section>}

          {batchLinks.length > 0 && (
            <section className="playlist-panel batch-panel" id="batch-panel">
              <div className="playlist-head">
                <span className="playlist-title">
                  批量链接 <span className="me-count">{batchLinks.length}</span>
                </span>
                <div className="toolbar">
                  <button className="ghost-btn small" onClick={() => setBatchChecked(batchLinks.map(() => true))}>全选</button>
                  <button className="ghost-btn small" onClick={() => setBatchChecked(batchLinks.map(() => false))}>全不选</button>
                  <button
                    className="ghost-btn small"
                    onClick={() => { setBatchLinks([]); setBatchChecked([]) }}
                  >
                    清空
                  </button>
                </div>
              </div>
              <div className="playlist-list">
                {batchLinks.map((link, i) => (
                  <div className="playlist-row batch-row" key={`${link}-${i}`}>
                    <input
                      type="checkbox"
                      checked={batchChecked[i] ?? true}
                      onChange={() => toggleBatchItem(i)}
                    />
                    <span className="playlist-index">{i + 1}</span>
                    <span className="playlist-name" title={link}>{link}</span>
                    <div className="batch-row-actions">
                      <button className="tiny-btn" onClick={() => onParseBatchItem(link)}>解析</button>
                      <button className="task-action" onClick={() => removeBatchItem(i)} title="移除">
                        {Icon.close}
                      </button>
                    </div>
                  </div>
                ))}
              </div>
              <div className="playlist-foot">
                <span className="playlist-count">已选择 {selectedBatchCount} / {batchLinks.length}</span>
                <div className="toolbar">
                  <button
                    className="ghost-btn small"
                    disabled={selectedBatchCount === 0 || parsing}
                    onClick={onParseSelectedBatch}
                  >
                    解析首个
                  </button>
                  <button
                    className="primary-btn small"
                    disabled={selectedBatchCount === 0 || quickQueueing}
                    onClick={onQueueSelectedBatch}
                  >
                    {quickQueueing ? '入队中…' : `一键入队 (${selectedBatchCount})`}
                  </button>
                </div>
              </div>
            </section>
          )}

          {result && (
            <section className="result">
              <div className="meta">
                {result.thumbnail && (
                  <div className="thumb">
                    <img src={proxyUrl(result.thumbnail, result.webpageUrl)} alt="" />
                  </div>
                )}
                <div className="meta-text">
                  <h1 className="title">{result.title}</h1>
                  <div className="meta-row">
                    {result.uploader && <span className="chip">{result.uploader}</span>}
                    {result.duration > 0 && <span className="chip">{fmtDuration(result.duration)}</span>}
                    {(result.playlistCount ?? 0) > 1 && <span className="chip">合集 · {result.playlistCount} 条</span>}
                    {(result.pageCount ?? 0) > 1 && <span className="chip">多 P · {result.pageCount} P</span>}
                  </div>
                  {result.description && <p className="desc">{result.description}</p>}
                </div>
              </div>

              <div className="playlist-toolbar">
                <button
                  className="primary-btn small quick-download-best"
                  onClick={onQuickDownloadBest}
                  disabled={!hasAnyFormat}
                  title="自动选择最高画质并加入下载队列"
                >
                  {Icon.bolt}
                  <span>一键入队最佳画质</span>
                </button>
                <button className="ghost-btn small" onClick={onLoadPlaylist} disabled={playlistLoading}>
                  {playlistLoading ? '正在读取合集…' : '合集 / 频道选条目'}
                </button>
                <span className="playlist-hint">支持播放列表、合集、频道主页与 B 站多 P，可勾选后批量入队</span>
              </div>

              {playlistItems && (
                <div className="playlist-panel">
                  <div className="playlist-head">
                    <span className="playlist-title">合集条目 <span className="me-count">{playlistItems.length}</span></span>
                    <div className="toolbar">
                      <button className="ghost-btn small" onClick={() => setAllPlaylist(true)}>全选</button>
                      <button className="ghost-btn small" onClick={() => setAllPlaylist(false)}>全不选</button>
                      <button
                        className="ghost-btn small"
                        onClick={() => { setPlaylistItems(null); setPlaylistChecked([]) }}
                      >
                        收起
                      </button>
                    </div>
                  </div>
                  {playlistItems.length === 0 ? (
                    <div className="empty">没有可选择的条目</div>
                  ) : (
                    <div className="playlist-list">
                      {playlistItems.map((it, i) => (
                        <label className="playlist-row" key={`${it.url}-${i}`}>
                          <input
                            type="checkbox"
                            checked={playlistChecked[i] ?? true}
                            onChange={() => togglePlaylistItem(i)}
                          />
                          <span className="playlist-index">{i + 1}</span>
                          <span className="playlist-name" title={it.title || it.url}>{it.title || it.url}</span>
                        </label>
                      ))}
                    </div>
                  )}
                  {playlistItems.length > 0 && (
                    <div className="playlist-foot">
                      <span className="playlist-count">已选择 {selectedPlaylistCount} / {playlistItems.length}</span>
                      <button
                        className="primary-btn small"
                        disabled={selectedPlaylistCount === 0 || playlistAdding}
                        onClick={onAddSelectedPlaylist}
                      >
                        {playlistAdding ? '加入中…' : `加入所选 (${selectedPlaylistCount})`}
                      </button>
                    </div>
                  )}
                </div>
              )}

              {canFetchSubtitles && (
                <div className="playlist-toolbar subtitle-toolbar">
                  <button className="ghost-btn small" onClick={onLoadSubtitles} disabled={subtitleLoading}>
                    {subtitleLoading ? '正在读取在线字幕…' : '在线字幕'}
                  </button>
                  <span className="playlist-hint">
                    选择站点字幕语言保存到下载目录（与视频同名自动加载）·
                    {autoSubtitles ? '随视频自动保存已开启' : '随视频自动保存已关闭'}
                  </span>
                </div>
              )}

              {subtitleItems && (
                <div className="playlist-panel subtitle-panel">
                  <div className="playlist-head">
                    <span className="playlist-title">在线字幕 <span className="me-count">{subtitleItems.length}</span></span>
                    <div className="toolbar">
                      <button className="ghost-btn small" onClick={() => setAllSubtitles(true)}>全选</button>
                      <button className="ghost-btn small" onClick={() => setAllSubtitles(false)}>全不选</button>
                      <button
                        className="ghost-btn small"
                        onClick={() => { setSubtitleItems(null); setSubtitleChecked([]) }}
                      >
                        收起
                      </button>
                    </div>
                  </div>
                  {subtitleItems.length === 0 ? (
                    <div className="empty">该站点没有可用字幕</div>
                  ) : (
                    <div className="playlist-list">
                      {subtitleItems.map((it, i) => (
                        <label className="playlist-row" key={`${it.code}-${i}`}>
                          <input
                            type="checkbox"
                            checked={subtitleChecked[i] ?? false}
                            onChange={() => toggleSubtitleItem(i)}
                          />
                          <span className="playlist-index">{i + 1}</span>
                          <span className="playlist-name">
                            {(it.name || it.code || '自动选择')}{it.auto ? '（自动生成）' : ''}
                            {it.code ? ` · ${it.code}` : ''}
                          </span>
                        </label>
                      ))}
                    </div>
                  )}
                  {subtitleItems.length > 0 && (
                    <div className="playlist-foot">
                      <span className="playlist-count">已选择 {selectedSubtitleCount} / {subtitleItems.length}</span>
                      <button
                        className="primary-btn small"
                        disabled={selectedSubtitleCount === 0 || subtitleDownloading}
                        onClick={onDownloadSelectedSubtitles}
                      >
                        {subtitleDownloading ? '下载中…' : `下载所选 (${selectedSubtitleCount})`}
                      </button>
                    </div>
                  )}
                </div>
              )}

              <div className="tabs">
                {lists.map(t => (
                  <button key={t.key} className={`tab ${tab === t.key ? 'active' : ''}`} onClick={() => setTab(t.key)}>
                    {t.label}
                  </button>
                ))}
              </div>

              <div className="format-list">
                {lists.find(l => l.key === tab)!.data.length === 0 && (
                  <div className="empty">该分类下无可用格式</div>
                )}
                {lists.find(l => l.key === tab)!.data.map((f, i) => {
                  const taskId = rowTasks[rowKey(f)]
                  const rowTask = taskId ? tasks.find(t => t.taskId === taskId) : undefined
                  const activeRowTask = !!rowTask && (rowTask.status === 'running' || rowTask.status === 'queued' || rowTask.status === 'paused')
                  return (
                    <div className="format-row" key={f.formatId + i}>
                      <div className="f-quality">{f.quality}</div>
                      <div className="f-meta">
                        <span className="f-ext">{f.container}</span>
                        {f.vcodec && <span className="f-codec">{f.vcodec.split('.')[0]}</span>}
                        {f.acodec && <span className="f-codec">{f.acodec.split('.')[0]}</span>}
                        {f.bitrate > 0 && <span className="f-codec">{Math.round(f.bitrate)}k</span>}
                        {rowTask && (
                          <span className={`row-state ${rowTask.status}`}>
                            {rowTask.status === 'running' &&
                              `${rowTask.progress.toFixed(0)}%${fmtSpeed(rowTask.speed) ? ' · ' + fmtSpeed(rowTask.speed) : ''}`}
                            {rowTask.status === 'queued' && '排队中'}
                            {rowTask.status === 'paused' && '已暂停'}
                            {rowTask.status === 'done' && '已存入下载目录'}
                            {rowTask.status === 'error' && (rowTask.error || '失败')}
                          </span>
                        )}
                      </div>
                      <div className="f-size">{f.size}</div>
                      <div className="f-actions">
                        {rowTask && activeRowTask ? (
                          <button className="ghost-btn" onClick={() => onCancelTask(rowTask.taskId)}>取消</button>
                        ) : (
                          <button className="ghost-btn" onClick={() => onPreview(f, tab)}>预览</button>
                        )}
                        {rowTask && (rowTask.status === 'done' || rowTask.status === 'error') ? (
                          <button className="ghost-btn" onClick={() => onDeleteTask(rowTask.taskId)}>删除</button>
                        ) : rowTask && activeRowTask ? (
                          <button className="primary-btn small" disabled>
                            {rowTask.status === 'queued' ? '排队中' : rowTask.status === 'paused' ? '已暂停' : '下载中'}
                          </button>
                        ) : (
                          <button
                            className="primary-btn small"
                            onClick={() => onDownload(f, tab === 'videos' ? 'video' : tab === 'audios' ? 'audio' : 'image')}
                          >
                            下载
                          </button>
                        )}
                      </div>
                      {rowTask && activeRowTask && (
                        <div className="row-bar">
                          <div
                            className="row-bar-fill"
                            style={{ width: `${rowTask.status === 'queued' ? 0 : Math.max(1, rowTask.progress)}%` }}
                          />
                        </div>
                      )}
                    </div>
                  )
                })}
              </div>
            </section>
          )}

          <section className="history-section">
            <div className="section-head">
              <h2 className="me-title">解析历史 <span className="me-count">{history.length}</span></h2>
              <div className="toolbar">
                <button
                  className={`ghost-btn small ${favoriteOnly ? 'active' : ''}`}
                  onClick={() => setFavoriteOnly(v => !v)}
                  aria-pressed={favoriteOnly}
                >
                  仅看收藏
                </button>
                <button className="ghost-btn small" onClick={onExportHistory} disabled={!history.length}>
                  导出 CSV
                </button>
                <button
                  className="ghost-btn small"
                  onClick={onClearUnfavorited}
                  disabled={!history.some(h => !h.favorite)}
                >
                  清空未收藏
                </button>
                <button className="ghost-btn small" onClick={onClearHistory} disabled={!history.length}>
                  清空全部
                </button>
              </div>
            </div>
            {history.length > 0 && (
              <div className="history-tools">
                <input
                  className="url-input slim"
                  placeholder="搜索标题、链接、作者或站点"
                  value={historyQuery}
                  onChange={e => setHistoryQuery(e.target.value)}
                />
              </div>
            )}
            {history.length === 0 && (
              <div className="empty history-empty">暂无解析历史，解析过的链接会自动记录在这里</div>
            )}
            {history.length > 0 && filteredHistory.length === 0 && (
              <div className="empty history-empty">没有匹配的历史记录</div>
            )}
            {filteredHistory.length > 0 && (
              <div className="history-list">
                {filteredHistory.map(h => (
                  <div className="history-row" key={h.url}>
                    <button className="history-main" onClick={() => onUseHistory(h)} title="重新解析">
                      <span className="history-title">{h.title || h.url}</span>
                      <span className="history-meta">
                        {h.uploader && <span>{h.uploader}</span>}
                        {h.source && <span>{h.source}</span>}
                        <span>{fmtHistoryTime(h.time)}</span>
                      </span>
                    </button>
                    <div className="history-actions">
                      <button
                        className={`star-btn ${h.favorite ? 'on' : ''}`}
                        onClick={() => onToggleFavorite(h)}
                        title={h.favorite ? '取消收藏' : '收藏'}
                      >
                        {h.favorite ? '★' : '☆'}
                      </button>
                      <button className="task-action" onClick={() => onRemoveHistory(h)} title="删除记录">
                        {Icon.trash}
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </section>
        </main>
      )}

      {page === 'me' && (
        <main className="main me-page">
          <section className="me-head">
            <div className="me-avatar">{Icon.user}</div>
            <div>
              <div className="me-name">本地用户</div>
              <div className="me-subtitle">VSP 解析 {androidTag || '加载中…'}</div>
            </div>
          </section>

          <section className="me-section">
            <div className="section-head">
              <h2 className="me-title">下载队列 <span className="me-count">{tasks.length}</span></h2>
              <div className="toolbar">
                <button
                  className="ghost-btn small"
                  disabled={!tasks.some(t => !t.ephemeral && t.status === 'error' && t.error !== '已取消')}
                  onClick={onRetryFailed}
                >
                  重试失败
                </button>
                <button
                  className="ghost-btn small"
                  disabled={!tasks.some(t => t.status === 'done' || t.status === 'error')}
                  onClick={onClearFinished}
                >
                  清理已结束
                </button>
              </div>
            </div>
            {tasks.length === 0 && <div className="empty">暂无下载任务</div>}
            {tasks.map(t => (
              <div className="task" key={t.taskId}>
                <div className="task-info">
                  <span className="task-title" title={t.title}>{t.title || t.url}</span>
                  <span className={`task-status ${t.status}`}>{taskStatusText(t)}</span>
                </div>
                <div className="task-bar-row">
                  <div className="bar">
                    <div
                      className={`bar-fill ${t.status}`}
                      style={{
                        width: `${t.status === 'done' ? 100 : t.status === 'queued' ? 0 : Math.max(0, Math.min(100, t.progress))}%`,
                      }}
                    />
                  </div>
                  <div className="task-actions">
                    {t.status === 'queued' && (
                      <>
                        <button className="tiny-btn" disabled={!t.canMoveUp} onClick={() => onMoveTask(t.taskId, -1)} title="上移">↑</button>
                        <button className="tiny-btn" disabled={!t.canMoveDown} onClick={() => onMoveTask(t.taskId, 1)} title="下移">↓</button>
                        <button className="tiny-btn" onClick={() => onCancelTask(t.taskId)}>取消</button>
                      </>
                    )}
                    {t.status === 'running' && (
                      <>
                        {t.canPause !== false && <button className="tiny-btn" onClick={() => onPauseTask(t.taskId)}>暂停</button>}
                        <button className="tiny-btn" onClick={() => onCancelTask(t.taskId)}>取消</button>
                      </>
                    )}
                    {t.status === 'paused' && (
                      <>
                        <button className="tiny-btn" onClick={() => onResumeTask(t.taskId)}>继续</button>
                        <button className="tiny-btn" onClick={() => onCancelTask(t.taskId)}>取消</button>
                      </>
                    )}
                    {t.status === 'error' && (
                      <>
                        {!t.ephemeral && <button className="tiny-btn" onClick={() => onRetryTask(t.taskId)}>重试</button>}
                        <button className="task-action" onClick={() => onDeleteTask(t.taskId)} title="删除任务及文件">
                          {Icon.trash}
                        </button>
                      </>
                    )}
                    {t.status === 'done' && (
                      <button className="task-action" onClick={() => onDeleteTask(t.taskId)} title="删除任务及文件">
                        {Icon.trash}
                      </button>
                    )}
                  </div>
                </div>
              </div>
            ))}
          </section>

          <section className="me-section">
            <h2 className="me-title">设置</h2>
            <div className="setting-row" onClick={onToggleTheme}>
              <span className="setting-icon">{dark ? Icon.moon : Icon.sun}</span>
              <span className="setting-label">外观</span>
              <span className="setting-value">{dark ? '深色' : '浅色'}</span>
            </div>
            <div className="setting-row static">
              <span className="setting-icon">{Icon.subtitle}</span>
              <span className="setting-label">主题色</span>
              <select
                className="setting-select"
                value={accentTheme}
                onChange={e => onAccentChange(e.target.value)}
                aria-label="主题色"
              >
                <option value="amber">琥珀黄</option>
                <option value="pink">樱花粉</option>
              </select>
            </div>
            <div className="setting-row" onClick={() => fetch('/api/open-folder')}>
              <span className="setting-icon">{Icon.folder}</span>
              <span className="setting-label">下载目录</span>
              <span className="setting-value path">{saveDir || '打开'}</span>
            </div>
            <div className="setting-row static">
              <span className="setting-icon">{Icon.concurrent}</span>
              <span className="setting-label">同时下载数</span>
              <select
                className="setting-select"
                value={maxConcurrent}
                onChange={e => onConcurrencyChange(e.target.value)}
                aria-label="同时下载数"
              >
                {[1, 2, 3, 4, 5, 6].map(n => (
                  <option key={n} value={n}>{n} 个</option>
                ))}
              </select>
            </div>
            <div className="setting-row" onClick={onToggleAutoSubtitles}>
              <span className="setting-icon">{Icon.subtitle}</span>
              <span className="setting-label">随视频自动保存字幕</span>
              <span className="setting-value">{autoSubtitles ? '已开启' : '已关闭'}</span>
            </div>
            <div className="setting-row static">
              <span className="setting-label">文件命名模板</span>
              <input
                className="sync-input setting-input"
                value={nameTemplate}
                onChange={e => setNameTemplate(e.target.value)}
                onBlur={() => saveSafeConfig({ nameTemplate }, '命名模板已保存')}
                onKeyDown={e => { if (e.key === 'Enter') (e.target as HTMLInputElement).blur() }}
                aria-label="文件命名模板"
              />
            </div>
            <div className="setting-row static">
              <span className="setting-label">解析缓存（秒）</span>
              <input
                className="sync-input setting-input compact"
                type="number"
                min={0}
                max={86400}
                step={60}
                value={parseTtlSeconds}
                onChange={e => { const n = Number(e.target.value); if (Number.isFinite(n)) setParseTtlSeconds(n) }}
                onBlur={() => saveSafeConfig({ parseTtlSeconds }, '解析缓存已保存')}
                aria-label="解析缓存秒数"
              />
            </div>
            <div className="setting-row static">
              <span className="setting-label">字幕延迟（毫秒）</span>
              <input
                className="sync-input setting-input compact"
                type="number"
                min={-30000}
                max={30000}
                step={100}
                value={subtitleDelayMs}
                onChange={e => { const n = Number(e.target.value); if (Number.isFinite(n)) setSubtitleDelayMs(n) }}
                onBlur={() => saveSafeConfig({ subtitleDelayMs }, '字幕延迟已保存')}
                aria-label="字幕延迟毫秒"
              />
            </div>
            <div className="setting-row static">
              <span className="setting-label">字幕字号（%）</span>
              <input
                className="sync-input setting-input compact"
                type="number"
                min={70}
                max={180}
                step={5}
                value={subtitleFontScalePct}
                onChange={e => { const n = Number(e.target.value); if (Number.isFinite(n)) setSubtitleFontScalePct(n) }}
                onBlur={() => saveSafeConfig({ subtitleFontScalePct }, '字幕字号已保存')}
                aria-label="字幕字号百分比"
              />
            </div>
            <div className="setting-row" onClick={() => onToggleSubtitleOption('subtitleStroke')}>
              <span className="setting-label">字幕描边</span>
              <span className="setting-value">{subtitleStroke ? '已开启' : '已关闭'}</span>
            </div>
            <div className="setting-row" onClick={() => onToggleSubtitleOption('subtitleBg')}>
              <span className="setting-label">字幕半透明底</span>
              <span className="setting-value">{subtitleBg ? '已开启' : '已关闭'}</span>
            </div>
            <div className="setting-row static">
              <span className="setting-label">字幕底部位置（%）</span>
              <input
                className="sync-input setting-input compact"
                type="number"
                min={0}
                max={100}
                step={1}
                value={subtitleBottomPct}
                onChange={e => { const n = Number(e.target.value); if (Number.isFinite(n)) setSubtitleBottomPct(n) }}
                onBlur={() => saveSafeConfig({ subtitleBottomPct }, '字幕位置已保存')}
                aria-label="字幕底部位置百分比"
              />
            </div>
            <div className="setting-row static">
              <span className="setting-label">播放队列模式</span>
              <select
                className="setting-select"
                value={queueMode}
                onChange={e => {
                  const next = Number(e.target.value)
                  setQueueMode(next)
                  saveSafeConfig({ queueMode: next }, '播放队列模式已保存')
                }}
                aria-label="播放队列模式"
              >
                <option value={0}>顺序播完停止</option>
                <option value={1}>列表循环</option>
                <option value={2}>单曲循环</option>
              </select>
            </div>
            {!isStandalone && (
              <div className="setting-row" onClick={onInstallClick}>
                <span className="setting-icon">{Icon.install}</span>
                <span className="setting-label">安装到主屏幕（PWA）</span>
                <span className="setting-value">{installPrompt ? '点此安装' : '查看方法'}</span>
              </div>
            )}
          </section>

          <MeNetworkPanel
            setToast={setToast}
            iconBolt={Icon.bolt}
            iconClose={Icon.close}
            onConfigImported={onConfigImported}
          />

          <section className="me-section">
            <div className="section-head">
              <h2 className="me-title">跨设备同步</h2>
              <div className="toolbar">
                <button
                  className="ghost-btn small"
                  disabled={!!syncBusy || !syncEnabled}
                  onClick={onSyncDiscover}
                >
                  {syncBusy === 'discover' ? '搜索中…' : '发现设备'}
                </button>
              </div>
            </div>
            <div className="setting-row" onClick={onToggleSyncEnabled}>
              <span className="setting-icon">{Icon.sync}</span>
              <span className="setting-label">同步历史、收藏与安全设置</span>
              <span className="setting-value">{syncEnabled ? '已开启' : '已关闭'}</span>
            </div>
            <div className="sync-card">
              <div className="sync-hint">
                Web 端只主动连接附近设备；同步解析历史、收藏、安全设置（主题、命名模板、解析缓存、字幕样式、队列模式）、
                播放进度、订阅与定时任务；不同步代理、Cookie、令牌、下载路径与通知配置等本机设置。
              </div>
              {syncStatus?.paired ? (
                <div className="sync-paired">
                  <div className="sync-device-main">
                    <div className="sync-device-name">已配对：{syncStatus.paired.name}</div>
                    <div className="sync-device-sub">
                      {syncStatus.paired.ip}:{syncStatus.paired.port} · {syncDeviceKind(syncStatus.paired.kind)}
                    </div>
                  </div>
                  <div className="sync-actions">
                    <button
                      className="primary-btn small"
                      disabled={!!syncBusy || !syncEnabled}
                      onClick={() => onSyncRun()}
                    >
                      {syncBusy === 'run' ? '同步中…' : '立即同步'}
                    </button>
                    <button
                      className="ghost-btn small"
                      disabled={!!syncBusy}
                      onClick={onSyncUnpair}
                    >
                      断开
                    </button>
                  </div>
                </div>
              ) : (
                <div className="sync-empty">尚未配对设备：先发现附近设备，或手动输入对方 IP 配对。</div>
              )}
              {syncBusy === 'pair' && (
                <div className="sync-status">配对中，请在对方设备上确认连接申请…</div>
              )}
              {syncBusy === 'run' && <div className="sync-status">正在同步，请稍候…</div>}
              {syncStatus && syncStatus.lastSyncAt > 0 && (
                <div className="sync-status">
                  上次同步：{fmtHistoryTime(new Date(syncStatus.lastSyncAt).toISOString())}
                  {syncStatus.lastMessage ? ` · ${syncStatus.lastMessage}` : ''}
                </div>
              )}
              <div className="sync-manual">
                <input
                  className="sync-input"
                  placeholder="对方 IP，如 192.168.1.20"
                  value={syncHost}
                  onChange={e => setSyncHost(e.target.value)}
                />
                <button
                  className="ghost-btn small"
                  disabled={!!syncBusy || !syncEnabled}
                  onClick={onSyncDiscover}
                >
                  查找此设备
                </button>
                <button
                  className="primary-btn small"
                  disabled={!syncHost.trim() || !!syncBusy || !syncEnabled}
                  onClick={() => onSyncPair(undefined, syncHost)}
                >
                  配对并同步
                </button>
              </div>
              {syncDevices.length > 0 && (
                <div className="sync-device-list">
                  {syncDevices.map(d => (
                    <div className={`sync-device ${d.paired ? 'paired' : ''}`} key={d.id}>
                      <div className="sync-device-main">
                        <div className="sync-device-name">
                          {d.name}{d.paired ? '（已配对）' : ''}
                        </div>
                        <div className="sync-device-sub">
                          {d.ip}:{d.port} · {syncDeviceKind(d.kind)}
                        </div>
                      </div>
                      <button
                        className="ghost-btn small"
                        disabled={!!syncBusy || !syncEnabled}
                        onClick={() => (d.paired ? onSyncRun(d.id) : onSyncPair(d.id))}
                      >
                        {d.paired ? '同步' : '配对'}
                      </button>
                    </div>
                  ))}
                </div>
              )}
              {syncError && <div className="sync-error">{syncError}</div>}
            </div>
          </section>

          <section className="me-section">
            <h2 className="me-title">关于</h2>
            <div className="setting-row">
              <span className="setting-label">当前版本</span>
              <span className="setting-value">
                {androidTag || '—'}{androidVersionCode > 0 ? ` · build ${androidVersionCode}` : ''}
              </span>
            </div>
            <div className="setting-row" onClick={() => openLink(apkUrl)}>
              <span className="setting-label">下载最新 APK</span>
              <span className="setting-value">GitHub Release</span>
            </div>
            <div className="setting-row" onClick={() => openLink(GITEE_RELEASES)}>
              <span className="setting-label">Gitee 发布页</span>
              <span className="setting-value">备用下载</span>
            </div>
            <div className="setting-row" onClick={() => openLink(androidTag ? `${GH_RELEASES}/tag/${androidTag}` : '')}>
              <span className="setting-label">更新说明</span>
              <span className="setting-value">{androidTag || '—'}</span>
            </div>
            <div className="about-note">
              解析历史与下载队列自动保存在本机，支持收藏、搜索、CSV 导出、并发与暂停/继续；
              支持批量粘贴、拖拽导入与一键入队，可安装为 PWA 并离线打开应用外壳；
              与 App 共用解析和下载引擎，版本号取自 version.json。
            </div>
          </section>

          <div className="me-footer">VSP 解析 {androidTag || '—'} · 基于 yt-dlp</div>
        </main>
      )}

      <nav className="mobile-tabbar">
        <button className={`tab-item ${page === 'home' ? 'active' : ''}`} onClick={() => setPage('home')}>
          {Icon.home}<span>首页</span>
        </button>
        <button className={`tab-item ${page === 'me' ? 'active' : ''}`} onClick={() => setPage('me')}>
          {Icon.user}<span>我的</span>
        </button>
      </nav>

      {toast && <div className="toast">{toast}</div>}

      {dragging && (
        <div className="drop-overlay">
          <div className="drop-box">
            <div className="drop-mark">V</div>
            <div className="drop-title">松开导入链接</div>
            <div className="drop-sub">支持网页链接、分享文本、批量链接以及 txt / url / m3u 列表文件</div>
          </div>
        </div>
      )}

      {pasteOpen && (
        <div className="modal" onClick={() => setPasteOpen(false)}>
          <div className="modal-body paste-modal" onClick={e => e.stopPropagation()}>
            <div className="modal-head">
              <span className="modal-title">批量粘贴链接</span>
              <button className="icon-btn modal-close" onClick={() => setPasteOpen(false)} title="关闭">
                {Icon.close}
              </button>
            </div>
            <div className="paste-body">
              <textarea
                className="paste-area"
                autoFocus
                value={pasteText}
                onChange={e => setPasteText(e.target.value)}
                placeholder={'每行一个链接，或直接粘贴含多条链接的分享文本，例如：\nhttps://www.bilibili.com/video/BV...\nhttps://v.douyin.com/...\n\n导入后可逐条解析，也可以一键全部加入下载队列。'}
              />
              <div className="paste-foot">
                <span className="playlist-count">
                  {(() => {
                    const n = extractUrls(pasteText).length
                    return n > 0 ? `已识别 ${n} 条链接` : '等待粘贴链接…'
                  })()}
                </span>
                <div className="toolbar">
                  <button className="ghost-btn small" onClick={() => setPasteOpen(false)}>取消</button>
                  <button
                    className="primary-btn small"
                    disabled={extractUrls(pasteText).length === 0}
                    onClick={onConfirmPaste}
                  >
                    导入链接
                  </button>
                </div>
              </div>
            </div>
          </div>
        </div>
      )}

      {preview && (
        <div className="modal" onClick={() => setPreview(null)}>
          <div className="modal-body" onClick={e => e.stopPropagation()}>
            <div className="modal-head">
              <span className="modal-title">{preview.title}</span>
              <button className="icon-btn modal-close" onClick={() => setPreview(null)} title="关闭">
                {Icon.close}
              </button>
            </div>
            <div className="modal-content">
              {preview.kind === 'videos' && <video src={preview.url} controls autoPlay />}
              {preview.kind === 'audios' && <audio src={preview.url} controls autoPlay />}
              {preview.kind === 'images' && <img src={preview.url} alt="" />}
            </div>
          </div>
        </div>
      )}
    </div>
  )
}

export default App
