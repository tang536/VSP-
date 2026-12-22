import { useCallback, useEffect, useRef, useState, type ClipboardEvent, type DragEvent, type SyntheticEvent } from 'react'
import MeNetworkPanel from './MeNetworkPanel.tsx'
import MaintenancePanel from './MaintenancePanel.tsx'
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
  language?: string
}

type ChapterEntry = {
  start: number
  end: number
  title: string
}

type AudioTrackEntry = {
  formatId: string
  label: string
  ext?: string
  language?: string
  bitrate?: number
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
  chapters?: ChapterEntry[]
  audioTracks?: AudioTrackEntry[]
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
  priority?: number
  speedLimitKbps?: number
  nameTemplate?: string
  finalPath?: string
  audioPath?: string
  coverPath?: string
  nfoPath?: string
  m3uPath?: string
  postNotes?: string
  startSec?: number | null
  endSec?: number | null
  splitChapters?: boolean
  outputKind?: 'file' | 'directory' | string
  outputFiles?: string[]
  outputPath?: string
}

type AiConfigState = {
  configured: boolean
  hasKey: boolean
  apiKeyMasked: string
  baseUrl: string
  chatModel: string
  transcribeModel: string
}

type PreviewAiSummary = {
  summary: string
  keyPoints: string[]
  chapters: { start: number; end?: number; title: string }[]
  tags: string[]
  filename?: string
  savedPath?: string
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
  duration?: number
  liveReplay?: boolean
}

type PlaylistChannel = {
  title: string
  uploader: string
  avatar: string
  total: number
  source: string
  url: string
  hasMore: boolean
}

type DanmakuEvent = {
  time: number
  text: string
  mode: number
  color: number
}

type ActiveDanmaku = {
  id: number
  text: string
  color: string
  top: number
  mode: number
  duration: number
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

type PreviewSubtitleCue = {
  start: number
  end: number
  text: string
}

type PreviewItemSource = 'videos' | 'audios' | 'images' | 'playlist'
type PreviewMediaFormat = 'video' | 'audio' | 'image'

type ResolvedPreviewMedia = {
  url: string
  audioUrl: string
  mediaFormat: PreviewMediaFormat
  ext: string
  kind: string
  quality: string
  usedHint: boolean
  streamFallback: boolean
  chapters?: ChapterEntry[]
  audioTracks?: AudioTrackEntry[]
}

type PreviewQueueItem = {
  title: string
  pageUrl: string
  pageTitle: string
  sourceKind: PreviewItemSource
  formatId: string
  hintUrl: string
  quality: string
  uploader: string
  mediaId: string
  source: string
  thumbnail: string
  subtitles: SubtitleOption[]
  duration?: number
  audioFormatId?: string
  chapters?: ChapterEntry[]
  audioTracks?: AudioTrackEntry[]
  resolved?: ResolvedPreviewMedia
}

type PreviewSession = {
  id: number
  items: PreviewQueueItem[]
  index: number
  loading: boolean
  error: string
  url: string
  audioUrl: string
  mediaFormat: PreviewMediaFormat
  playbackKey: number
  canRetryFallback: boolean
  sleepDeadline: number
  stopAfterCurrent: boolean
  notice: string
  subtitleName: string
  subtitleLabel: string
  subtitleLang: string
  subtitleCues: PreviewSubtitleCue[]
  subtitleLoading: boolean
  subtitleError: string
  subtitleText: string
}

function previewQueueModeLabel(mode: number): string {
  if (mode === 1) return '列表循环'
  if (mode === 2) return '单曲循环'
  return '顺序播放'
}

function parseSubtitleClock(value: string): number {
  const v = (value || '').trim().replace(',', '.')
  if (!v) return -1
  const parts = v.split(':')
  if (parts.length < 2 || parts.length > 3) return -1
  const nums = parts.map(p => Number(p.trim()))
  if (nums.some(n => !Number.isFinite(n))) return -1
  const [h, m, s] = parts.length === 3 ? nums : [0, nums[0], nums[1]]
  return Math.max(0, Math.round((h * 3600 + m * 60 + s) * 1000))
}

function splitAssDialogue(body: string, textIndex: number): string[] {
  const fields = body.split(',')
  if (fields.length <= textIndex + 1) return fields
  return [...fields.slice(0, textIndex), fields.slice(textIndex).join(',')]
}

/** 与 Android SubtitleUtil 一致：解析 SRT / VTT / ASS / SSA 为时间轴，延迟与样式由叠加层处理。 */
function parseSubtitleCues(text: string, ext: string): PreviewSubtitleCue[] {
  let source = (text || '').replace(/^\uFEFF/, '').replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  const e = (ext || '').toLowerCase()
  const cues: PreviewSubtitleCue[] = []
  if (e === 'ass' || e === 'ssa' || /\[events\]/i.test(source)) {
    let inEvents = false
    let textIndex = 9
    for (const raw of source.split('\n')) {
      const line = raw.trim()
      if (!line) continue
      if (line.startsWith('[')) {
        inEvents = /^\[events\]$/i.test(line)
        continue
      }
      if (!inEvents) continue
      if (/^format:/i.test(line)) {
        const fields = line.slice(7).split(',')
        const idx = fields.findIndex(f => f.trim().toLowerCase() === 'text')
        if (idx >= 0) textIndex = idx
        continue
      }
      if (!/^dialogue:/i.test(line)) continue
      const body = line.slice(9).trim()
      const fields = splitAssDialogue(body, textIndex)
      if (fields.length <= textIndex) continue
      const start = parseSubtitleClock(fields[1] || '')
      const end = parseSubtitleClock(fields[2] || '')
      if (start < 0 || end <= start) continue
      const content = (fields[textIndex] || '')
        .replace(/\\N/g, '\n')
        .replace(/\\n/g, '\n')
        .replace(/\{[^}]*\}/g, '')
        .trim()
      if (content) cues.push({ start, end, text: content })
    }
  } else {
    for (const block of source.split(/\n\s*\n/)) {
      const lines = block.split('\n')
      const timeLine = lines.findIndex(l => l.includes('-->'))
      if (timeLine < 0) continue
      const line = lines[timeLine].trim()
      const arrow = line.indexOf('-->')
      if (arrow < 0) continue
      const left = line.slice(0, arrow).trim()
      let right = line.slice(arrow + 3).trim()
      const space = right.indexOf(' ')
      if (space > 0) right = right.slice(0, space)
      const start = parseSubtitleClock(left)
      const end = parseSubtitleClock(right)
      if (start < 0 || end <= start) continue
      const content = lines
        .slice(timeLine + 1)
        .map(l => l.replace(/<[^>]+>/g, '').trim())
        .filter(Boolean)
        .join('\n')
      if (content) cues.push({ start, end, text: content })
    }
  }
  cues.sort((a, b) => a.start - b.start)
  return cues
}

function previewSubtitleTextAt(cues: PreviewSubtitleCue[], positionMs: number): string {
  let out = ''
  for (const cue of cues) {
    if (positionMs < cue.start) break
    if (positionMs >= cue.end || !cue.text) continue
    out += (out ? '\n' : '') + cue.text
  }
  return out
}

function inferPreviewMediaFormat(url: string, ext: string, sourceKind: PreviewItemSource): PreviewMediaFormat {
  if (sourceKind === 'images') return 'image'
  if (sourceKind === 'audios') return 'audio'
  if (sourceKind === 'videos') return 'video'
  const tail = (ext || (url.split('?')[0].split('.').pop() || '')).toLowerCase()
  if (['mp3', 'm4a', 'aac', 'ogg', 'opus', 'wav', 'flac', 'wma'].includes(tail)) return 'audio'
  return 'video'
}

function previewSleepLabel(remainingMs: number, stopAfterCurrent: boolean, deadline: number): string {
  if (deadline > 0 && remainingMs > 0) {
    const total = Math.max(0, Math.ceil(remainingMs / 1000))
    const m = Math.floor(total / 60)
    const s = total % 60
    return `将在 ${m}:${String(s).padStart(2, '0')} 后暂停`
  }
  if (stopAfterCurrent) return '播完当前条目后停止'
  return '未设置定时'
}

/** 解析手动输入的片段时间：支持纯秒数或 mm:ss / hh:mm:ss，空字符串返回 null。 */
function parseClipTimeInput(value: string): number | null {
  const raw = (value || '').trim().replace('，', '.').replace(',', '.')
  if (!raw) return null
  if (!raw.includes(':')) {
    const n = Number(raw)
    if (!Number.isFinite(n) || n < 0) throw new Error('时间格式不正确：' + raw)
    return n
  }
  const parts = raw.split(':')
  if (parts.length < 2 || parts.length > 3) throw new Error('时间格式不正确：' + raw)
  const nums = parts.map(p => Number(p.trim()))
  if (nums.some(n => !Number.isFinite(n) || n < 0)) throw new Error('时间格式不正确：' + raw)
  const total = parts.length === 3
    ? nums[0] * 3600 + nums[1] * 60 + nums[2]
    : nums[0] * 60 + nums[1]
  return Math.round(total * 1000) / 1000
}

function srtClock(seconds: number): string {
  const ms = Math.max(0, Math.round((Number(seconds) || 0) * 1000))
  const h = Math.floor(ms / 3600000)
  const m = Math.floor((ms % 3600000) / 60000)
  const s = Math.floor((ms % 60000) / 1000)
  const r = ms % 1000
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')},${String(r).padStart(3, '0')}`
}

function cuesToSrt(cues: PreviewSubtitleCue[]): string {
  const lines: string[] = []
  ;(cues || []).forEach((cue, i) => {
    const start = Math.max(0, Number(cue.start) || 0)
    const end = Math.max(start + 0.05, Number(cue.end) || start + 2)
    lines.push(String(i + 1))
    lines.push(`${srtClock(start)} --> ${srtClock(end)}`)
    lines.push(String(cue.text || '').trim() || '…')
    lines.push('')
  })
  return lines.join('\n')
}

