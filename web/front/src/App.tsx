import { useEffect, useState } from 'react'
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
    localStorage.setItem('theme', dark ? 'dark' : 'light')
  }, [dark])

  useEffect(() => {
    if (!toast) return
    const t = setTimeout(() => setToast(''), 2500)
    return () => clearTimeout(t)
  }, [toast])

  useEffect(() => {
    fetch(`${API}/api/config`)
      .then(r => r.json())
      .then(d => {
        setSaveDir(d.saveDir || '')
        if (typeof d.maxConcurrentDownloads === 'number') {
          setMaxConcurrent(Math.min(6, Math.max(1, d.maxConcurrentDownloads)))
        }
        if (typeof d.autoSubtitles === 'boolean') setAutoSubtitles(d.autoSubtitles)
        setAndroidVersion(typeof d.androidVersion === 'string' ? d.androidVersion : '')
        setAndroidVersionCode(typeof d.androidVersionCode === 'number' ? d.androidVersionCode : 0)
      })
      .catch(() => {})
  }, [])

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
      setError(e?.message || '解析失败')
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

  return (
    <div className="shell">
      <header className="topbar">
        <div className="brand" onClick={() => setPage('home')} style={{ cursor: 'pointer' }}>
          <span className="brand-mark">V</span>
          <span className="brand-name">VSP 解析</span>
        </div>
        <button className="icon-btn desktop-only" onClick={() => setPage('me')} title="我的">
          {Icon.user}
        </button>
      </header>

      {page === 'home' && (
        <main className="main">
          <section className="search">
            <input
              className="url-input"
              placeholder="粘贴视频 / 图片 / 音频页面链接，回车解析"
              value={url}
              onChange={e => setUrl(e.target.value)}
              onKeyDown={e => { if (e.key === 'Enter' && url.trim()) onParse() }}
            />
            <button className="primary-btn" onClick={onParse} disabled={parsing || !url.trim()}>
              {parsing ? '解析中…' : '解析'}
            </button>
          </section>

          {error && <section className="error">{error}</section>}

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
            <div className="setting-row" onClick={() => setDark(d => !d)}>
              <span className="setting-icon">{dark ? Icon.moon : Icon.sun}</span>
              <span className="setting-label">外观</span>
              <span className="setting-value">{dark ? '深色' : '浅色'}</span>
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