function App() {
  const [url, setUrl] = useState('')
  const [parsing, setParsing] = useState(false)
  const [result, setResult] = useState<ParseResult | null>(null)
  const [error, setError] = useState('')
  const [tab, setTab] = useState<'videos' | 'audios' | 'images'>('videos')
  const [tasks, setTasks] = useState<Task[]>([])
  const [queueTab, setQueueTab] = useState<'queue' | 'done'>('queue')
  const [preview, setPreview] = useState<PreviewSession | null>(null)
  const previewRef = useRef<PreviewSession | null>(null)
  const previewSessionSeq = useRef(0)
  const previewLoadSeq = useRef(0)
  const previewSubtitleSeq = useRef(0)
  const mediaRef = useRef<HTMLMediaElement | null>(null)
  const slaveAudioRef = useRef<HTMLAudioElement | null>(null)
  const subtitleDelayRef = useRef(0)
  const queueModeRef = useRef(0)
  const [sleepRemainingMs, setSleepRemainingMs] = useState(0)
  const mediaActionsRef = useRef({
    play: () => {},
    pause: () => {},
    stop: () => {},
    next: () => {},
    prev: () => {},
    seekBy: (_seconds: number) => {},
    seekTo: (_time: number) => {},
  })
  const setMediaElement = useCallback((el: HTMLVideoElement | HTMLAudioElement | null) => {
    mediaRef.current = el
  }, [])
  const setSlaveAudioElement = useCallback((el: HTMLAudioElement | null) => {
    slaveAudioRef.current = el
  }, [])
  const [dark, setDark] = useState(() => localStorage.getItem('theme') !== 'light')
  const [accentTheme, setAccentTheme] = useState<'amber' | 'pink'>('amber')
  const [lang, setLang] = useState<'zh' | 'en'>(() => {
    try { return localStorage.getItem('vsp.lang') === 'en' ? 'en' : 'zh' } catch { return 'zh' }
  })
  const [liveConnected, setLiveConnected] = useState(false)
  const [previewPosition, setPreviewPosition] = useState(0)
  const previewPositionRef = useRef(0)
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
  const playlistItemsRef = useRef<PlaylistItem[] | null>(null)
  const [playlistChecked, setPlaylistChecked] = useState<boolean[]>([])
  const [playlistLoading, setPlaylistLoading] = useState(false)
  const [playlistLoadingMore, setPlaylistLoadingMore] = useState(false)
  const [playlistAdding, setPlaylistAdding] = useState(false)
  const [playlistChannel, setPlaylistChannel] = useState<PlaylistChannel | null>(null)
  const [playlistHasMore, setPlaylistHasMore] = useState(false)
  const [playlistNextCursor, setPlaylistNextCursor] = useState('')
  const [playlistTarget, setPlaylistTarget] = useState('')
  const [playlistQuery, setPlaylistQuery] = useState('')
  const [playlistSort, setPlaylistSort] = useState<'default' | 'title' | 'duration-desc' | 'duration-asc'>('default')
  const [playlistOnlyNew, setPlaylistOnlyNew] = useState(false)
  // 下载完成后处理（归档 / 转音频 / 封面 / NFO / M3U / 清理临时文件）
  const [postArchiveDir, setPostArchiveDir] = useState('')
  const [postConvertAudio, setPostConvertAudio] = useState(false)
  const [postExtractCover, setPostExtractCover] = useState(false)
  const [postWriteNfo, setPostWriteNfo] = useState(false)
  const [postWriteM3u, setPostWriteM3u] = useState(false)
  const [postCleanupTemp, setPostCleanupTemp] = useState(false)
  // 预览实时弹幕（B 站）：事件列表、显示透明度 / 滚动速度 / 屏蔽词
  const [danmakuEnabled, setDanmakuEnabled] = useState(false)
  const [danmakuLoading, setDanmakuLoading] = useState(false)
  const [danmakuError, setDanmakuError] = useState('')
  const [danmakuCount, setDanmakuCount] = useState(0)
  const [danmakuOpacity, setDanmakuOpacity] = useState(() => {
    const v = Number(localStorage.getItem('vsp.danmakuOpacity'))
    return Number.isFinite(v) && v > 0 ? Math.min(1, Math.max(0.2, v)) : 0.85
  })
  const [danmakuSpeed, setDanmakuSpeed] = useState(() => {
    const v = Number(localStorage.getItem('vsp.danmakuSpeed'))
    return Number.isFinite(v) && v >= 4 ? Math.min(15, Math.max(4, v)) : 8
  })
  const [danmakuBlock, setDanmakuBlock] = useState(() => localStorage.getItem('vsp.danmakuBlock') || '')
  const [danmakuReload, setDanmakuReload] = useState(0)
  const [activeDanmaku, setActiveDanmaku] = useState<ActiveDanmaku[]>([])
  const danmakuEventsRef = useRef<DanmakuEvent[]>([])
  const danmakuLastTimeRef = useRef(0)
  const danmakuSeqRef = useRef(0)
  const danmakuKeyRef = useRef('')
  const resumePendingRef = useRef(0)
  const progressSavedRef = useRef(0)
  // 在线字幕语言列表 / 勾选 / 自动保存设置
  const [subtitleItems, setSubtitleItems] = useState<SubtitleOption[] | null>(null)
  const [subtitleChecked, setSubtitleChecked] = useState<boolean[]>([])
  const [subtitleLoading, setSubtitleLoading] = useState(false)
  const [subtitleDownloading, setSubtitleDownloading] = useState(false)
  const [autoSubtitles, setAutoSubtitles] = useState(true)
  // 片段裁剪 / 按章节拆分下载
  const [clipStart, setClipStart] = useState('')
  const [clipEnd, setClipEnd] = useState('')
  const [splitChapters, setSplitChapters] = useState(false)
  // AI 字幕 / 翻译 / 摘要：配置与预览结果
  const [aiConfig, setAiConfig] = useState<AiConfigState>({
    configured: false,
    hasKey: false,
    apiKeyMasked: '',
    baseUrl: 'https://api.openai.com/v1',
    chatModel: 'gpt-4o-mini',
    transcribeModel: 'whisper-1',
  })
  const [aiBaseUrl, setAiBaseUrl] = useState('https://api.openai.com/v1')
  const [aiApiKey, setAiApiKey] = useState('')
  const [aiChatModel, setAiChatModel] = useState('gpt-4o-mini')
  const [aiTranscribeModel, setAiTranscribeModel] = useState('whisper-1')
  const [aiSaving, setAiSaving] = useState(false)
  const [aiTesting, setAiTesting] = useState(false)
  const [previewAiBusy, setPreviewAiBusy] = useState<'' | 'transcribe' | 'translate' | 'summarize'>('')
  const [previewAiError, setPreviewAiError] = useState('')
  const [previewAiNotice, setPreviewAiNotice] = useState('')
  const [previewAiTargetLang, setPreviewAiTargetLang] = useState('zh-CN')
  const [previewAiBilingual, setPreviewAiBilingual] = useState(true)
  const [previewAiSummary, setPreviewAiSummary] = useState<PreviewAiSummary | null>(null)
  const [previewSubtitleSourceSrt, setPreviewSubtitleSourceSrt] = useState('')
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
  const tr = (zh: string, en: string) => (lang === 'en' ? en : zh)
  const activeQueueTasks = tasks.filter(t => t.status !== 'done')
  const doneQueueTasks = tasks.filter(t => t.status === 'done')
  const visibleQueueTasks = queueTab === 'done' ? doneQueueTasks : activeQueueTasks

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', dark ? 'dark' : 'light')
    document.documentElement.setAttribute('data-accent', accentTheme)
    localStorage.setItem('theme', dark ? 'dark' : 'light')
  }, [dark, accentTheme])

  useEffect(() => {
    document.documentElement.lang = lang === 'en' ? 'en' : 'zh-CN'
    try { localStorage.setItem('vsp.lang', lang) } catch { /* ignore */ }
  }, [lang])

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
    if (typeof d.postArchiveDir === 'string') setPostArchiveDir(d.postArchiveDir)
    if (typeof d.postConvertAudio === 'boolean') setPostConvertAudio(d.postConvertAudio)
    if (typeof d.postExtractCover === 'boolean') setPostExtractCover(d.postExtractCover)
    if (typeof d.postWriteNfo === 'boolean') setPostWriteNfo(d.postWriteNfo)
    if (typeof d.postWriteM3u === 'boolean') setPostWriteM3u(d.postWriteM3u)
    if (typeof d.postCleanupTemp === 'boolean') setPostCleanupTemp(d.postCleanupTemp)
    if (typeof d.androidVersion === 'string') setAndroidVersion(d.androidVersion)
    if (typeof d.androidVersionCode === 'number') setAndroidVersionCode(d.androidVersionCode)
  }

  const refreshConfig = () => {
    return fetch(`${API}/api/config`)
      .then(r => r.json())
      .then(applyConfig)
      .catch(() => {})
  }

  const applyAiConfig = (d: any) => {
    if (!d || typeof d !== 'object') return
    const next: AiConfigState = {
      configured: !!d.configured,
      hasKey: !!d.hasKey,
      apiKeyMasked: String(d.apiKeyMasked || ''),
      baseUrl: String(d.baseUrl || 'https://api.openai.com/v1'),
      chatModel: String(d.chatModel || 'gpt-4o-mini'),
      transcribeModel: String(d.transcribeModel || 'whisper-1'),
    }
    setAiConfig(next)
    setAiBaseUrl(next.baseUrl)
    setAiChatModel(next.chatModel)
    setAiTranscribeModel(next.transcribeModel)
  }

  const refreshAiConfig = () => {
    return fetch(`${API}/api/ai/config`)
      .then(r => r.json())
      .then(applyAiConfig)
      .catch(() => {})
  }

  useEffect(() => {
    refreshConfig()
    refreshAiConfig()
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

  // SSE 实时推送任务快照与订阅摘要；断线自动重连，轮询仍保留作兜底。
  useEffect(() => {
    if (typeof EventSource === 'undefined') return
    let source: EventSource | null = null
    let retryTimer: number | undefined
    let closed = false
    const connect = () => {
      if (closed) return
      try {
        source = new EventSource(`${API}/api/events`)
      } catch {
        return
      }
      source.onopen = () => setLiveConnected(true)
      source.addEventListener('tasks', ev => {
        try {
          const list = JSON.parse((ev as MessageEvent).data)
          if (Array.isArray(list)) setTasks(list as Task[])
        } catch { /* ignore */ }
      })
      source.addEventListener('subscriptions', ev => {
        try {
          const detail = JSON.parse((ev as MessageEvent).data)
          window.dispatchEvent(new CustomEvent('vsp:subscriptions', { detail }))
        } catch { /* ignore */ }
      })
      source.onerror = () => {
        setLiveConnected(false)
        try { source?.close() } catch { /* ignore */ }
        source = null
        if (!closed) retryTimer = window.setTimeout(connect, 5000)
      }
    }
    connect()
    return () => {
      closed = true
      if (retryTimer) window.clearTimeout(retryTimer)
      try { source?.close() } catch { /* ignore */ }
    }
  }, [])

  function onChangeLang(next: 'zh' | 'en') {
    setLang(next)
    try { localStorage.setItem('vsp.lang', next) } catch { /* ignore */ }
  }


  useEffect(() => {
    if (page === 'me') {
      refreshSyncStatus()
      refreshAiConfig()
    }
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
    setPlaylistItemsBoth(null)
    setSubtitleItems(null)
    setSubtitleChecked([])
    setClipStart('')
    setClipEnd('')
    setSplitChapters(false)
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
      setPlaylistItemsBoth(null)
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

  async function onSaveAiConfig(clearKey = false) {
    setAiSaving(true)
    try {
      const body: Record<string, any> = {
        baseUrl: aiBaseUrl.trim(),
        chatModel: aiChatModel.trim(),
        transcribeModel: aiTranscribeModel.trim(),
      }
      if (clearKey) body.clearApiKey = true
      else if (aiApiKey.trim()) body.apiKey = aiApiKey.trim()
      const r = await fetch(`${API}/api/ai/config`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存 AI 配置失败')
      applyAiConfig(data)
      setAiApiKey('')
      setToast(clearKey ? '已清除 AI API Key' : 'AI 配置已保存')
    } catch (e: any) {
      setToast(`保存 AI 配置失败：${e?.message || '请重试'}`)
    } finally {
      setAiSaving(false)
    }
  }

  async function onTestAiConfig() {
    setAiTesting(true)
    try {
      const r = await fetch(`${API}/api/ai/operation`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ action: 'test' }),
      })
      const data = await readJson(r)
      if (!r.ok || data?.ok === false) throw new Error(data?.detail || data?.error || 'AI 连接测试失败')
      setToast(`AI 连接正常：${data.chatModel || aiChatModel || ''}${data.reply ? `（${String(data.reply).slice(0, 24)}）` : ''}`)
    } catch (e: any) {
      setToast(`AI 连接测试失败：${e?.message || '请重试'}`)
    } finally {
      setAiTesting(false)
    }
  }

  async function onDownload(fmt: Format, kind: 'video' | 'audio' | 'image') {
    if (!result) return
    const key = rowKey(fmt)
    const payload: Record<string, any> = {
      url: result.webpageUrl || parsedUrl || url,
      formatId: fmt.formatId,
      kind,
      directUrl: fmt.url,
      title: result.title,
      saveDir,
      mediaId: result.id || '',
      uploader: result.uploader || '',
      source: result.source || '',
    }
    if (kind !== 'image') {
      if (splitChapters) {
        payload.splitChapters = true
        if (result.chapters && result.chapters.length > 0) {
          payload.chapters = result.chapters.map(ch => ({
            start: Number(ch.start) || 0,
            end: Number(ch.end) || 0,
            title: ch.title || '',
          }))
        }
      } else {
        try {
          const start = parseClipTimeInput(clipStart)
          const end = parseClipTimeInput(clipEnd)
          if (start !== null || end !== null) {
            if (end !== null && end <= 0) throw new Error('结束时间必须大于 0')
            if (start !== null && end !== null && end <= start) throw new Error('结束时间必须大于开始时间')
            if (start !== null) payload.startSec = start
            if (end !== null) payload.endSec = end
          }
        } catch (e: any) {
          setToast(`片段设置不正确：${e?.message || '请检查开始/结束时间'}`)
          return
        }
      }
    }
    try {
      const r = await fetch(`${API}/api/download`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '下载启动失败')
      setRowTasks(m => ({ ...m, [key]: data.taskId }))
      const modeNote = kind !== 'image'
        ? (splitChapters ? '（按章节拆分）' : (payload.startSec !== undefined || payload.endSec !== undefined ? '（片段裁剪）' : ''))
        : ''
      setToast(`已加入下载队列${modeNote}，进度就在这一行`)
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

  function resetPlaylistState() {
    playlistItemsRef.current = null
    setPlaylistItems(null)
    setPlaylistChecked([])
    setPlaylistChannel(null)
    setPlaylistHasMore(false)
    setPlaylistNextCursor('')
    setPlaylistTarget('')
    setPlaylistQuery('')
    setPlaylistSort('default')
    setPlaylistOnlyNew(false)
  }

  function setPlaylistItemsBoth(next: PlaylistItem[] | null) {
    if (next === null) {
      resetPlaylistState()
      return
    }
    playlistItemsRef.current = next
    setPlaylistItems(next)
  }

  function normalizePlaylistItems(raw: any): PlaylistItem[] {
    if (!Array.isArray(raw)) return []
    const out: PlaylistItem[] = []
    const seen = new Set<string>()
    for (const it of raw) {
      if (!it || typeof it !== 'object') continue
      const u = String(it.url || '').trim()
      if (!u || seen.has(u)) continue
      seen.add(u)
      out.push({
        url: u,
        title: String(it.title || ''),
        source: String(it.source || ''),
        duration: Number(it.duration) || 0,
        liveReplay: !!it.liveReplay,
      })
    }
    return out
  }

  function playlistChannelFrom(raw: any): PlaylistChannel | null {
    if (!raw || typeof raw !== 'object') return null
    const ch: PlaylistChannel = {
      title: String(raw.title || ''),
      uploader: String(raw.uploader || ''),
      avatar: String(raw.avatar || ''),
      total: Number(raw.total) || 0,
      source: String(raw.source || ''),
      url: String(raw.url || ''),
      hasMore: !!raw.hasMore,
    }
    return ch.title || ch.uploader || ch.avatar || ch.total > 0 ? ch : null
  }

  async function onLoadPlaylist() {
    const target = (result?.webpageUrl || parsedUrl || url).trim()
    if (!target) return
    setPlaylistLoading(true)
    try {
      const r = await fetch(`${API}/api/playlist`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ url: target, limit: 100, offset: 0 }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '读取合集失败')
      const items = normalizePlaylistItems(data.items)
      const channel = playlistChannelFrom(data.channel)
      playlistItemsRef.current = items
      setPlaylistItems(items)
      setPlaylistChecked(items.map(() => true))
      setPlaylistChannel(channel)
      setPlaylistHasMore(!!data.hasMore)
      setPlaylistNextCursor(String(data.nextCursor || ''))
      setPlaylistTarget(target)
      setPlaylistQuery('')
      setPlaylistSort('default')
      setPlaylistOnlyNew(false)
      const totalHint = channel && channel.total > items.length ? `，主页共 ${channel.total} 条` : ''
      setToast(
        items.length > 0
          ? `已读取 ${items.length} 个条目${totalHint}${data.hasMore ? '，可加载更多' : ''}`
          : '这个链接没有可选的合集条目',
      )
    } catch (e: any) {
      setToast(`读取合集失败：${e?.message || '请重试'}`)
    } finally {
      setPlaylistLoading(false)
    }
  }

  async function onLoadMorePlaylist() {
    if (!playlistTarget || playlistLoadingMore || !playlistHasMore) return
    setPlaylistLoadingMore(true)
    try {
      const existing = playlistItemsRef.current || []
      const r = await fetch(`${API}/api/playlist`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          url: playlistTarget,
          limit: 100,
          offset: existing.length,
          cursor: playlistNextCursor || undefined,
        }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '加载更多失败')
      const incoming = normalizePlaylistItems(data.items)
      const seen = new Set(existing.map(it => it.url))
      const added = incoming.filter(it => {
        if (seen.has(it.url)) return false
        seen.add(it.url)
        return true
      })
      if (added.length > 0) {
        const merged = [...existing, ...added]
        playlistItemsRef.current = merged
        setPlaylistItems(merged)
        setPlaylistChecked(prev => {
          const base = prev.length === existing.length ? prev : existing.map(() => true)
          return [...base, ...added.map(() => true)]
        })
      }
      const channel = playlistChannelFrom(data.channel)
      if (channel) setPlaylistChannel(channel)
      const nextCursor = String(data.nextCursor || '')
      setPlaylistNextCursor(nextCursor)
      setPlaylistHasMore(!!data.hasMore && !(added.length === 0 && nextCursor === playlistNextCursor))
      setToast(added.length > 0 ? `已加载 ${added.length} 个新条目` : '没有更多新条目')
    } catch (e: any) {
      setToast(`加载更多失败：${e?.message || '请重试'}`)
    } finally {
      setPlaylistLoadingMore(false)
    }
  }

  function togglePlaylistItem(index: number) {
    setPlaylistChecked(prev => {
      const next = (playlistItemsRef.current || []).map((_, i) => prev[i] ?? true)
      next[index] = !next[index]
      return next
    })
  }

  function setAllPlaylist(value: boolean) {
    setPlaylistChecked((playlistItemsRef.current || []).map(() => value))
  }

  function setVisiblePlaylist(value: boolean) {
    const visible = new Set(playlistVisible.map(v => v.index))
    setPlaylistChecked(prev =>
      (playlistItemsRef.current || []).map((_, i) => (visible.has(i) ? value : (prev[i] ?? true))),
    )
  }

  function invertPlaylistSelection() {
    setPlaylistChecked(prev => (playlistItemsRef.current || []).map((_, i) => !(prev[i] ?? true)))
  }

  async function onAddSelectedPlaylist() {
    if (!playlistItems) return
    const picked = playlistItems.filter((_, i) => playlistChecked[i] ?? true)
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

  function onPlaySelectedPlaylist() {
    if (!playlistItems) return
    const picked = playlistItems.filter((_, i) => playlistChecked[i] ?? true)
    if (picked.length === 0) {
      setToast('请至少选择一个条目')
      return
    }
    const items: PreviewQueueItem[] = picked.map(it => ({
      title: it.title || it.url,
      pageUrl: it.url,
      pageTitle: it.title || it.url,
      sourceKind: 'playlist',
      formatId: '',
      hintUrl: '',
      quality: '',
      uploader: playlistChannel?.uploader || '',
      mediaId: '',
      source: it.source || '',
      thumbnail: '',
      subtitles: [],
      duration: it.duration || 0,
      chapters: result?.chapters || [],
      audioTracks: [],
    }))
    let startIndex = 0
    try {
      const targetKey = playlistTarget || (result?.webpageUrl || parsedUrl || url || '').trim()
      const lastUrl = targetKey ? localStorage.getItem(`vsp:coll:${targetKey}`) : ''
      if (lastUrl) {
        const idx = items.findIndex(it => it.pageUrl === lastUrl)
        if (idx >= 0) startIndex = idx
      }
    } catch { /* ignore */ }
    openPreviewSession(items, startIndex)
  }

  function commitPreview(next: PreviewSession | null) {
    previewRef.current = next
    setPreview(next)
  }

  function buildStreamPreviewUrl(item: PreviewQueueItem, mediaFormat: PreviewMediaFormat): string {
    const params = new URLSearchParams({
      kind: mediaFormat === 'audio' ? 'audio' : 'video',
      url: item.pageUrl,
      title: item.pageTitle || item.title || 'preview',
      formatId: item.formatId || '',
      preview: '1',
    })
    return `${API}/api/download-stream?${params.toString()}`
  }

  function buildResolvedPreview(item: PreviewQueueItem, data: any, usedHint: boolean): ResolvedPreviewMedia {
    const direct = String(data?.url || '').trim()
    const remoteError = String(data?.error || '').trim()
    if (remoteError) throw new Error(remoteError)
    if (!direct) throw new Error('没有可播放地址')
    const ext = String(data?.ext || '').toLowerCase()
    const kind = String(data?.kind || '').toLowerCase()
    const quality = String(data?.quality || '')
    const mediaFormat = inferPreviewMediaFormat(direct, ext, item.sourceKind)
    const isStream = kind === 'hls' || kind === 'dash' || ext === 'm3u8' || ext === 'mpd'
      || /\.(m3u8|mpd)(\?|$)/i.test(direct)
    if (isStream) {
      return {
        url: buildStreamPreviewUrl(item, mediaFormat),
        audioUrl: '',
        mediaFormat,
        ext,
        kind,
        quality,
        usedHint: false,
        streamFallback: true,
      }
    }
    const audioRaw = String(data?.audioUrl || '').trim()
    return {
      url: proxyUrl(direct, item.pageUrl),
      audioUrl: audioRaw && audioRaw !== direct ? proxyUrl(audioRaw, item.pageUrl) : '',
      mediaFormat,
      ext,
      kind,
      quality,
      usedHint,
      streamFallback: false,
    }
  }

  async function requestPreviewInfo(item: PreviewQueueItem, hintUrl: string, fallback: boolean, audioFormatId = ''): Promise<ResolvedPreviewMedia> {
    const r = await fetch(`${API}/api/preview-info`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        url: item.pageUrl,
        formatId: item.formatId || '',
        hintUrl,
        fallback,
        audioFormatId: audioFormatId || item.audioFormatId || '',
      }),
    })
    const data = await readJson(r)
    if (!r.ok) throw new Error(data?.detail || '解析预览地址失败')
    const media = buildResolvedPreview(item, data, !!hintUrl)
    if (Array.isArray(data?.chapters) && data.chapters.length > 0) {
      media.chapters = data.chapters as ChapterEntry[]
    }
    if (Array.isArray(data?.audioTracks) && data.audioTracks.length > 0) {
      media.audioTracks = data.audioTracks as AudioTrackEntry[]
    }
    return media
  }

  /** 先试解析结果里的直链；失败再用 vsp.parse 重新解析并合并音轨；仍失败时回退到流式管道。 */
  async function resolvePreviewMedia(item: PreviewQueueItem, forceFallback: boolean): Promise<ResolvedPreviewMedia> {
    if (item.sourceKind === 'images') {
      if (!item.hintUrl) throw new Error('图片地址为空')
      return {
        url: proxyUrl(item.hintUrl, item.pageUrl),
        audioUrl: '',
        mediaFormat: 'image',
        ext: 'image',
        kind: 'image',
        quality: item.quality,
        usedHint: true,
        streamFallback: false,
      }
    }
    let firstError: any = null
    const audioFormatId = item.audioFormatId || ''
    if (!forceFallback && item.hintUrl && !audioFormatId) {
      try {
        return await requestPreviewInfo(item, item.hintUrl, false)
      } catch (e) {
        firstError = e
      }
    }
    try {
      return await requestPreviewInfo(item, '', true, audioFormatId)
    } catch (e: any) {
      if (item.hintUrl && isDirectMedia(item.hintUrl)) {
        const mediaFormat = inferPreviewMediaFormat(item.hintUrl, '', item.sourceKind)
        return {
          url: proxyUrl(item.hintUrl, item.pageUrl),
          audioUrl: '',
          mediaFormat,
          ext: '',
          kind: 'progressive',
          quality: item.quality,
          usedHint: false,
          streamFallback: false,
        }
      }
      if (item.pageUrl) {
        const mediaFormat = inferPreviewMediaFormat(item.hintUrl, '', item.sourceKind)
        return {
          url: buildStreamPreviewUrl(item, mediaFormat),
          audioUrl: '',
          mediaFormat,
          ext: '',
          kind: 'stream',
          quality: item.quality,
          usedHint: false,
          streamFallback: true,
        }
      }
      const message = e?.message || firstError?.message || '解析预览地址失败'
      throw new Error(message)
    }
  }

  function syncSubtitleText(delayOverride?: number) {
    const s = previewRef.current
    if (!s) return
    const media = mediaRef.current
    const posMs = media && Number.isFinite(media.currentTime) ? media.currentTime * 1000 : 0
    const delay = delayOverride ?? subtitleDelayRef.current
    const text = s.subtitleCues.length > 0
      ? previewSubtitleTextAt(s.subtitleCues, Math.max(0, posMs - delay))
      : ''
    if (text !== s.subtitleText) commitPreview({ ...s, subtitleText: text })
  }

  async function loadPreviewSubtitle(sessionId: number, itemIndex: number, lang: string, label: string) {
    const cur = previewRef.current
    if (!cur || cur.id !== sessionId || cur.index !== itemIndex) return
    const item = cur.items[itemIndex]
    if (!item) return
    const seq = ++previewSubtitleSeq.current
    commitPreview({
      ...cur,
      subtitleName: '',
      subtitleLabel: label || '在线字幕',
      subtitleLang: lang || '',
      subtitleCues: [],
      subtitleText: '',
      subtitleLoading: true,
      subtitleError: '',
    })
    try {
      const r = await fetch(`${API}/api/subtitle-body`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          url: item.pageUrl,
          title: item.pageTitle,
          lang: lang || '',
          nameTemplate: '',
          quality: item.quality || '',
          uploader: item.uploader || '',
          mediaId: item.mediaId || '',
          source: item.source || '',
        }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '读取字幕失败')
      if (seq !== previewSubtitleSeq.current) return
      const latest = previewRef.current
      if (!latest || latest.id !== sessionId || latest.index !== itemIndex) return
      const body = String(data?.body || '')
      const name = String(data?.name || '在线字幕')
      const ext = String(data?.ext || (name.includes('.') ? name.split('.').pop() : '') || '').toLowerCase()
      const cues = parseSubtitleCues(body, ext)
      if (cues.length === 0) throw new Error('字幕内容为空或格式不支持')
      commitPreview({
        ...latest,
        subtitleName: name,
        subtitleLabel: String(data?.label || data?.lang || label || '在线字幕'),
        subtitleLang: lang || String(data?.lang || ''),
        subtitleCues: cues,
        subtitleLoading: false,
        subtitleError: '',
        subtitleText: '',
      })
      setPreviewSubtitleSourceSrt(cuesToSrt(cues))
      syncSubtitleText()
    } catch (e: any) {
      if (seq !== previewSubtitleSeq.current) return
      const latest = previewRef.current
      if (!latest || latest.id !== sessionId || latest.index !== itemIndex) return
      commitPreview({
        ...latest,
        subtitleLoading: false,
        subtitleError: `字幕加载失败：${e?.message || '请重试'}`,
      })
    }
  }

  function disablePreviewSubtitle() {
    const s = previewRef.current
    if (!s) return
    previewSubtitleSeq.current++
    commitPreview({
      ...s,
      subtitleName: '',
      subtitleLabel: '',
      subtitleLang: '',
      subtitleCues: [],
      subtitleText: '',
      subtitleLoading: false,
      subtitleError: '',
    })
    setPreviewSubtitleSourceSrt('')
  }

  function choosePreviewSubtitle(lang: string) {
    const s = previewRef.current
    if (!s) return
    const item = s.items[s.index]
    if (!lang) {
      disablePreviewSubtitle()
      return
    }
    const opt = item?.subtitles.find(it => it.code === lang)
    void loadPreviewSubtitle(s.id, s.index, lang, opt?.name || lang)
  }

  function retryPreviewSubtitle() {
    const s = previewRef.current
    if (!s) return
    void loadPreviewSubtitle(s.id, s.index, s.subtitleLang || '', s.subtitleLabel || '在线字幕')
  }

  // ---------------- 预览页 AI 字幕 / 翻译 / 摘要 ----------------

  async function callAiOperation(payload: Record<string, any>): Promise<any> {
    const r = await fetch(`${API}/api/ai/operation`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    })
    const data = await readJson(r)
    if (!r.ok) throw new Error(data?.detail || 'AI 操作失败')
    if (data?.ok === false) throw new Error(data?.error || data?.detail || 'AI 操作失败')
    return data
  }

  function buildPreviewAiSource(): Record<string, any> {
    const s = previewRef.current
    const item = s?.items[s.index]
    if (!item) return {}
    const payload: Record<string, any> = { title: item.title || item.pageTitle || 'video' }
    const page = (item.pageUrl || '').trim()
    const hint = (item.hintUrl || '').trim()
    if (/^https?:\/\//i.test(page)) payload.url = page
    else if (/^https?:\/\//i.test(hint)) payload.url = hint
    else if (hint) payload.mediaUrl = hint
    return payload
  }

  function currentPreviewSubtitleSource(): string {
    const direct = previewSubtitleSourceSrt.trim()
    if (direct) return direct
    const s = previewRef.current
    if (s && s.subtitleCues.length > 0) return cuesToSrt(s.subtitleCues)
    return ''
  }

  async function onPreviewAiTranscribe() {
    const s = previewRef.current
    if (!s || previewAiBusy) return
    const sessionId = s.id
    const itemIndex = s.index
    setPreviewAiBusy('transcribe')
    setPreviewAiError('')
    setPreviewAiNotice('')
    try {
      const data = await callAiOperation({
        ...buildPreviewAiSource(),
        action: 'transcribe',
        save: true,
        outputDir: saveDir,
      })
      const latest = previewRef.current
      if (!latest || latest.id !== sessionId || latest.index !== itemIndex) return
      const srt = String(data?.srt || '')
      const cues = parseSubtitleCues(srt, 'srt')
      if (cues.length === 0) throw new Error('AI 转写没有返回可用字幕')
      commitPreview({
        ...latest,
        subtitleName: String(data?.filename || 'AI 字幕'),
        subtitleLabel: 'AI 转写字幕',
        subtitleLang: 'ai',
        subtitleCues: cues,
        subtitleLoading: false,
        subtitleError: '',
        subtitleText: '',
      })
      setPreviewSubtitleSourceSrt(srt || cuesToSrt(cues))
      syncSubtitleText()
      setPreviewAiNotice(`AI 字幕已生成${data?.filename ? `并保存：${data.filename}` : ''}`)
    } catch (e: any) {
      setPreviewAiError(`AI 转写失败：${e?.message || '请重试'}`)
    } finally {
      setPreviewAiBusy('')
    }
  }

  async function onPreviewAiTranslate() {
    const s = previewRef.current
    if (!s || previewAiBusy) return
    const sourceSrt = currentPreviewSubtitleSource()
    if (!sourceSrt.trim()) {
      setPreviewAiError('请先加载在线字幕或生成 AI 字幕，再执行翻译')
      return
    }
    const sessionId = s.id
    const itemIndex = s.index
    setPreviewAiBusy('translate')
    setPreviewAiError('')
    setPreviewAiNotice('')
    try {
      const item = s.items[s.index]
      const data = await callAiOperation({
        action: 'translate',
        srt: sourceSrt,
        targetLang: previewAiTargetLang,
        bilingual: previewAiBilingual,
        title: item?.title || item?.pageTitle || 'video',
        save: true,
        outputDir: saveDir,
      })
      const latest = previewRef.current
      if (!latest || latest.id !== sessionId || latest.index !== itemIndex) return
      const srt = String(data?.srt || '')
      const cues = parseSubtitleCues(srt, 'srt')
      if (cues.length === 0) throw new Error('AI 翻译没有返回可用字幕')
      commitPreview({
        ...latest,
        subtitleName: String(data?.filename || 'AI 翻译字幕'),
        subtitleLabel: `AI 翻译 · ${data?.targetLabel || previewAiTargetLang}${previewAiBilingual ? '（双语）' : ''}`,
        subtitleLang: 'ai-translated',
        subtitleCues: cues,
        subtitleLoading: false,
        subtitleError: '',
        subtitleText: '',
      })
      syncSubtitleText()
      setPreviewAiNotice(`AI 翻译已完成${data?.filename ? `并保存：${data.filename}` : ''}`)
    } catch (e: any) {
      setPreviewAiError(`AI 翻译失败：${e?.message || '请重试'}`)
    } finally {
      setPreviewAiBusy('')
    }
  }

  async function onPreviewAiSummarize() {
    const s = previewRef.current
    if (!s || previewAiBusy) return
    const sessionId = s.id
    const itemIndex = s.index
    const sourceSrt = currentPreviewSubtitleSource()
    setPreviewAiBusy('summarize')
    setPreviewAiError('')
    setPreviewAiNotice('')
    try {
      const payload: Record<string, any> = {
        ...buildPreviewAiSource(),
        action: 'summarize',
        language: 'zh-CN',
        save: true,
        outputDir: saveDir,
      }
      if (sourceSrt.trim()) payload.srt = sourceSrt
      const data = await callAiOperation(payload)
      const latest = previewRef.current
      if (!latest || latest.id !== sessionId || latest.index !== itemIndex) return
      const points = Array.isArray(data?.keyPoints)
        ? data.keyPoints.map((p: any) => String(p || '').trim()).filter(Boolean)
        : []
      const chapters = Array.isArray(data?.chapters)
        ? data.chapters.map((ch: any) => ({
            start: Math.max(0, Number(ch?.start) || 0),
            end: Math.max(0, Number(ch?.end) || 0),
            title: String(ch?.title || '').trim(),
          })).filter((ch: any) => ch.title)
        : []
      const tags = Array.isArray(data?.tags)
        ? data.tags.map((t: any) => String(t || '').trim()).filter(Boolean)
        : []
      setPreviewAiSummary({
        summary: String(data?.summary || ''),
        keyPoints: points,
        chapters,
        tags,
        filename: String(data?.filename || ''),
        savedPath: String(data?.savedPath || ''),
      })
      setPreviewAiNotice(`AI 摘要已生成${data?.filename ? `并保存：${data.filename}` : ''}`)
    } catch (e: any) {
      if (e?.message === '__stale__') return
      setPreviewAiError(`AI 摘要失败：${e?.message || '请重试'}`)
    } finally {
      setPreviewAiBusy('')
    }
  }

  function savePreviewProgressNow(ended = false) {
    const s = previewRef.current
    const media = mediaRef.current
    if (!s || !media) return
    const item = s.items[s.index]
    if (!item || item.sourceKind !== 'playlist') return
    try {
      const t = media.currentTime
      if (ended || media.ended || !Number.isFinite(t) || t < 3) {
        localStorage.removeItem(`vsp:resume:${item.pageUrl}`)
      } else {
        localStorage.setItem(`vsp:resume:${item.pageUrl}`, String(Math.floor(t)))
      }
      const targetKey = playlistTarget || parsedUrl || url || ''
      if (targetKey) localStorage.setItem(`vsp:coll:${targetKey}`, item.pageUrl)
    } catch { /* ignore */ }
  }

  function clearDanmakuState(clearEvents = false) {
    setActiveDanmaku([])
    danmakuLastTimeRef.current = 0
    if (clearEvents) {
      danmakuEventsRef.current = []
      danmakuKeyRef.current = ''
      setDanmakuCount(0)
    }
    setDanmakuError('')
  }

  function togglePreviewDanmaku() {
    const next = !danmakuEnabled
    setDanmakuEnabled(next)
    if (!next) {
      setActiveDanmaku([])
      danmakuLastTimeRef.current = 0
    } else {
      setDanmakuError('')
    }
  }

  function retryPreviewDanmaku() {
    danmakuKeyRef.current = ''
    danmakuEventsRef.current = []
    setActiveDanmaku([])
    setDanmakuCount(0)
    setDanmakuError('')
    setDanmakuReload(n => n + 1)
  }

  function spawnDanmakuAt(timeSec: number) {
    if (!danmakuEnabled) return
    const events = danmakuEventsRef.current
    const last = danmakuLastTimeRef.current
    if (!events.length) {
      danmakuLastTimeRef.current = timeSec
      return
    }
    if (timeSec < last - 0.5 || timeSec - last > 2.5) {
      danmakuLastTimeRef.current = timeSec
      setActiveDanmaku([])
      return
    }
    if (timeSec <= last) return
    danmakuLastTimeRef.current = timeSec
    const blocked = danmakuBlock
      .split(/[,，;；\s]+/)
      .map(x => x.trim().toLowerCase())
      .filter(Boolean)
    const due = events.filter(ev => ev.time > last && ev.time <= timeSec).slice(0, 24)
    if (!due.length) return
    const seq = ++danmakuSeqRef.current
    const added: ActiveDanmaku[] = []
    due.forEach((ev, i) => {
      if (blocked.some(b => ev.text.toLowerCase().includes(b))) return
      const hex = `#${(ev.color & 0xffffff).toString(16).padStart(6, '0')}`
      added.push({
        id: seq * 100 + i,
        text: ev.text,
        color: hex === '#000000' ? '#ffffff' : hex,
        top: 4 + ((seq + i) % 9) * 9,
        mode: ev.mode,
        duration: danmakuSpeed + ((seq + i) % 3) * 0.6,
      })
    })
    if (added.length) setActiveDanmaku(prev => [...prev.slice(-80), ...added])
  }

  async function preparePreviewIndex(
    sessionId: number,
    index: number,
    opts: { forceFallback?: boolean; reuseResolved?: boolean; keepSubtitle?: boolean } = {},
  ) {
    const start = previewRef.current
    if (!start || start.id !== sessionId || start.items.length === 0) return
    const safeIndex = Math.min(start.items.length - 1, Math.max(0, index))
    const item = start.items[safeIndex]
    const loadId = ++previewLoadSeq.current
    const keepSub = !!opts.keepSubtitle && start.index === safeIndex && start.subtitleCues.length > 0
    savePreviewProgressNow()
    resumePendingRef.current = 0
    clearDanmakuState(true)
    try { mediaRef.current?.pause() } catch { /* ignore */ }
    try { slaveAudioRef.current?.pause() } catch { /* ignore */ }
    if (!keepSub) previewSubtitleSeq.current++
    if (!keepSub) {
      setPreviewSubtitleSourceSrt('')
      setPreviewAiError('')
      setPreviewAiNotice('')
      setPreviewAiSummary(null)
    }
    const initialFormat: PreviewMediaFormat = item.sourceKind === 'images'
      ? 'image'
      : item.sourceKind === 'audios' ? 'audio' : 'video'
    commitPreview({
      ...start,
      index: safeIndex,
      loading: true,
      error: '',
      url: '',
      audioUrl: '',
      mediaFormat: initialFormat,
      canRetryFallback: false,
      notice: '',
      ...(keepSub ? {} : {
        subtitleName: '',
        subtitleLabel: '',
        subtitleLang: '',
        subtitleCues: [],
        subtitleText: '',
        subtitleLoading: false,
        subtitleError: '',
      }),
    })
    try {
      const resolved = opts.reuseResolved && item.resolved && !opts.forceFallback
        ? item.resolved
        : await resolvePreviewMedia(item, !!opts.forceFallback)
      if (previewLoadSeq.current !== loadId || previewRef.current?.id !== sessionId) return
      const cur = previewRef.current
      if (!cur) return
      const nextItem: PreviewQueueItem = { ...item, resolved }
      const items = cur.items.map((it, i) => (i === safeIndex ? nextItem : it))
      const shouldAutoSubtitle = resolved.mediaFormat === 'video' && nextItem.subtitles.length > 0
      commitPreview({
        ...cur,
        items,
        loading: false,
        error: '',
        url: resolved.url,
        audioUrl: resolved.audioUrl,
        mediaFormat: resolved.mediaFormat,
        playbackKey: cur.playbackKey + 1,
        canRetryFallback: resolved.usedHint && !!nextItem.hintUrl,
        subtitleText: '',
      })
      resumePendingRef.current = 0
      if (nextItem.sourceKind === 'playlist') {
        try {
          const saved = Number(localStorage.getItem(`vsp:resume:${nextItem.pageUrl}`) || 0)
          if (saved > 5) resumePendingRef.current = saved
        } catch { /* ignore */ }
      }
      if (shouldAutoSubtitle && !keepSub) {
        const pref = preferredSubtitleIndex(nextItem.subtitles)
        const opt = pref >= 0 ? nextItem.subtitles[pref] : nextItem.subtitles[0]
        if (opt) void loadPreviewSubtitle(sessionId, safeIndex, opt.code, opt.name || opt.code)
      }
    } catch (e: any) {
      if (previewLoadSeq.current !== loadId || previewRef.current?.id !== sessionId) return
      const cur = previewRef.current
      if (!cur) return
      commitPreview({ ...cur, loading: false, error: e?.message || '无法准备播放地址' })
    }
  }

  function openPreviewSession(items: PreviewQueueItem[], startIndex: number) {
    if (items.length === 0) return
    previewLoadSeq.current++
    previewSubtitleSeq.current++
    previewPositionRef.current = 0
    setPreviewPosition(0)
    setActiveDanmaku([])
    danmakuEventsRef.current = []
    danmakuKeyRef.current = ''
    danmakuLastTimeRef.current = 0
    resumePendingRef.current = 0
    progressSavedRef.current = 0
    setDanmakuCount(0)
    setDanmakuError('')
    try { mediaRef.current?.pause() } catch { /* ignore */ }
    try { slaveAudioRef.current?.pause() } catch { /* ignore */ }
    const id = ++previewSessionSeq.current
    const safeIndex = Math.min(items.length - 1, Math.max(0, startIndex))
    const first = items[safeIndex]
    setSleepRemainingMs(0)
    setPreviewSubtitleSourceSrt('')
    setPreviewAiError('')
    setPreviewAiNotice('')
    setPreviewAiSummary(null)
    commitPreview({
      id,
      items: items.map(it => ({ ...it })),
      index: safeIndex,
      loading: true,
      error: '',
      url: '',
      audioUrl: '',
      mediaFormat: first.sourceKind === 'images' ? 'image' : first.sourceKind === 'audios' ? 'audio' : 'video',
      playbackKey: 0,
      canRetryFallback: false,
      sleepDeadline: 0,
      stopAfterCurrent: false,
      notice: '',
      subtitleName: '',
      subtitleLabel: '',
      subtitleLang: '',
      subtitleCues: [],
      subtitleLoading: false,
      subtitleError: '',
      subtitleText: '',
    })
    void preparePreviewIndex(id, safeIndex)
  }

  function closePreview() {
    savePreviewProgressNow()
    previewLoadSeq.current++
    previewSubtitleSeq.current++
    previewSessionSeq.current++
    previewPositionRef.current = 0
    setPreviewPosition(0)
    resumePendingRef.current = 0
    setActiveDanmaku([])
    danmakuKeyRef.current = ''
    danmakuEventsRef.current = []
    danmakuLastTimeRef.current = 0
    try { mediaRef.current?.pause() } catch { /* ignore */ }
    try { slaveAudioRef.current?.pause() } catch { /* ignore */ }
    mediaRef.current = null
    slaveAudioRef.current = null
    commitPreview(null)
    setSleepRemainingMs(0)
    setPreviewSubtitleSourceSrt('')
    setPreviewAiError('')
    setPreviewAiNotice('')
    setPreviewAiSummary(null)
  }

  function stepPreview(delta: number) {
    const s = previewRef.current
    if (!s || s.items.length <= 1) return
    const next = (s.index + delta + s.items.length) % s.items.length
    if (next === s.index) return
    void preparePreviewIndex(s.id, next)
  }

  function selectPreviewIndex(index: number) {
    const s = previewRef.current
    if (!s || index === s.index || index < 0 || index >= s.items.length) return
    void preparePreviewIndex(s.id, index)
  }

  function retryPreview() {
    const s = previewRef.current
    if (!s) return
    void preparePreviewIndex(s.id, s.index, { forceFallback: true })
  }

  async function choosePreviewAudioTrack(formatId: string) {
    const s = previewRef.current
    if (!s || s.loading) return
    const item = s.items[s.index]
    if (!item) return
    if ((item.audioFormatId || '') === formatId) return
    const loadId = ++previewLoadSeq.current
    savePreviewProgressNow()
    resumePendingRef.current = 0
    clearDanmakuState(true)
    try { mediaRef.current?.pause() } catch { /* ignore */ }
    try { slaveAudioRef.current?.pause() } catch { /* ignore */ }
    const nextItem: PreviewQueueItem = { ...item, audioFormatId: formatId }
    const items = s.items.map((it, i) => (i === s.index ? nextItem : it))
    commitPreview({ ...s, items, loading: true, error: '', notice: '', url: '', audioUrl: '' })
    try {
      const resolved = await requestPreviewInfo(nextItem, '', false, formatId)
      if (previewLoadSeq.current !== loadId || previewRef.current?.id !== s.id) return
      const cur = previewRef.current
      if (!cur) return
      const resolvedItem: PreviewQueueItem = { ...nextItem, resolved }
      commitPreview({
        ...cur,
        items: cur.items.map((it, i) => (i === s.index ? resolvedItem : it)),
        loading: false,
        error: '',
        url: resolved.url,
        audioUrl: resolved.audioUrl,
        mediaFormat: resolved.mediaFormat,
        playbackKey: cur.playbackKey + 1,
        canRetryFallback: true,
        notice: formatId
          ? `已切换音轨：${nextItem.audioTracks?.find(a => a.formatId === formatId)?.label || formatId}`
          : '已恢复默认音轨',
      })
    } catch (e: any) {
      if (previewLoadSeq.current !== loadId || previewRef.current?.id !== s.id) return
      const cur = previewRef.current
      if (!cur) return
      commitPreview({ ...cur, loading: false, error: e?.message || '切换音轨失败' })
    }
  }

  function seekPreviewTo(time: number) {
    const media = mediaRef.current
    if (!media) return
    try {
      const max = Number.isFinite(media.duration) && media.duration > 0 ? media.duration : time
      media.currentTime = Math.min(max, Math.max(0, time))
      syncSlaveAudio(true)
      syncSubtitleText()
    } catch { /* ignore */ }
  }

  function seekPreviewBy(seconds: number) {
    const media = mediaRef.current
    if (!media) return
    seekPreviewTo(media.currentTime + seconds)
  }

  function stopPreviewPlayback() {
    const media = mediaRef.current
    if (media) {
      try {
        media.pause()
        media.currentTime = 0
      } catch { /* ignore */ }
    }
    try { slaveAudioRef.current?.pause() } catch { /* ignore */ }
    const s = previewRef.current
    if (s) commitPreview({ ...s, notice: '已停止播放' })
  }

  function syncSlaveAudio(forceTime = false) {
    const audio = slaveAudioRef.current
    const media = mediaRef.current
    if (!audio || !media) return
    try {
      if (forceTime || Math.abs(audio.currentTime - media.currentTime) > 0.35) {
        audio.currentTime = media.currentTime
      }
      audio.volume = media.volume
      audio.muted = media.muted
      audio.playbackRate = media.playbackRate
      if (!media.paused && audio.paused) void audio.play().catch(() => {})
      else if (media.paused && !audio.paused) audio.pause()
    } catch { /* ignore */ }
  }

  function handlePreviewPlay(e: SyntheticEvent<HTMLMediaElement>) {
    if (e.currentTarget !== mediaRef.current || previewRef.current?.loading) return
    if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
      try { navigator.mediaSession.playbackState = 'playing' } catch { /* ignore */ }
    }
    syncSlaveAudio()
  }

  function handlePreviewPause(e: SyntheticEvent<HTMLMediaElement>) {
    if (e.currentTarget !== mediaRef.current) return
    try { slaveAudioRef.current?.pause() } catch { /* ignore */ }
    savePreviewProgressNow()
    if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
      try { navigator.mediaSession.playbackState = previewRef.current?.loading ? 'none' : 'paused' } catch { /* ignore */ }
    }
  }

  function handlePreviewTimeUpdate(e: SyntheticEvent<HTMLMediaElement>) {
    if (e.currentTarget !== mediaRef.current || previewRef.current?.loading) return
    syncSubtitleText()
    syncSlaveAudio()
    const media = e.currentTarget
    const sec = Math.max(0, Math.floor(media.currentTime || 0))
    if (sec !== previewPositionRef.current) {
      previewPositionRef.current = sec
      setPreviewPosition(sec)
    }
    spawnDanmakuAt(media.currentTime)
    const now = Date.now()
    if (now - progressSavedRef.current > 2000) {
      progressSavedRef.current = now
      savePreviewProgressNow()
    }
  }

  function handlePreviewSeeked(e: SyntheticEvent<HTMLMediaElement>) {
    if (e.currentTarget !== mediaRef.current || previewRef.current?.loading) return
    const media = e.currentTarget
    syncSlaveAudio(true)
    syncSubtitleText()
    const pending = resumePendingRef.current
    if (pending > 0) {
      resumePendingRef.current = 0
      if (Number.isFinite(media.duration) && pending < media.duration - 3) {
        try {
          media.currentTime = pending
          const s = previewRef.current
          if (s) commitPreview({ ...s, notice: `已从上次位置 ${fmtDuration(Math.floor(pending))} 继续播放` })
        } catch { /* ignore */ }
      }
    }
    danmakuLastTimeRef.current = media.currentTime
    setActiveDanmaku([])
  }

  function handlePreviewMediaError(e: SyntheticEvent<HTMLMediaElement>) {
    if (e.currentTarget !== mediaRef.current) return
    const s = previewRef.current
    if (!s || s.loading) return
    if (s.canRetryFallback) {
      void preparePreviewIndex(s.id, s.index, { forceFallback: true, keepSubtitle: true })
      return
    }
    commitPreview({
      ...s,
      loading: false,
      error: '播放失败：当前地址无法在浏览器中直接播放，可重试或下载后观看',
      url: '',
      audioUrl: '',
      canRetryFallback: false,
      subtitleText: '',
    })
  }

  function handlePreviewEnded(e: SyntheticEvent<HTMLMediaElement>) {
    if (e.currentTarget !== mediaRef.current) return
    const s = previewRef.current
    if (!s || s.loading) return
    if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
      try { navigator.mediaSession.playbackState = 'none' } catch { /* ignore */ }
    }
    try { slaveAudioRef.current?.pause() } catch { /* ignore */ }
    savePreviewProgressNow(true)
    setActiveDanmaku([])
    if (s.stopAfterCurrent) {
      setSleepRemainingMs(0)
      commitPreview({
        ...s,
        stopAfterCurrent: false,
        sleepDeadline: 0,
        notice: '已播完当前条目，按设置停止播放',
      })
      return
    }
    if (s.items.length <= 1) return
    const mode = queueModeRef.current
    if (mode === 2) {
      void preparePreviewIndex(s.id, s.index, { reuseResolved: true, keepSubtitle: true })
      return
    }
    if (s.index + 1 < s.items.length) {
      void preparePreviewIndex(s.id, s.index + 1)
      return
    }
    if (mode === 1) {
      void preparePreviewIndex(s.id, 0)
      return
    }
    commitPreview({ ...s, notice: '队列已播放完毕' })
  }

  function startPreviewSleep(minutes: number) {
    const s = previewRef.current
    if (!s || minutes <= 0) return
    const ms = minutes * 60000
    setSleepRemainingMs(ms)
    commitPreview({
      ...s,
      sleepDeadline: Date.now() + ms,
      stopAfterCurrent: false,
      notice: `已设置 ${minutes} 分钟后暂停播放`,
    })
  }

  function togglePreviewStopAfterCurrent() {
    const s = previewRef.current
    if (!s) return
    if (s.stopAfterCurrent) {
      commitPreview({ ...s, stopAfterCurrent: false, notice: '已取消：播完当前停止' })
      return
    }
    setSleepRemainingMs(0)
    commitPreview({
      ...s,
      sleepDeadline: 0,
      stopAfterCurrent: true,
      notice: '已设置：播完当前条目后停止',
    })
  }

  function cancelPreviewSleep() {
    const s = previewRef.current
    if (!s) return
    setSleepRemainingMs(0)
    commitPreview({ ...s, sleepDeadline: 0, stopAfterCurrent: false, notice: '已取消定时停止' })
  }

  function cyclePreviewQueueMode() {
    const next = (queueMode + 1) % 3
    queueModeRef.current = next
    setQueueMode(next)
    saveSafeConfig({ queueMode: next }, `播放队列模式：${previewQueueModeLabel(next)}`)
  }

  function changeSubtitleDelay(deltaMs: number) {
    const next = Math.min(30000, Math.max(-30000, subtitleDelayMs + deltaMs))
    if (next === subtitleDelayMs) return
    subtitleDelayRef.current = next
    setSubtitleDelayMs(next)
    syncSubtitleText(next)
    saveSafeConfig({ subtitleDelayMs: next }, `字幕延迟 ${(next / 1000).toFixed(1)} 秒`)
  }

  function changeSubtitleScale(delta: number) {
    const next = Math.min(180, Math.max(70, subtitleFontScalePct + delta))
    if (next === subtitleFontScalePct) return
    setSubtitleFontScalePct(next)
    saveSafeConfig({ subtitleFontScalePct: next }, `字幕字号 ${next}%`)
  }

  function changeSubtitleBottom(delta: number) {
    const next = Math.min(100, Math.max(0, subtitleBottomPct + delta))
    if (next === subtitleBottomPct) return
    setSubtitleBottomPct(next)
    saveSafeConfig({ subtitleBottomPct: next }, `字幕位置 ${next}%`)
  }

  function onPreview(fmt: Format, kind: string) {
    if (!result) return
    const pageUrl = result.webpageUrl || parsedUrl || url
    const pageTitle = result.title || pageUrl
    const base = {
      pageUrl,
      pageTitle,
      uploader: result.uploader || '',
      mediaId: result.id || '',
      source: result.source || '',
      thumbnail: result.thumbnail || '',
      subtitles: result.subtitles || [],
    }
    if (kind === 'images') {
      const list = result.images.length > 0 ? result.images : [fmt]
      const items: PreviewQueueItem[] = list.map((f, i) => ({
        ...base,
        title: `${pageTitle} · 图 ${i + 1}`,
        sourceKind: 'images',
        formatId: f.formatId || '',
        hintUrl: f.url || '',
        quality: f.quality || '',
        subtitles: [],
      }))
      const idx = list.findIndex(f => f === fmt)
      openPreviewSession(items, idx >= 0 ? idx : 0)
      return
    }
    const isAudio = kind === 'audios'
    const sourceList = isAudio ? result.audios : result.videos
    const list = sourceList.length > 0 ? sourceList : [fmt]
    const items: PreviewQueueItem[] = list.map(f => ({
      ...base,
      title: `${pageTitle}${f.quality ? ` · ${f.quality}` : (f.ext ? ` · ${f.ext.toUpperCase()}` : '')}`,
      sourceKind: isAudio ? 'audios' : 'videos',
      formatId: f.formatId || '',
      hintUrl: f.url || '',
      quality: f.quality || '',
      subtitles: isAudio ? [] : (result.subtitles || []),
      chapters: isAudio ? [] : (result.chapters || []),
      audioTracks: isAudio ? [] : (result.audioTracks || []),
    }))
    const idx = list.findIndex(f => f === fmt)
    openPreviewSession(items, idx >= 0 ? idx : 0)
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

  async function onSetPriority(taskId: string, priority: number) {
    try {
      const r = await fetch(`${API}/api/tasks/priority`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ taskId, priority }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '设置优先级失败')
      setToast(priority > 0 ? '已设为高优先级' : '已取消高优先级')
    } catch (e: any) {
      setToast(`设置失败：${e?.message || '请重试'}`)
    }
    refreshTasks()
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

  function onTogglePostOption(
    key: 'postConvertAudio' | 'postExtractCover' | 'postWriteNfo' | 'postWriteM3u' | 'postCleanupTemp',
  ) {
    const current = key === 'postConvertAudio' ? postConvertAudio
      : key === 'postExtractCover' ? postExtractCover
      : key === 'postWriteNfo' ? postWriteNfo
      : key === 'postWriteM3u' ? postWriteM3u
      : postCleanupTemp
    const next = !current
    const setter = key === 'postConvertAudio' ? setPostConvertAudio
      : key === 'postExtractCover' ? setPostExtractCover
      : key === 'postWriteNfo' ? setPostWriteNfo
      : key === 'postWriteM3u' ? setPostWriteM3u
      : setPostCleanupTemp
    const labels: Record<string, string> = {
      postConvertAudio: '完成后转音频',
      postExtractCover: '完成后提取封面',
      postWriteNfo: '完成后写入 NFO',
      postWriteM3u: '完成后追加 M3U',
      postCleanupTemp: '完成后清理临时文件',
    }
    setter(next)
    saveSafeConfig({ [key]: next }, `${labels[key]}：${next ? '已开启' : '已关闭'}`)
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
    if (t.status === 'done') return '已下载'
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
  const previewCurrentItem = preview ? preview.items[preview.index] : null
  const previewOpen = preview !== null

  useEffect(() => {
    queueModeRef.current = queueMode
  }, [queueMode])

  // 实时弹幕：开启后按当前视频地址读取事件列表，切歌或失败时清理。
  useEffect(() => {
    if (!previewOpen || !preview || !previewCurrentItem || !danmakuEnabled) return
    if (preview.mediaFormat !== 'video') return
    const u = (previewCurrentItem.pageUrl || '').trim()
    if (!u) return
    if (!/bilibili\.com|b23\.tv|bili2233/i.test(u) && !/bili/i.test(previewCurrentItem.source || '')) {
      danmakuEventsRef.current = []
      danmakuKeyRef.current = u
      setDanmakuCount(0)
      setDanmakuLoading(false)
      setDanmakuError('实时弹幕目前仅支持 B 站视频')
      return
    }
    if (danmakuKeyRef.current === u && danmakuEventsRef.current.length > 0) return
    const key = u
    danmakuKeyRef.current = key
    danmakuEventsRef.current = []
    danmakuLastTimeRef.current = 0
    setActiveDanmaku([])
    setDanmakuCount(0)
    setDanmakuLoading(true)
    setDanmakuError('')
    fetch(`${API}/api/danmaku`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: u }),
    })
      .then(async r => {
        const data = await readJson(r)
        if (!r.ok) throw new Error(data?.detail || '读取弹幕失败')
        if (danmakuKeyRef.current !== key) return
        const items: DanmakuEvent[] = Array.isArray(data.items)
          ? data.items.map((it: any) => ({
              time: Number(it.time) || 0,
              text: String(it.text || ''),
              mode: Number(it.mode) || 1,
              color: Number(it.color) || 16777215,
            })).filter((it: DanmakuEvent) => it.text)
          : []
        danmakuEventsRef.current = items
        setDanmakuCount(items.length)
      })
      .catch((e: any) => {
        if (danmakuKeyRef.current === key) {
          danmakuEventsRef.current = []
          setDanmakuError(e?.message || '读取弹幕失败')
        }
      })
      .finally(() => {
        if (danmakuKeyRef.current === key) setDanmakuLoading(false)
      })
    // 依赖当前条目地址与开关即可；preview / previewCurrentItem 由它们与索引推导
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [previewOpen, danmakuEnabled, danmakuReload, preview?.index, preview?.mediaFormat, previewCurrentItem?.pageUrl, previewCurrentItem?.source])

  useEffect(() => {
    subtitleDelayRef.current = subtitleDelayMs
    syncSubtitleText()
    // syncSubtitleText 只读 ref 里的当前会话与播放器进度，不需要随其重建
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [subtitleDelayMs])

  // 睡眠定时：到点暂停当前播放；关闭预览时随 sleepDeadline=0 自动清理。
  useEffect(() => {
    const deadline = previewRef.current?.sleepDeadline || 0
    if (!deadline) {
      setSleepRemainingMs(0)
      return
    }
    const tick = () => {
      const left = deadline - Date.now()
      if (left <= 0) {
        try { mediaRef.current?.pause() } catch { /* ignore */ }
        const s = previewRef.current
        if (s && s.sleepDeadline === deadline) {
          commitPreview({ ...s, sleepDeadline: 0, notice: '定时结束，已暂停播放' })
        }
        setSleepRemainingMs(0)
        return
      }
      setSleepRemainingMs(prev => (Math.ceil(prev / 1000) === Math.ceil(left / 1000) ? prev : left))
    }
    tick()
    const timer = window.setInterval(tick, 500)
    return () => window.clearInterval(timer)
    // preview?.sleepDeadline 变化时重新设置计时器
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [preview?.sleepDeadline])

  // 系统媒体控制（锁屏 / 耳机 / 浏览器媒体键）与桌面端按键行为对齐。
  useEffect(() => {
    if (!previewOpen) return
    if (typeof navigator === 'undefined' || !('mediaSession' in navigator)) return
    const ms = navigator.mediaSession
    const setHandler = (action: MediaSessionAction, handler: MediaSessionActionHandler | null) => {
      try { ms.setActionHandler(action, handler) } catch { /* ignore unsupported action */ }
    }
    setHandler('play', () => mediaActionsRef.current.play())
    setHandler('pause', () => mediaActionsRef.current.pause())
    setHandler('stop', () => mediaActionsRef.current.stop())
    setHandler('previoustrack', () => mediaActionsRef.current.prev())
    setHandler('nexttrack', () => mediaActionsRef.current.next())
    setHandler('seekbackward', details => mediaActionsRef.current.seekBy(-(details.seekOffset || 10)))
    setHandler('seekforward', details => mediaActionsRef.current.seekBy(details.seekOffset || 10))
    setHandler('seekto', details => {
      if (typeof details.seekTime === 'number') mediaActionsRef.current.seekTo(details.seekTime)
    })
    return () => {
      const actions: MediaSessionAction[] = [
        'play', 'pause', 'stop', 'previoustrack', 'nexttrack',
        'seekbackward', 'seekforward', 'seekto',
      ]
      for (const action of actions) setHandler(action, null)
      try {
        ms.metadata = null
        ms.playbackState = 'none'
      } catch { /* ignore */ }
    }
    // 仅在打开/关闭预览时注册，处理函数通过 ref 读取最新队列与播放器状态
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [previewOpen])

  useEffect(() => {
    if (typeof navigator === 'undefined' || !('mediaSession' in navigator)) return
    const ms = navigator.mediaSession
    if (!previewCurrentItem) {
      try { ms.metadata = null } catch { /* ignore */ }
      return
    }
    const title = previewCurrentItem.title || result?.title || 'VSP 解析'
    const artist = previewCurrentItem.uploader || result?.uploader || 'VSP 解析'
    const thumb = previewCurrentItem.thumbnail || result?.thumbnail || ''
    const coverPath = thumb ? proxyUrl(thumb, previewCurrentItem.pageUrl || result?.webpageUrl || url) : ''
    const cover = coverPath ? new URL(coverPath, window.location.origin).href : ''
    try {
      ms.metadata = new MediaMetadata({
        title,
        artist,
        album: previewCurrentItem.pageTitle || 'VSP 解析',
        artwork: cover ? [{ src: cover, sizes: '512x512', type: 'image/jpeg' }] : [],
      })
    } catch { /* ignore */ }
    // 依赖当前条目身份与展示信息，避免字幕文本刷新时重复写入 metadata
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [
    preview?.index,
    previewCurrentItem?.title,
    previewCurrentItem?.uploader,
    previewCurrentItem?.thumbnail,
    previewCurrentItem?.pageUrl,
    previewCurrentItem?.pageTitle,
  ])

  useEffect(() => {
    if (!previewOpen) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault()
        closePreview()
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
    // 打开期间用 Esc 关闭预览；closePreview 只通过 ref/状态更新，无需重建监听
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [previewOpen])

  useEffect(() => {
    mediaActionsRef.current = {
      play: () => {
        const media = mediaRef.current
        if (media) void media.play().catch(() => {})
      },
      pause: () => {
        try { mediaRef.current?.pause() } catch { /* ignore */ }
      },
      stop: () => stopPreviewPlayback(),
      next: () => stepPreview(1),
      prev: () => stepPreview(-1),
      seekBy: (seconds: number) => seekPreviewBy(seconds),
      seekTo: (time: number) => seekPreviewTo(time),
    }
  })

  const playlistDoneKeys = new Set<string>()
  for (const t of tasks) {
    if (t.status !== 'done') continue
    if (t.url) playlistDoneKeys.add(t.url)
    if (t.title) playlistDoneKeys.add(`t:${t.title}`)
  }
  const playlistVisible = (() => {
    const q = playlistQuery.trim().toLowerCase()
    const rows = (playlistItems || [])
      .map((it, index) => ({ it, index }))
      .filter(({ it }) => {
        if (playlistOnlyNew && (playlistDoneKeys.has(it.url) || playlistDoneKeys.has(`t:${it.title}`))) return false
        if (!q) return true
        return `${it.title} ${it.source} ${it.url}`.toLowerCase().includes(q)
      })
    if (playlistSort === 'title') {
      rows.sort((a, b) => (a.it.title || a.it.url).localeCompare(b.it.title || b.it.url, 'zh-CN'))
    } else if (playlistSort === 'duration-desc') {
      rows.sort((a, b) => (b.it.duration || 0) - (a.it.duration || 0))
    } else if (playlistSort === 'duration-asc') {
      rows.sort((a, b) => (a.it.duration || 0) - (b.it.duration || 0))
    }
    return rows
  })()
  const selectedPlaylistCount = (playlistItems || []).reduce(
    (n, _, i) => n + (playlistChecked[i] ?? true ? 1 : 0),
    0,
  )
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
  const previewChapters = previewCurrentItem?.resolved?.chapters?.length
    ? previewCurrentItem.resolved.chapters
    : (previewCurrentItem?.chapters || [])
  const previewAudioTracks = previewCurrentItem?.resolved?.audioTracks?.length
    ? previewCurrentItem.resolved.audioTracks
    : (previewCurrentItem?.audioTracks || [])
  const activeChapterIndex = previewChapters.findIndex(
    ch => previewPosition >= ch.start && (ch.end <= ch.start || previewPosition < ch.end),
  )

  return (
    <div
      className={`shell ${dragging ? 'is-dragging' : ''}`}
      onDragEnter={onDragEnter}
      onDragOver={onDragOver}
      onDragLeave={onDragLeave}
      onDrop={onDrop}
    >
      <a className="skip-link" href="#main-content">
        {tr('跳到主要内容', 'Skip to main content')}
      </a>
      <header className="topbar">
        <div
          className="brand"
          role="button"
          tabIndex={0}
          onClick={() => setPage('home')}
          onKeyDown={e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); setPage('home') } }}
          aria-label={tr('VSP 解析首页', 'VSP Parse home')}
          style={{ cursor: 'pointer' }}
        >
          <span className="brand-mark">V</span>
          <span className="brand-name">VSP 解析</span>
        </div>
        <div className="topbar-actions">
          {!online && <span className="net-chip offline">{tr('离线', 'Offline')}</span>}
          <span
            className={`net-chip live-chip${liveConnected ? ' online' : ''}`}
            title={tr('SSE 实时事件流连接状态', 'SSE live event stream status')}
          >
            {liveConnected ? tr('实时', 'Live') : tr('轮询', 'Polling')}
          </span>
          {activeTaskCount > 0 && (
            <button className="queue-chip" onClick={() => setPage('me')} title={tr('查看下载队列', 'View download queue')}>
              {Icon.queue}
              <span>{tr('下载中', 'Downloading')} {activeTaskCount}</span>
            </button>
          )}
          <button className="icon-btn desktop-only" onClick={() => setPage('me')} title={tr('我的', 'Me')} aria-label={tr('我的', 'Me')}>
            {Icon.user}
          </button>
        </div>
      </header>

      {!online && (
        <div className="offline-banner" role="status">
          {tr(
            '离线模式：已缓存页面仍可查看，解析、字幕与下载需要恢复网络',
            'Offline mode: cached pages remain viewable; parsing, subtitles and downloads need network',
          )}
        </div>
      )}

      {page === 'home' && (
        <main className="main" id="main-content" tabIndex={-1}>
          <section className="search">
            <input
              className="url-input"
              placeholder={tr('粘贴视频 / 图片 / 音频页面链接，或直接粘贴多条链接', 'Paste a video / image / audio page link, or multiple links')}
              aria-label={tr('解析链接输入框', 'Link to parse')}
              value={url}
              onChange={e => setUrl(e.target.value)}
              onPaste={onUrlPaste}
              onKeyDown={e => { if (e.key === 'Enter' && url.trim()) onParse() }}
            />
            <button className="primary-btn parse-btn" onClick={onParse} disabled={parsing || !url.trim()}>
              {parsing ? tr('解析中…', 'Parsing…') : tr('解析', 'Parse')}
            </button>
            <button
              className="ghost-btn quick-queue-btn"
              onClick={onQuickQueue}
              disabled={quickQueueing || (!url.trim() && selectedBatchCount === 0)}
              title={tr('不挑选格式，按最佳画质（自动展开合集/频道）立即加入下载队列', 'Skip format selection, queue best quality (auto-expands playlists/channels)')}
            >
              {Icon.bolt}
              <span>{quickQueueing ? tr('入队中…', 'Queueing…') : tr('一键入队', 'Quick queue')}</span>
            </button>
          </section>
          <div className="search-tools">
            <button className="link-btn" onClick={() => setPasteOpen(true)}>{tr('批量粘贴', 'Batch paste')}</button>
            <span className="search-tip">
              {tr('可把链接、分享文本或 txt / url / m3u 列表拖到页面任意位置', 'Drop links, share text or txt / url / m3u lists anywhere on the page')}
            </span>
          </div>

          {error && <section className="error" role="alert">{error}</section>}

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
                  {(result.chapters?.length ?? 0) > 0 && (
                    <div className="parse-extras" aria-label={tr('视频章节', 'Video chapters')}>
                      <span className="parse-extras-label">{tr('章节', 'Chapters')}</span>
                      {result.chapters!.slice(0, 8).map((ch, i) => (
                        <span className="playlist-chip" key={`${ch.start}-${i}`} title={ch.title}>
                          {fmtDuration(ch.start)} {ch.title}
                        </span>
                      ))}
                      {result.chapters!.length > 8 && (
                        <span className="playlist-chip">+{result.chapters!.length - 8}</span>
                      )}
                    </div>
                  )}
                  {(result.audioTracks?.length ?? 0) > 0 && (
                    <div className="parse-extras" aria-label={tr('可选音轨', 'Available audio tracks')}>
                      <span className="parse-extras-label">{tr('音轨', 'Audio')}</span>
                      {result.audioTracks!.slice(0, 6).map(t => (
                        <span className="playlist-chip" key={t.formatId} title={t.label}>
                          {t.label}
                          {t.language ? ` · ${t.language}` : ''}
                          {t.bitrate ? ` · ${Math.round(t.bitrate)}k` : ''}
                        </span>
                      ))}
                      {result.audioTracks!.length > 6 && (
                        <span className="playlist-chip">+{result.audioTracks!.length - 6}</span>
                      )}
                    </div>
                  )}
                </div>
              </div>

              {result && (result.videos.length > 0 || result.audios.length > 0) && (
                <div className="download-options-panel" role="group" aria-label={tr('片段裁剪与章节拆分', 'Clip and chapter split')}>
                  <div className="download-options-row">
                    <span className="download-options-label">{tr('片段 / 章节', 'Clip / Chapters')}</span>
                    <label className="download-options-field">
                      <span>{tr('开始', 'Start')}</span>
                      <input
                        className="sync-input clip-time-input"
                        placeholder="00:10 或 10"
                        value={clipStart}
                        disabled={splitChapters}
                        onChange={e => setClipStart(e.target.value)}
                        aria-label={tr('片段开始时间', 'Clip start time')}
                      />
                    </label>
                    <label className="download-options-field">
                      <span>{tr('结束', 'End')}</span>
                      <input
                        className="sync-input clip-time-input"
                        placeholder="留空到结尾"
                        value={clipEnd}
                        disabled={splitChapters}
                        onChange={e => setClipEnd(e.target.value)}
                        aria-label={tr('片段结束时间', 'Clip end time')}
                      />
                    </label>
                    <label className="download-options-check">
                      <input
                        type="checkbox"
                        checked={splitChapters}
                        disabled={!(result.chapters?.length)}
                        onChange={e => {
                          const next = e.target.checked
                          setSplitChapters(next)
                          if (next) {
                            setClipStart('')
                            setClipEnd('')
                          }
                        }}
                      />
                      <span>{tr('按章节拆分为多个文件', 'Split by chapters')}</span>
                    </label>
                  </div>
                  <div className="sync-hint download-options-hint">
                    {splitChapters
                      ? `将按当前解析到的 ${result.chapters?.length || 0} 个章节拆分为独立文件并放入同名子目录。`
                      : (result.chapters?.length
                        ? `可填写秒数或 mm:ss / hh:mm:ss 截取任意片段；留空表示完整下载。当前解析到 ${result.chapters.length} 个章节，可勾选拆分。`
                        : '可填写秒数或 mm:ss / hh:mm:ss 截取任意片段；留空表示完整下载。当前未解析到章节，解析到章节后可勾选拆分。')}
                  </div>
                </div>
              )}

              <div className="playlist-toolbar">
                <button
                  className="primary-btn small quick-download-best"
                  onClick={onQuickDownloadBest}
                  disabled={!hasAnyFormat}
                  title={tr('自动选择最高画质并加入下载队列', 'Pick the best quality and add to queue')}
                >
                  {Icon.bolt}
                  <span>{tr('一键入队最佳画质', 'Queue best quality')}</span>
                </button>
                <button className="ghost-btn small" onClick={onLoadPlaylist} disabled={playlistLoading}>
                  {playlistLoading ? tr('正在读取合集…', 'Loading playlist…') : tr('合集 / 主页选条目', 'Playlist / channel')}
                </button>
                <span className="playlist-hint">
                  {tr('支持播放列表、合集、频道主页、B 站 UP 主空间与抖音用户主页，可勾选后批量入队', 'Supports playlists, collections, channel pages, Bilibili UP spaces and Douyin user pages; select items to queue in bulk')}
                </span>
              </div>

              {playlistItems && (
                <div className="playlist-panel">
                  {playlistChannel && (
                    <div className="playlist-channel">
                      {playlistChannel.avatar && (
                        <img
                          className="playlist-channel-avatar"
                          src={proxyUrl(playlistChannel.avatar, playlistChannel.url || result.webpageUrl)}
                          alt=""
                        />
                      )}
                      <div className="playlist-channel-main">
                        <div className="playlist-channel-name">
                          {playlistChannel.title || playlistChannel.uploader || '合集 / 主页'}
                          {playlistChannel.source && <span className="playlist-chip">{playlistChannel.source}</span>}
                          {playlistChannel.total > 0 && (
                            <span className="playlist-chip">共 {playlistChannel.total} 条</span>
                          )}
                        </div>
                        {playlistChannel.uploader && playlistChannel.uploader !== playlistChannel.title && (
                          <div className="playlist-channel-sub">{playlistChannel.uploader}</div>
                        )}
                      </div>
                    </div>
                  )}
                  <div className="playlist-head">
                    <span className="playlist-title">
                      合集条目 <span className="me-count">{playlistItems.length}</span>
                      {playlistVisible.length !== playlistItems.length && (
                        <span className="playlist-hint"> · 当前显示 {playlistVisible.length}</span>
                      )}
                    </span>
                    <div className="toolbar">
                      <button className="ghost-btn small" onClick={() => setVisiblePlaylist(true)}>全选</button>
                      <button className="ghost-btn small" onClick={() => setVisiblePlaylist(false)}>全不选</button>
                      <button className="ghost-btn small" onClick={() => setAllPlaylist(true)}>全部</button>
                      <button className="ghost-btn small" onClick={invertPlaylistSelection}>反选</button>
                      <button
                        className="ghost-btn small"
                        onClick={() => resetPlaylistState()}
                      >
                        收起
                      </button>
                    </div>
                  </div>
                  <div className="playlist-tools">
                    <input
                      className="url-input slim playlist-search"
                      placeholder="搜索标题、站点或链接"
                      value={playlistQuery}
                      onChange={e => setPlaylistQuery(e.target.value)}
                      aria-label="搜索合集条目"
                    />
                    <select
                      className="setting-select playlist-sort"
                      value={playlistSort}
                      onChange={e => setPlaylistSort(e.target.value as 'default' | 'title' | 'duration-desc' | 'duration-asc')}
                      aria-label="合集排序"
                    >
                      <option value="default">默认顺序</option>
                      <option value="title">按标题</option>
                      <option value="duration-desc">时长从长到短</option>
                      <option value="duration-asc">时长从短到长</option>
                    </select>
                    <label className="playlist-filter-check">
                      <input
                        type="checkbox"
                        checked={playlistOnlyNew}
                        onChange={e => setPlaylistOnlyNew(e.target.checked)}
                      />
                      <span>仅未下载</span>
                    </label>
                  </div>
                  {playlistVisible.length === 0 ? (
                    <div className="empty">
                      {playlistItems.length === 0 ? '没有可选择的条目' : '没有符合筛选条件的条目'}
                    </div>
                  ) : (
                    <div className="playlist-list">
                      {playlistVisible.map(({ it, index }) => (
                        <label className="playlist-row" key={`${it.url}-${index}`}>
                          <input
                            type="checkbox"
                            checked={playlistChecked[index] ?? true}
                            onChange={() => togglePlaylistItem(index)}
                          />
                          <span className="playlist-index">{index + 1}</span>
                          <span className="playlist-name" title={it.title || it.url}>{it.title || it.url}</span>
                          <span className="playlist-meta">
                            {it.liveReplay && <span className="playlist-chip">直播回放</span>}
                            {it.source && <span className="playlist-chip">{it.source}</span>}
                            {(it.duration || 0) > 0 && (
                              <span className="playlist-duration">{fmtDuration(it.duration || 0)}</span>
                            )}
                          </span>
                        </label>
                      ))}
                    </div>
                  )}
                  {playlistItems.length > 0 && (
                    <div className="playlist-foot">
                      <span className="playlist-count">已选择 {selectedPlaylistCount} / {playlistItems.length}</span>
                      <div className="toolbar">
                        {playlistHasMore && (
                          <button
                            className="ghost-btn small"
                            disabled={playlistLoadingMore}
                            onClick={onLoadMorePlaylist}
                          >
                            {playlistLoadingMore ? '加载中…' : '加载更多'}
                          </button>
                        )}
                        <button
                          className="ghost-btn small"
                          disabled={selectedPlaylistCount === 0}
                          onClick={onPlaySelectedPlaylist}
                        >
                          播放所选 ({selectedPlaylistCount})
                        </button>
                        <button
                          className="primary-btn small"
                          disabled={selectedPlaylistCount === 0 || playlistAdding}
                          onClick={onAddSelectedPlaylist}
                        >
                          {playlistAdding ? '加入中…' : `加入所选 (${selectedPlaylistCount})`}
                        </button>
                      </div>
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
              <h2 className="me-title">{tr('解析历史', 'Parse history')} <span className="me-count">{history.length}</span></h2>
              <div className="toolbar">
                <button
                  className={`ghost-btn small ${favoriteOnly ? 'active' : ''}`}
                  onClick={() => setFavoriteOnly(v => !v)}
                  aria-pressed={favoriteOnly}
                >
                  {tr('仅看收藏', 'Favorites only')}
                </button>
                <button className="ghost-btn small" onClick={onExportHistory} disabled={!history.length}>
                  {tr('导出 CSV', 'Export CSV')}
                </button>
                <button
                  className="ghost-btn small"
                  onClick={onClearUnfavorited}
                  disabled={!history.some(h => !h.favorite)}
                >
                  {tr('清空未收藏', 'Clear unfavorited')}
                </button>
                <button className="ghost-btn small" onClick={onClearHistory} disabled={!history.length}>
                  {tr('清空全部', 'Clear all')}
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
              <div className="empty history-empty">暂无解析历史</div>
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
        <main className="main me-page" id="main-content" tabIndex={-1}>
          <section className="me-head">
            <div className="me-avatar">{Icon.user}</div>
            <div>
              <div className="me-name">{tr('本地用户', 'Local user')}</div>
              <div className="me-subtitle">VSP 解析 {androidTag || tr('加载中…', 'Loading…')}</div>
            </div>
          </section>

          <section className="me-section" aria-labelledby="queue-title">
            <div className="section-head">
              <h2 className="me-title" id="queue-title">{tr('下载与文件', 'Downloads')} <span className="me-count">{visibleQueueTasks.length}</span></h2>
              <div className="toolbar">
                {queueTab === 'queue' && (
                  <button
                    className="ghost-btn small"
                    disabled={!tasks.some(t => !t.ephemeral && t.status === 'error' && t.error !== '已取消')}
                    onClick={onRetryFailed}
                  >
                    {tr('重试失败', 'Retry failed')}
                  </button>
                )}
                {queueTab === 'done' && (
                  <button
                    className="ghost-btn small"
                    disabled={doneQueueTasks.length === 0}
                    onClick={onClearFinished}
                  >
                    {tr('清理已完成', 'Clear downloaded')}
                  </button>
                )}
              </div>
            </div>
            <div className="queue-tabs" role="tablist" aria-label={tr('下载与文件', 'Downloads')}>
              <button
                className={`queue-tab ${queueTab === 'queue' ? 'active' : ''}`}
                role="tab"
                aria-selected={queueTab === 'queue'}
                onClick={() => setQueueTab('queue')}
              >
                {tr('下载队列', 'Queue')} <span>{activeQueueTasks.length}</span>
              </button>
              <button
                className={`queue-tab ${queueTab === 'done' ? 'active' : ''}`}
                role="tab"
                aria-selected={queueTab === 'done'}
                onClick={() => setQueueTab('done')}
              >
                {tr('已下载', 'Downloaded')} <span>{doneQueueTasks.length}</span>
              </button>
            </div>
            {visibleQueueTasks.length === 0 && (
              <div className="empty">
                {queueTab === 'done' ? tr('暂无已下载任务', 'No downloaded items') : tr('暂无下载任务', 'No download tasks')}
              </div>
            )}
            {visibleQueueTasks.map(t => (
              <div className="task" key={t.taskId}>
                <div className="task-info">
                  <span className="task-title" title={t.title}>{t.title || t.url}</span>
                  <span className="task-info-right">
                    {(t.priority || 0) >= 1 && <span className="task-priority">高优先级</span>}
                    <span className={`task-status ${t.status}`}>{taskStatusText(t)}</span>
                  </span>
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
                        <button
                          className={`tiny-btn${(t.priority || 0) >= 1 ? ' active' : ''}`}
                          onClick={() => onSetPriority(t.taskId, (t.priority || 0) >= 1 ? 0 : 1)}
                          title="高优先级任务会先于普通任务开始"
                        >
                          {(t.priority || 0) >= 1 ? '普通' : '优先'}
                        </button>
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
                {t.status === 'done' && (t.postNotes || t.finalPath || t.audioPath || t.coverPath || t.nfoPath || t.m3uPath || t.outputKind === 'directory' || (t.outputFiles?.length || 0) > 0) && (
                  <div className="task-post">
                    {t.postNotes && <div className="task-post-note">{t.postNotes}</div>}
                    {t.finalPath && (
                      <div className="task-post-path" title={t.finalPath}>
                        {t.outputKind === 'directory' ? '归档目录：' : '归档位置：'}{t.finalPath}
                      </div>
                    )}
                    {t.outputKind === 'directory' && (t.outputFiles?.length || 0) > 0 && (
                      <div className="task-post-files">
                        已拆分为 {t.outputFiles!.length} 个文件：
                        {t.outputFiles!.slice(0, 6).map((f, i) => (
                          <span className="task-post-file" key={`${f}-${i}`} title={f}>{f}</span>
                        ))}
                        {t.outputFiles!.length > 6 && (
                          <span className="task-post-file">等 {t.outputFiles!.length} 个</span>
                        )}
                      </div>
                    )}
                    {t.audioPath && <div className="task-post-path" title={t.audioPath}>音频：{t.audioPath}</div>}
                    {t.coverPath && <div className="task-post-path" title={t.coverPath}>封面：{t.coverPath}</div>}
                    {t.nfoPath && <div className="task-post-path" title={t.nfoPath}>NFO：{t.nfoPath}</div>}
                    {t.m3uPath && <div className="task-post-path" title={t.m3uPath}>播放列表：{t.m3uPath}</div>}
                  </div>
                )}
              </div>
            ))}
          </section>

          <section className="me-section" aria-labelledby="settings-title">
            <h2 className="me-title" id="settings-title">{tr('设置', 'Settings')}</h2>
            <div className="setting-row static">
              <span className="setting-icon">{Icon.subtitle}</span>
              <span className="setting-label">{tr('界面语言', 'Language')}</span>
              <select
                className="setting-select"
                value={lang}
                onChange={e => onChangeLang(e.target.value === 'en' ? 'en' : 'zh')}
                aria-label={tr('界面语言', 'Interface language')}
              >
                <option value="zh">简体中文</option>
                <option value="en">English</option>
              </select>
            </div>
            <div className="setting-row" onClick={onToggleTheme}>
              <span className="setting-icon">{dark ? Icon.moon : Icon.sun}</span>
              <span className="setting-label">{tr('外观', 'Appearance')}</span>
              <span className="setting-value">{dark ? tr('深色', 'Dark') : tr('浅色', 'Light')}</span>
            </div>
            <div className="setting-row static">
              <span className="setting-icon">{Icon.subtitle}</span>
              <span className="setting-label">{tr('主题色', 'Accent color')}</span>
              <select
                className="setting-select"
                value={accentTheme}
                onChange={e => onAccentChange(e.target.value)}
                aria-label={tr('主题色', 'Accent color')}
              >
                <option value="amber">{tr('琥珀黄', 'Amber')}</option>
                <option value="pink">{tr('樱花粉', 'Sakura pink')}</option>
              </select>
            </div>
            <div className="setting-row" onClick={() => fetch('/api/open-folder')}>
              <span className="setting-icon">{Icon.folder}</span>
              <span className="setting-label">{tr('下载目录', 'Download folder')}</span>
              <span className="setting-value path">{saveDir || tr('打开', 'Open')}</span>
            </div>
            <div className="setting-row static">
              <span className="setting-icon">{Icon.concurrent}</span>
              <span className="setting-label">{tr('同时下载数', 'Concurrent downloads')}</span>
              <select
                className="setting-select"
                value={maxConcurrent}
                onChange={e => onConcurrencyChange(e.target.value)}
                aria-label={tr('同时下载数', 'Concurrent downloads')}
              >
                {[1, 2, 3, 4, 5, 6].map(n => (
                  <option key={n} value={n}>{n} {tr('个', '')}</option>
                ))}
              </select>
            </div>
            <div className="setting-row" onClick={onToggleAutoSubtitles}>
              <span className="setting-icon">{Icon.subtitle}</span>
              <span className="setting-label">{tr('随视频自动保存字幕', 'Auto-save subtitles with video')}</span>
              <span className="setting-value">{autoSubtitles ? tr('已开启', 'On') : tr('已关闭', 'Off')}</span>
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
            <div className="setting-row static">
              <span className="setting-label">完成后归档目录</span>
              <input
                className="sync-input setting-input"
                value={postArchiveDir}
                placeholder="留空不归档"
                onChange={e => setPostArchiveDir(e.target.value)}
                onBlur={() => saveSafeConfig({ postArchiveDir }, '归档目录已保存')}
                onKeyDown={e => { if (e.key === 'Enter') (e.target as HTMLInputElement).blur() }}
                aria-label="下载完成后归档目录"
              />
            </div>
            <div className="setting-row" onClick={() => onTogglePostOption('postConvertAudio')}>
              <span className="setting-label">完成后转为 MP3 音频</span>
              <span className="setting-value">{postConvertAudio ? '已开启' : '已关闭'}</span>
            </div>
            <div className="setting-row" onClick={() => onTogglePostOption('postExtractCover')}>
              <span className="setting-label">完成后提取封面</span>
              <span className="setting-value">{postExtractCover ? '已开启' : '已关闭'}</span>
            </div>
            <div className="setting-row" onClick={() => onTogglePostOption('postWriteNfo')}>
              <span className="setting-label">完成后写入 NFO 媒体信息</span>
              <span className="setting-value">{postWriteNfo ? '已开启' : '已关闭'}</span>
            </div>
            <div className="setting-row" onClick={() => onTogglePostOption('postWriteM3u')}>
              <span className="setting-label">完成后追加到 M3U 播放列表</span>
              <span className="setting-value">{postWriteM3u ? '已开启' : '已关闭'}</span>
            </div>
            <div className="setting-row" onClick={() => onTogglePostOption('postCleanupTemp')}>
              <span className="setting-label">完成后清理过期临时文件</span>
              <span className="setting-value">{postCleanupTemp ? '已开启' : '已关闭'}</span>
            </div>
            <div className="sync-hint setting-hint">
              下载完成后处理在任务完成时执行：归档保留条目的分类子目录，可转 MP3（缺少 ffmpeg 时自动降级为 M4A）、提取封面、写入 NFO、追加 M3U 播放列表，并清理过期的 .part / .ytdl / .tmp 临时文件。
            </div>
            {!isStandalone && (
              <div className="setting-row" onClick={onInstallClick}>
                <span className="setting-icon">{Icon.install}</span>
                <span className="setting-label">安装到主屏幕（PWA）</span>
                <span className="setting-value">{installPrompt ? '点此安装' : '查看方法'}</span>
              </div>
            )}
          </section>

          <section className="me-section" aria-labelledby="ai-settings-title">
            <div className="section-head">
              <h2 className="me-title" id="ai-settings-title">AI 字幕与摘要</h2>
              <span className={`ai-status-badge${aiConfig.configured ? ' ready' : ''}`}>
                {aiConfig.configured ? '已配置' : '未配置'}
              </span>
            </div>
            <div className="sync-card ai-config-card">
              <div className="sync-hint">
                使用 OpenAI 兼容接口完成语音转写字幕、字幕翻译（可双语）与内容摘要。API Key 仅保存在本机，页面只显示脱敏结果；可在预览页直接调用这些能力。
              </div>
              <div className="ai-config-grid">
                <label>
                  <span>服务地址（Base URL）</span>
                  <input
                    className="sync-input"
                    placeholder="https://api.openai.com/v1"
                    value={aiBaseUrl}
                    onChange={e => setAiBaseUrl(e.target.value)}
                    aria-label="AI 服务地址"
                  />
                </label>
                <label>
                  <span>API Key</span>
                  <input
                    className="sync-input"
                    type="password"
                    autoComplete="off"
                    placeholder={aiConfig.hasKey ? `已保存：${aiConfig.apiKeyMasked}（留空保持不变）` : 'sk-...'}
                    value={aiApiKey}
                    onChange={e => setAiApiKey(e.target.value)}
                    aria-label="AI API Key"
                  />
                </label>
                <label>
                  <span>对话模型（翻译 / 摘要）</span>
                  <input
                    className="sync-input"
                    placeholder="gpt-4o-mini"
                    value={aiChatModel}
                    onChange={e => setAiChatModel(e.target.value)}
                    aria-label="AI 对话模型"
                  />
                </label>
                <label>
                  <span>转写模型（语音转字幕）</span>
                  <input
                    className="sync-input"
                    placeholder="whisper-1"
                    value={aiTranscribeModel}
                    onChange={e => setAiTranscribeModel(e.target.value)}
                    aria-label="AI 转写模型"
                  />
                </label>
              </div>
              <div className="sync-manual ai-config-actions">
                <button
                  className="primary-btn small"
                  disabled={aiSaving}
                  onClick={() => onSaveAiConfig(false)}
                >
                  {aiSaving ? '保存中…' : '保存 AI 配置'}
                </button>
                <button
                  className="ghost-btn small"
                  disabled={aiTesting}
                  onClick={onTestAiConfig}
                >
                  {aiTesting ? '测试中…' : '测试连接'}
                </button>
                {aiConfig.hasKey && (
                  <button
                    className="ghost-btn small"
                    disabled={aiSaving}
                    onClick={() => onSaveAiConfig(true)}
                  >
                    清除 API Key
                  </button>
                )}
                <span className="sync-hint ai-key-state">
                  {aiConfig.hasKey ? `当前 Key：${aiConfig.apiKeyMasked}` : '尚未保存 API Key'}
                </span>
              </div>
            </div>
          </section>

          <MeNetworkPanel
            setToast={setToast}
            iconBolt={Icon.bolt}
            iconClose={Icon.close}
          />

          <MaintenancePanel setToast={setToast} lang={lang} />

          <section className="me-section">
            <div className="section-head">
              <h2 className="me-title">{tr('跨设备同步', 'Cross-device sync')}</h2>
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
            <div className="about-note">与 App 共用解析和下载引擎，版本号取自 version.json。</div>
          </section>

          <div className="me-footer">VSP 解析 {androidTag || '—'} · 基于 yt-dlp</div>
        </main>
      )}

      <nav className="mobile-tabbar" aria-label={tr('主导航', 'Main navigation')}>
        <button
          className={`tab-item ${page === 'home' ? 'active' : ''}`}
          onClick={() => setPage('home')}
          aria-current={page === 'home' ? 'page' : undefined}
        >
          {Icon.home}<span>{tr('首页', 'Home')}</span>
        </button>
        <button
          className={`tab-item ${page === 'me' ? 'active' : ''}`}
          onClick={() => setPage('me')}
          aria-current={page === 'me' ? 'page' : undefined}
        >
          {Icon.user}<span>{tr('我的', 'Me')}</span>
        </button>
      </nav>

      {toast && <div className="toast" role="status" aria-live="polite">{toast}</div>}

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

      {preview && previewCurrentItem && (
        <div className="modal" onClick={closePreview}>
          <div className="modal-body preview-modal" onClick={e => e.stopPropagation()}>
            <div className="modal-head">
              <div className="preview-head-info">
                <span className="modal-title">{previewCurrentItem.title || previewCurrentItem.pageTitle || '媒体预览'}</span>
                {preview.items.length > 1 && (
                  <span className="preview-queue-pos">{preview.index + 1} / {preview.items.length}</span>
                )}
              </div>
              <button className="icon-btn modal-close" onClick={closePreview} title="关闭">
                {Icon.close}
              </button>
            </div>
            <div className="preview-stage">
              {preview.loading && (
                <div className="preview-state">正在解析播放地址…</div>
              )}
              {!preview.loading && preview.error && (
                <div className="preview-state error">
                  <span>{preview.error}</span>
                  <div className="toolbar">
                    <button className="ghost-btn small" onClick={retryPreview}>重试</button>
                    <button className="ghost-btn small" onClick={closePreview}>关闭</button>
                  </div>
                </div>
              )}
              {!preview.loading && !preview.error && preview.url && preview.mediaFormat === 'video' && (
                <>
                  <video
                    key={`video-${preview.id}-${preview.playbackKey}`}
                    ref={setMediaElement}
                    src={preview.url}
                    controls
                    autoPlay
                    playsInline
                    onPlay={handlePreviewPlay}
                    onPause={handlePreviewPause}
                    onTimeUpdate={handlePreviewTimeUpdate}
                    onLoadedMetadata={handlePreviewSeeked}
                    onSeeked={handlePreviewSeeked}
                    onEnded={handlePreviewEnded}
                    onError={handlePreviewMediaError}
                  />
                  {preview.subtitleText && (
                    <div
                      className="preview-subtitle-overlay"
                      style={{
                        fontSize: `${((15 * subtitleFontScalePct) / 100).toFixed(1)}px`,
                        bottom: `${Math.round(16 + subtitleBottomPct * 2.2)}px`,
                        background: subtitleBg ? 'rgba(0, 0, 0, 0.65)' : 'transparent',
                        textShadow: subtitleStroke
                          ? '0 0 4px #000, 0 0 4px #000, 1px 1px 2px #000, -1px -1px 2px #000'
                          : 'none',
                      }}
                    >
                      {preview.subtitleText}
                    </div>
                  )}
                  {danmakuEnabled && activeDanmaku.length > 0 && (
                    <div className="danmaku-layer" style={{ opacity: danmakuOpacity }} aria-hidden="true">
                      {activeDanmaku.map(d => (
                        <span
                          key={d.id}
                          className={`danmaku-item${d.mode === 4 ? ' bottom' : d.mode === 5 ? ' top' : ''}`}
                          style={{
                            top: d.mode === 4 ? undefined : `${d.top}%`,
                            bottom: d.mode === 4 ? `${6 + (d.top % 20)}%` : undefined,
                            color: d.color,
                            animationDuration: `${d.duration}s`,
                          }}
                          onAnimationEnd={() => setActiveDanmaku(prev => prev.filter(x => x.id !== d.id))}
                        >
                          {d.text}
                        </span>
                      ))}
                    </div>
                  )}
                  {preview.audioUrl && (
                    <audio
                      key={`slave-${preview.id}-${preview.playbackKey}`}
                      ref={setSlaveAudioElement}
                      src={preview.audioUrl}
                      preload="auto"
                      aria-hidden="true"
                      style={{ display: 'none' }}
                    />
                  )}
                </>
              )}
              {!preview.loading && !preview.error && preview.url && preview.mediaFormat === 'audio' && (
                <audio
                  key={`audio-${preview.id}-${preview.playbackKey}`}
                  ref={setMediaElement}
                  src={preview.url}
                  controls
                  autoPlay
                  onPlay={handlePreviewPlay}
                  onPause={handlePreviewPause}
                  onTimeUpdate={handlePreviewTimeUpdate}
                  onLoadedMetadata={handlePreviewSeeked}
                  onSeeked={handlePreviewSeeked}
                  onEnded={handlePreviewEnded}
                  onError={handlePreviewMediaError}
                  style={{ width: '100%' }}
                />
              )}
              {!preview.loading && !preview.error && preview.url && preview.mediaFormat === 'image' && (
                <img
                  key={`image-${preview.id}-${preview.playbackKey}`}
                  src={preview.url}
                  alt={previewCurrentItem.title || ''}
                />
              )}
            </div>
            <div className="preview-controls">
              {preview.notice && <div className="preview-notice">{preview.notice}</div>}
              <div className="preview-control-row">
                <span className="preview-control-label">播放队列</span>
                <button
                  className="ghost-btn small"
                  disabled={preview.items.length <= 1 || preview.loading}
                  onClick={() => stepPreview(-1)}
                >
                  上一项
                </button>
                <button
                  className="ghost-btn small"
                  disabled={preview.items.length <= 1 || preview.loading}
                  onClick={() => stepPreview(1)}
                >
                  下一项
                </button>
                <button className="ghost-btn small" onClick={cyclePreviewQueueMode}>
                  {previewQueueModeLabel(queueMode)}
                </button>
                <button
                  className="ghost-btn small"
                  disabled={preview.loading || !preview.url || preview.mediaFormat === 'image'}
                  onClick={stopPreviewPlayback}
                >
                  停止
                </button>
              </div>
              {preview.items.length > 1 && (
                <div className="preview-queue-list" role="list">
                  {preview.items.map((it, i) => (
                    <button
                      key={`${it.pageUrl}-${it.formatId}-${i}`}
                      className={`preview-queue-item${i === preview.index ? ' active' : ''}`}
                      disabled={preview.loading && i === preview.index}
                      onClick={() => selectPreviewIndex(i)}
                      title={it.title}
                    >
                      <span className="preview-queue-index">{i + 1}</span>
                      <span className="preview-queue-name">{it.title || it.pageUrl}</span>
                    </button>
                  ))}
                </div>
              )}
              {(preview.mediaFormat === 'video' || preview.mediaFormat === 'audio') && !preview.loading && !preview.error && previewChapters.length > 0 && (
                <div className="preview-chapter-panel" role="group" aria-label={tr('章节', 'Chapters')}>
                  <div className="preview-control-row">
                    <span className="preview-control-label">{tr('章节', 'Chapters')}</span>
                    <div className="preview-sub-chips">
                      {previewChapters.map((ch, i) => (
                        <button
                          key={`${ch.start}-${i}`}
                          className={`preview-chip${i === activeChapterIndex ? ' active' : ''}`}
                          onClick={() => seekPreviewTo(ch.start)}
                          title={`${fmtDuration(ch.start)} ${ch.title}`}
                          aria-current={i === activeChapterIndex ? 'true' : undefined}
                        >
                          {fmtDuration(ch.start)} · {ch.title}
                        </button>
                      ))}
                    </div>
                  </div>
                </div>
              )}
              {preview.mediaFormat === 'video' && !preview.loading && !preview.error && previewAudioTracks.length > 0 && (
                <div className="preview-track-panel" role="group" aria-label={tr('音轨选择', 'Audio track')}>
                  <div className="preview-control-row">
                    <span className="preview-control-label">{tr('音轨', 'Audio track')}</span>
                    <div className="preview-sub-chips">
                      <button
                        className={`preview-chip${!previewCurrentItem.audioFormatId ? ' active' : ''}`}
                        onClick={() => void choosePreviewAudioTrack('')}
                      >
                        {tr('默认音轨', 'Default')}
                      </button>
                      {previewAudioTracks.map(track => (
                        <button
                          key={track.formatId}
                          className={`preview-chip${previewCurrentItem.audioFormatId === track.formatId ? ' active' : ''}`}
                          onClick={() => void choosePreviewAudioTrack(track.formatId)}
                          title={`${track.label}${track.language ? ' · ' + track.language : ''}${track.ext ? ' · ' + track.ext : ''}`}
                        >
                          {track.label}
                          {track.language ? ` · ${track.language}` : ''}
                          {(track.bitrate || 0) > 0 ? ` · ${Math.round(track.bitrate || 0)}k` : ''}
                        </button>
                      ))}
                    </div>
                  </div>
                </div>
              )}
              {preview.mediaFormat === 'video' && !preview.loading && !preview.error && (
                <div className="preview-danmaku-panel">
                  <div className="preview-control-row">
                    <span className="preview-control-label">实时弹幕</span>
                    <button
                      className={`preview-chip${danmakuEnabled ? ' active' : ''}`}
                      onClick={togglePreviewDanmaku}
                    >
                      {danmakuEnabled ? '已开启' : '开启（B 站）'}
                    </button>
                    {danmakuEnabled && (
                      <>
                        {danmakuLoading && <span className="preview-control-value">加载中…</span>}
                        {!danmakuLoading && !danmakuError && (
                          <span className="preview-control-value">{danmakuCount} 条</span>
                        )}
                        {danmakuError && (
                          <span className="preview-error-text">
                            {danmakuError}
                            <button className="link-btn" onClick={retryPreviewDanmaku}>重试</button>
                          </span>
                        )}
                      </>
                    )}
                  </div>
                  {danmakuEnabled && (
                    <>
                      <div className="preview-control-row">
                        <span className="preview-control-label">透明度</span>
                        <input
                          type="range"
                          min={0.2}
                          max={1}
                          step={0.05}
                          value={danmakuOpacity}
                          onChange={e => {
                            const v = Number(e.target.value)
                            setDanmakuOpacity(v)
                            try { localStorage.setItem('vsp.danmakuOpacity', String(v)) } catch { /* ignore */ }
                          }}
                          aria-label="弹幕透明度"
                        />
                        <span className="preview-control-value">{Math.round(danmakuOpacity * 100)}%</span>
                        <span className="preview-control-label">速度</span>
                        <input
                          type="range"
                          min={4}
                          max={15}
                          step={1}
                          value={danmakuSpeed}
                          onChange={e => {
                            const v = Number(e.target.value)
                            setDanmakuSpeed(v)
                            try { localStorage.setItem('vsp.danmakuSpeed', String(v)) } catch { /* ignore */ }
                          }}
                          aria-label="弹幕滚动速度"
                        />
                        <span className="preview-control-value">{danmakuSpeed} 秒</span>
                      </div>
                      <div className="preview-control-row">
                        <span className="preview-control-label">屏蔽词</span>
                        <input
                          className="sync-input setting-input compact"
                          placeholder="多个词用逗号分隔"
                          value={danmakuBlock}
                          onChange={e => {
                            const v = e.target.value
                            setDanmakuBlock(v)
                            try { localStorage.setItem('vsp.danmakuBlock', v) } catch { /* ignore */ }
                          }}
                          aria-label="弹幕屏蔽词"
                        />
                      </div>
                    </>
                  )}
                </div>
              )}
              <div className="preview-control-row">
                <span className="preview-control-label">定时停止</span>
                {[15, 30, 60, 90].map(mins => (
                  <button
                    key={mins}
                    className="preview-chip"
                    onClick={() => startPreviewSleep(mins)}
                  >
                    {mins} 分钟
                  </button>
                ))}
                <button
                  className={`preview-chip${preview.stopAfterCurrent ? ' active' : ''}`}
                  onClick={togglePreviewStopAfterCurrent}
                >
                  播完当前停止
                </button>
                <button
                  className="preview-chip"
                  disabled={preview.sleepDeadline <= 0 && !preview.stopAfterCurrent}
                  onClick={cancelPreviewSleep}
                >
                  取消定时
                </button>
                <span className="preview-control-value">
                  {previewSleepLabel(sleepRemainingMs, preview.stopAfterCurrent, preview.sleepDeadline)}
                </span>
              </div>
              {preview.mediaFormat === 'video' && !preview.loading
                && (previewCurrentItem.subtitles.length > 0
                  || preview.subtitleCues.length > 0
                  || preview.subtitleLoading
                  || !!preview.subtitleError) && (
                <div className="preview-subtitle-panel">
                  <div className="preview-control-row">
                    <span className="preview-control-label">在线字幕</span>
                    {previewCurrentItem.subtitles.length > 0 ? (
                      <div className="preview-sub-chips">
                        <button
                          className={`preview-chip${!preview.subtitleLoading && !preview.subtitleName && !preview.subtitleLang ? ' active' : ''}`}
                          onClick={() => choosePreviewSubtitle('')}
                        >
                          关闭字幕
                        </button>
                        {previewCurrentItem.subtitles.map(opt => {
                          const active = preview.subtitleLang === opt.code
                            || (!!preview.subtitleLabel && preview.subtitleLabel === (opt.name || opt.code))
                          return (
                            <button
                              key={opt.code || opt.name}
                              className={`preview-chip${active ? ' active' : ''}`}
                              onClick={() => choosePreviewSubtitle(opt.code)}
                              title={opt.name || opt.code}
                            >
                              {opt.name || opt.code}
                              {opt.auto ? ' · 自动' : ''}
                            </button>
                          )
                        })}
                      </div>
                    ) : (
                      <span className="preview-control-value">当前条目没有可用在线字幕</span>
                    )}
                    {preview.subtitleLoading && (
                      <span className="preview-control-value">字幕加载中…</span>
                    )}
                    {!preview.subtitleLoading && preview.subtitleError && (
                      <span className="preview-error-text">
                        {preview.subtitleError}
                        <button className="link-btn" onClick={retryPreviewSubtitle}>重试</button>
                      </span>
                    )}
                  </div>
                  {(previewCurrentItem.subtitles.length > 0 || preview.subtitleCues.length > 0) && (
                    <>
                      <div className="preview-control-row">
                        <span className="preview-control-label">字幕延迟</span>
                        <button className="ghost-btn small" onClick={() => changeSubtitleDelay(-500)}>-0.5s</button>
                        <button className="ghost-btn small" onClick={() => changeSubtitleDelay(-100)}>-0.1s</button>
                        <span className="preview-control-value">
                          {subtitleDelayMs > 0 ? '+' : ''}{(subtitleDelayMs / 1000).toFixed(1)}s
                        </span>
                        <button className="ghost-btn small" onClick={() => changeSubtitleDelay(100)}>+0.1s</button>
                        <button className="ghost-btn small" onClick={() => changeSubtitleDelay(500)}>+0.5s</button>
                        <button
                          className="ghost-btn small"
                          disabled={subtitleDelayMs === 0}
                          onClick={() => changeSubtitleDelay(-subtitleDelayMs)}
                        >
                          归零
                        </button>
                      </div>
                      <div className="preview-control-row">
                        <span className="preview-control-label">字幕样式</span>
                        <span className="preview-control-value">字号</span>
                        <button className="ghost-btn small" onClick={() => changeSubtitleScale(-10)}>−</button>
                        <span className="preview-control-value">{subtitleFontScalePct}%</span>
                        <button className="ghost-btn small" onClick={() => changeSubtitleScale(10)}>+</button>
                        <button
                          className={`preview-chip${subtitleStroke ? ' active' : ''}`}
                          onClick={() => onToggleSubtitleOption('subtitleStroke')}
                        >
                          描边
                        </button>
                        <button
                          className={`preview-chip${subtitleBg ? ' active' : ''}`}
                          onClick={() => onToggleSubtitleOption('subtitleBg')}
                        >
                          背景
                        </button>
                        <span className="preview-control-value">底部位置</span>
                        <button className="ghost-btn small" onClick={() => changeSubtitleBottom(-10)}>−</button>
                        <span className="preview-control-value">{subtitleBottomPct}%</span>
                        <button className="ghost-btn small" onClick={() => changeSubtitleBottom(10)}>+</button>
                      </div>
                    </>
                  )}
                </div>
              )}
              {preview.mediaFormat !== 'image' && !preview.loading && !preview.error && (
                <div className="preview-ai-panel" aria-label="AI 字幕与摘要">
                  <div className="preview-control-row">
                    <span className="preview-control-label">AI 字幕</span>
                    <button
                      className="primary-btn small"
                      disabled={!!previewAiBusy}
                      onClick={onPreviewAiTranscribe}
                    >
                      {previewAiBusy === 'transcribe' ? '转写中…' : '语音转写字幕'}
                    </button>
                    <span className="preview-control-value">
                      {aiConfig.configured ? '使用已配置的 AI 服务' : '需先在「我的 → AI 字幕与摘要」配置服务与 Key'}
                    </span>
                  </div>
                  <div className="preview-control-row">
                    <span className="preview-control-label">AI 翻译</span>
                    <select
                      className="setting-select ai-lang-select"
                      value={previewAiTargetLang}
                      disabled={!!previewAiBusy}
                      onChange={e => setPreviewAiTargetLang(e.target.value)}
                      aria-label="AI 翻译目标语言"
                    >
                      <option value="zh-CN">简体中文</option>
                      <option value="zh-TW">繁体中文</option>
                      <option value="en">English</option>
                      <option value="ja">日本語</option>
                      <option value="ko">한국어</option>
                    </select>
                    <label className="preview-ai-check">
                      <input
                        type="checkbox"
                        checked={previewAiBilingual}
                        disabled={!!previewAiBusy}
                        onChange={e => setPreviewAiBilingual(e.target.checked)}
                      />
                      <span>双语字幕（原文 + 译文）</span>
                    </label>
                    <button
                      className="ghost-btn small"
                      disabled={!!previewAiBusy}
                      onClick={onPreviewAiTranslate}
                    >
                      {previewAiBusy === 'translate' ? '翻译中…' : '翻译当前字幕'}
                    </button>
                    <span className="preview-control-value">
                      {previewSubtitleSourceSrt.trim() || preview.subtitleCues.length > 0
                        ? '将基于当前加载或生成的 SRT 字幕翻译'
                        : '请先加载在线字幕或转写 AI 字幕'}
                    </span>
                  </div>
                  <div className="preview-control-row">
                    <span className="preview-control-label">AI 摘要</span>
                    <button
                      className="ghost-btn small"
                      disabled={!!previewAiBusy}
                      onClick={onPreviewAiSummarize}
                    >
                      {previewAiBusy === 'summarize' ? '生成摘要中…' : '生成摘要 / 章节要点'}
                    </button>
                    <span className="preview-control-value">
                      有字幕时基于字幕，否则自动提取音轨转写后总结
                    </span>
                  </div>
                  {previewAiNotice && <div className="preview-ai-notice">{previewAiNotice}</div>}
                  {previewAiError && <div className="preview-error-text">{previewAiError}</div>}
                  {previewAiSummary && (
                    <div className="preview-ai-summary">
                      {previewAiSummary.summary && (
                        <div className="preview-ai-block">
                          <div className="preview-ai-block-title">内容摘要</div>
                          <p>{previewAiSummary.summary}</p>
                        </div>
                      )}
                      {previewAiSummary.keyPoints.length > 0 && (
                        <div className="preview-ai-block">
                          <div className="preview-ai-block-title">核心要点</div>
                          <ul>
                            {previewAiSummary.keyPoints.map((point, i) => (
                              <li key={i}>{point}</li>
                            ))}
                          </ul>
                        </div>
                      )}
                      {previewAiSummary.chapters.length > 0 && (
                        <div className="preview-ai-block">
                          <div className="preview-ai-block-title">内容章节</div>
                          <div className="preview-sub-chips">
                            {previewAiSummary.chapters.map((ch, i) => (
                              <button
                                key={`${ch.start}-${i}`}
                                className="preview-chip"
                                onClick={() => seekPreviewTo(ch.start)}
                                title={`${fmtDuration(ch.start)} ${ch.title}`}
                              >
                                {fmtDuration(ch.start)} · {ch.title}
                              </button>
                            ))}
                          </div>
                        </div>
                      )}
                      {previewAiSummary.tags.length > 0 && (
                        <div className="preview-ai-tags">
                          {previewAiSummary.tags.map((tag, i) => (
                            <span className="playlist-chip" key={`${tag}-${i}`}>#{tag}</span>
                          ))}
                        </div>
                      )}
                      {previewAiSummary.filename && (
                        <div className="preview-ai-saved" title={previewAiSummary.savedPath || previewAiSummary.filename}>
                          已保存：{previewAiSummary.savedPath || previewAiSummary.filename}
                        </div>
                      )}
                    </div>
                  )}
                </div>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  )
}

export default App
