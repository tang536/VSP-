import { useEffect, useState, type ReactNode } from 'react'

const API = ''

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

type CookieDomainStat = {
  domain: string
  count: number
}

type CookieStats = {
  count: number
  expired: number
  skipped: number
  enabled: boolean
  updatedAt: number
  domains: CookieDomainStat[]
}

type SubscriptionEntry = {
  id: string
  url: string
  title: string
  kind: 'video' | 'audio' | string
  saveDir: string
  intervalMinutes: number
  enabled: boolean
  createdAt: number
  nextRunAt: number
  lastRunAt: number
  lastStatus: string
  lastError: string
  lastAdded: number
  seenUrls: string[]
  includeKeywords?: string[]
  excludeKeywords?: string[]
  minDurationSec?: number
  maxDurationSec?: number
  skipShorts?: boolean
  skipLiveReplay?: boolean
  maxPerRun?: number
  nameTemplate?: string
}

type ScheduledEntry = {
  id: string
  url: string
  title: string
  kind: 'video' | 'audio' | string
  saveDir: string
  runAt: number
  createdAt: number
  cron: string
  timezone: string
  status: string
  taskId: string
  error: string
}

type NotificationSettings = {
  kind: string
  url: string
  feedEnabled: boolean
  feedToken: string
  feedPath: string
  lastNotifyAt: number
  lastNotifyError: string
}

type ApiTokenEntry = {
  id: string
  name: string
  scope: 'read' | 'write' | string
  createdAt: number
  lastUsedAt: number
}

const EMPTY_NOTIFY: NotificationSettings = {
  kind: 'off',
  url: '',
  feedEnabled: false,
  feedToken: '',
  feedPath: '',
  lastNotifyAt: 0,
  lastNotifyError: '',
}

const EMPTY_COOKIE_STATS: CookieStats = {
  count: 0,
  expired: 0,
  skipped: 0,
  enabled: false,
  updatedAt: 0,
  domains: [],
}


export default function MeNetworkPanel({
  setToast,
  iconBolt,
  iconClose,
  onConfigImported,
}: {
  setToast: (msg: string) => void
  iconBolt: ReactNode
  iconClose: ReactNode
  onConfigImported?: () => void
}) {
  const [activeProxyUrl, setActiveProxyUrl] = useState('')
  const [proxyDraft, setProxyDraft] = useState('')
  const [proxySaving, setProxySaving] = useState(false)
  const [cookieStats, setCookieStats] = useState<CookieStats>(EMPTY_COOKIE_STATS)
  const [cookieOpen, setCookieOpen] = useState(false)
  const [cookieText, setCookieText] = useState('')
  const [cookieBusy, setCookieBusy] = useState(false)
  const [cookieError, setCookieError] = useState('')
  const [subscriptions, setSubscriptions] = useState<SubscriptionEntry[]>([])
  const [subUrl, setSubUrl] = useState('')
  const [subTitle, setSubTitle] = useState('')
  const [subKind, setSubKind] = useState<'video' | 'audio'>('video')
  const [subInterval, setSubInterval] = useState(360)
  const [subInclude, setSubInclude] = useState('')
  const [subExclude, setSubExclude] = useState('')
  const [subMinDur, setSubMinDur] = useState(0)
  const [subMaxDur, setSubMaxDur] = useState(0)
  const [subSkipShorts, setSubSkipShorts] = useState(false)
  const [subSkipLive, setSubSkipLive] = useState(false)
  const [subMaxPerRun, setSubMaxPerRun] = useState(50)
  const [subNameTemplate, setSubNameTemplate] = useState('')
  const [subBusy, setSubBusy] = useState('')
  const [subError, setSubError] = useState('')
  const [schedules, setSchedules] = useState<ScheduledEntry[]>([])
  const [schedUrl, setSchedUrl] = useState('')
  const [schedTitle, setSchedTitle] = useState('')
  const [schedKind, setSchedKind] = useState<'video' | 'audio'>('video')
  const [schedAt, setSchedAt] = useState(() => toLocalDateTimeInput(Date.now() + 3600_000))
  const [schedMode, setSchedMode] = useState<'once' | 'cron'>('once')
  const [schedCron, setSchedCron] = useState('0 3 * * *')
  const [schedTimezone, setSchedTimezone] = useState('Asia/Shanghai')
  const [schedError, setSchedError] = useState('')
  const [notify, setNotify] = useState<NotificationSettings>(EMPTY_NOTIFY)
  const [notifyKind, setNotifyKind] = useState('off')
  const [notifyUrl, setNotifyUrl] = useState('')
  const [notifyBusy, setNotifyBusy] = useState('')
  const [notifyError, setNotifyError] = useState('')
  const [tokens, setTokens] = useState<ApiTokenEntry[]>([])
  const [tokenName, setTokenName] = useState('')
  const [tokenScope, setTokenScope] = useState<'read' | 'write'>('read')
  const [newToken, setNewToken] = useState('')
  const [tokenBusy, setTokenBusy] = useState('')
  const [configBusy, setConfigBusy] = useState(false)
  const [configError, setConfigError] = useState('')

  const refreshConfig = () => {
    return fetch(`${API}/api/config`)
      .then(r => (r.ok ? r.json() : null))
      .then((d: any) => {
        if (d && typeof d.proxyUrl === 'string') {
          setActiveProxyUrl(d.proxyUrl)
          setProxyDraft(d.proxyUrl)
        }
      })
      .catch(() => {})
  }

  const refreshCookieStats = () => {
    return fetch(`${API}/api/cookies`)
      .then(r => (r.ok ? r.json() : null))
      .then((d: CookieStats | null) => {
        if (d && typeof d.count === 'number') {
          setCookieStats({
            ...EMPTY_COOKIE_STATS,
            ...d,
            domains: Array.isArray(d.domains) ? d.domains : [],
          })
        }
      })
      .catch(() => {})
  }

  const refreshSubscriptions = () => {
    return fetch(`${API}/api/subscriptions`)
      .then(r => (r.ok ? r.json() : null))
      .then((d: SubscriptionEntry[] | null) => {
        if (Array.isArray(d)) setSubscriptions(d)
      })
      .catch(() => {})
  }

  const refreshSchedules = () => {
    return fetch(`${API}/api/schedules`)
      .then(r => (r.ok ? r.json() : null))
      .then((d: ScheduledEntry[] | null) => {
        if (Array.isArray(d)) setSchedules(d)
      })
      .catch(() => {})
  }

  const refreshNotify = () => {
    return fetch(`${API}/api/notifications`)
      .then(r => (r.ok ? r.json() : null))
      .then((d: NotificationSettings | null) => {
        if (d && typeof d.kind === 'string') {
          setNotify({ ...EMPTY_NOTIFY, ...d })
          setNotifyKind(d.kind)
          setNotifyUrl(d.url || '')
        }
      })
      .catch(() => {})
  }

  const refreshTokens = () => {
    return fetch(`${API}/api/api-tokens`)
      .then(r => (r.ok ? r.json() : null))
      .then((d: ApiTokenEntry[] | null) => {
        if (Array.isArray(d)) setTokens(d)
      })
      .catch(() => {})
  }

  useEffect(() => {
    refreshConfig()
    refreshCookieStats()
    refreshSubscriptions()
    refreshSchedules()
    refreshNotify()
    refreshTokens()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  // SSE 推送订阅摘要变化时自动刷新列表。
  useEffect(() => {
    const onLiveSubscriptions = () => {
      void refreshSubscriptions()
    }
    window.addEventListener('vsp:subscriptions', onLiveSubscriptions)
    return () => window.removeEventListener('vsp:subscriptions', onLiveSubscriptions)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  async function onExportConfig() {
    setConfigBusy(true)
    setConfigError('')
    try {
      const r = await fetch(`${API}/api/config/export`)
      if (!r.ok) throw new Error('导出失败')
      const blob = await r.blob()
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url
      const today = new Date()
      const stamp = `${today.getFullYear()}${String(today.getMonth() + 1).padStart(2, '0')}${String(today.getDate()).padStart(2, '0')}`
      a.download = `VSP配置-${stamp}.json`
      document.body.appendChild(a)
      a.click()
      a.remove()
      URL.revokeObjectURL(url)
      setToast('已导出配置备份（不含 Cookie / 代理 / 令牌）')
    } catch (e: any) {
      setConfigError(e?.message || '导出失败')
    } finally {
      setConfigBusy(false)
    }
  }

  async function onImportConfigFile(file: File | null) {
    if (!file) return
    setConfigBusy(true)
    setConfigError('')
    try {
      if (file.size > 4 * 1024 * 1024) throw new Error('配置文件过大')
      const text = await file.text()
      const r = await fetch(`${API}/api/config/import`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: text,
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '导入失败')
      setToast(
        `已导入配置：历史 ${data.history ?? 0} 条，收藏 ${data.favorites ?? 0} 条，` +
        `订阅 ${data.subscriptions ?? 0} 条，定时 ${data.schedules ?? 0} 条，进度 ${data.progress ?? 0} 条`,
      )
      refreshConfig()
      refreshSubscriptions()
      refreshSchedules()
      onConfigImported?.()
    } catch (e: any) {
      setConfigError(e?.message || '导入失败')
    } finally {
      setConfigBusy(false)
    }
  }

  function toLocalDateTimeInput(ms: number): string {
    const d = new Date(ms)
    const pad = (n: number) => String(n).padStart(2, '0')
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
  }

  function fmtDateTime(ms: number): string {
    if (!ms) return '—'
    try {
      return new Date(ms).toLocaleString('zh-CN', { hour12: false })
    } catch {
      return new Date(ms).toISOString()
    }
  }

  function fmtInterval(minutes: number): string {
    if (minutes % 1440 === 0) return `${minutes / 1440} 天`
    if (minutes % 60 === 0) return `${minutes / 60} 小时`
    return `${minutes} 分钟`
  }

  function subStatusText(s: SubscriptionEntry): string {
    if (!s.enabled) return '已停用'
    if (!s.lastRunAt) return '尚未检查'
    const added = s.lastAdded > 0 ? `新增 ${s.lastAdded} 个` : '无更新'
    if (s.lastStatus === 'error') return `上次失败${s.lastError ? `：${s.lastError}` : ''}`
    return `上次检查 ${fmtDateTime(s.lastRunAt)} · ${added}`
  }

  function subFilterSummary(s: SubscriptionEntry): string {
    const parts: string[] = []
    if (s.includeKeywords?.length) parts.push(`包含：${s.includeKeywords.join('、')}`)
    if (s.excludeKeywords?.length) parts.push(`排除：${s.excludeKeywords.join('、')}`)
    if (s.minDurationSec) parts.push(`≥${s.minDurationSec}秒`)
    if (s.maxDurationSec) parts.push(`≤${s.maxDurationSec}秒`)
    if (s.skipShorts) parts.push('跳过短视频')
    if (s.skipLiveReplay) parts.push('跳过直播回放')
    if (s.maxPerRun && s.maxPerRun !== 50) parts.push(`每次最多 ${s.maxPerRun}`)
    if (s.nameTemplate) parts.push(`命名：${s.nameTemplate}`)
    return parts.join(' · ')
  }

  async function onSaveProxy() {
    if (proxySaving) return
    const next = proxyDraft.trim()
    if (next === activeProxyUrl) return
    setProxySaving(true)
    try {
      const r = await fetch(`${API}/api/config`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ proxyUrl: next }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存失败')
      const saved = typeof data.proxyUrl === 'string' ? data.proxyUrl : next
      setActiveProxyUrl(saved)
      setProxyDraft(saved)
      setToast(saved ? '代理已更新，后续解析和下载生效' : '已关闭代理，恢复直连')
    } catch (e: any) {
      setToast(`保存代理失败：${e?.message || '请重试'}`)
    } finally {
      setProxySaving(false)
    }
  }

  function openCookieModal() {
    setCookieText('')
    setCookieError('')
    setCookieOpen(true)
  }

  function closeCookieModal() {
    if (cookieBusy) return
    setCookieOpen(false)
    setCookieText('')
    setCookieError('')
  }

  async function onPickCookieFile(file: File | null) {
    if (!file) return
    setCookieError('')
    try {
      if (file.size > 2_000_000) throw new Error('文件过大（上限约 2 MB）')
      const text = await file.text()
      setCookieText(text)
    } catch (e: any) {
      setCookieError(e?.message || '读取文件失败')
    }
  }

  async function onImportCookies() {
    if (cookieBusy || !cookieText.trim()) return
    setCookieBusy(true)
    setCookieError('')
    try {
      const r = await fetch(`${API}/api/cookies`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ content: cookieText }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '导入失败')
      const next: CookieStats = {
        ...EMPTY_COOKIE_STATS,
        ...data,
        domains: Array.isArray(data.domains) ? data.domains : [],
      }
      setCookieStats(next)
      setCookieOpen(false)
      setCookieText('')
      setToast(`已导入 ${data.saved ?? next.count} 条 Cookie${next.expired > 0 ? `（含 ${next.expired} 条已过期）` : ''}`)
    } catch (e: any) {
      setCookieError(e?.message || '导入失败')
    } finally {
      setCookieBusy(false)
    }
  }

  async function onClearCookies() {
    if (!cookieStats.count) return
    if (!window.confirm('确定清除已导入的全部 Cookie 吗？')) return
    try {
      const r = await fetch(`${API}/api/cookies`, { method: 'DELETE' })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '清除失败')
      setCookieStats({ ...EMPTY_COOKIE_STATS, ...data, domains: Array.isArray(data?.domains) ? data.domains : [] })
      setToast('已清除已导入的 Cookie')
    } catch (e: any) {
      setToast(`清除失败：${e?.message || '请重试'}`)
    }
  }

  async function onAddSubscription() {
    const target = subUrl.trim()
    if (!target) {
      setSubError('请输入频道、合集或视频链接')
      return
    }
    if (subBusy) return
    setSubBusy('add')
    setSubError('')
    try {
      const r = await fetch(`${API}/api/subscriptions`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          url: target,
          title: subTitle.trim(),
          kind: subKind,
          intervalMinutes: subInterval,
          includeKeywords: subInclude.split(/[,，;；\s]+/).map(s => s.trim()).filter(Boolean),
          excludeKeywords: subExclude.split(/[,，;；\s]+/).map(s => s.trim()).filter(Boolean),
          minDurationSec: Number(subMinDur) || 0,
          maxDurationSec: Number(subMaxDur) || 0,
          skipShorts: subSkipShorts,
          skipLiveReplay: subSkipLive,
          maxPerRun: Number(subMaxPerRun) || 50,
          nameTemplate: subNameTemplate.trim(),
        }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '添加失败')
      setSubUrl('')
      setSubTitle('')
      setSubInclude('')
      setSubExclude('')
      setSubMinDur(0)
      setSubMaxDur(0)
      setSubSkipShorts(false)
      setSubSkipLive(false)
      setSubMaxPerRun(50)
      setSubNameTemplate('')
      setToast('已添加订阅，后台会按间隔检查更新')
      await refreshSubscriptions()
    } catch (e: any) {
      setSubError(e?.message || '添加失败')
    } finally {
      setSubBusy('')
    }
  }

  async function onToggleSubscription(sub: SubscriptionEntry) {
    if (subBusy) return
    setSubBusy(`toggle:${sub.id}`)
    setSubError('')
    try {
      const r = await fetch(`${API}/api/subscriptions`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          url: sub.url,
          title: sub.title,
          kind: sub.kind,
          saveDir: sub.saveDir,
          intervalMinutes: sub.intervalMinutes,
          enabled: !sub.enabled,
        }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '操作失败')
      setToast(sub.enabled ? '已停用订阅' : '已启用订阅')
      await refreshSubscriptions()
    } catch (e: any) {
      setSubError(e?.message || '操作失败')
    } finally {
      setSubBusy('')
    }
  }

  async function onRunSubscription(sub?: SubscriptionEntry) {
    if (subBusy) return
    const marker = sub ? `run:${sub.id}` : 'run-all'
    setSubBusy(marker)
    setSubError('')
    try {
      const r = await fetch(`${API}/api/subscriptions/run`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(sub ? { id: sub.id } : {}),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '检查失败')
      const results = Array.isArray(data) ? data : []
      const added = results.reduce((n: number, item: any) => n + (Number(item?.added) || 0), 0)
      const filtered = results.reduce((n: number, item: any) => n + (Number(item?.filtered) || 0), 0)
      const filterNote = filtered > 0 ? `，按规则过滤 ${filtered} 条` : ''
      const errors = results.filter((item: any) => item?.status === 'error')
      if (errors.length > 0) {
        setSubError(String(errors[0]?.error || '部分订阅检查失败'))
        setToast(`检查完成，新增 ${added} 个任务${filterNote}，${errors.length} 个订阅失败`)
      } else if (!sub && results.length === 0) {
        setToast('没有到期的订阅')
      } else {
        setToast(`检查完成，新增 ${added} 个下载任务${filterNote}`)
      }
      await refreshSubscriptions()
    } catch (e: any) {
      setSubError(e?.message || '检查失败')
      setToast(`检查失败：${e?.message || '请重试'}`)
    } finally {
      setSubBusy('')
    }
  }

  async function onDeleteSubscription(sub: SubscriptionEntry) {
    if (subBusy) return
    setSubBusy(`del:${sub.id}`)
    setSubError('')
    try {
      const r = await fetch(`${API}/api/subscriptions/${encodeURIComponent(sub.id)}`, { method: 'DELETE' })
      if (r.status === 404) {
        await refreshSubscriptions()
        return
      }
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '删除失败')
      setSubscriptions(prev => prev.filter(item => item.id !== sub.id))
      setToast('已删除订阅')
    } catch (e: any) {
      setSubError(e?.message || '删除失败')
    } finally {
      setSubBusy('')
    }
  }

  async function onAddSchedule() {
    const target = schedUrl.trim()
    if (!target) {
      setSchedError('请输入要定时下载的链接')
      return
    }
    const runMs = new Date(schedAt).getTime()
    if (schedMode === 'once' && (!Number.isFinite(runMs) || runMs <= 0)) {
      setSchedError('请选择执行时间')
      return
    }
    if (schedMode === 'cron' && !schedCron.trim()) {
      setSchedError('请输入 cron 表达式')
      return
    }
    if (subBusy) return
    setSubBusy('schedule-add')
    setSchedError('')
    try {
      const r = await fetch(`${API}/api/schedules`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          url: target,
          title: schedTitle.trim(),
          kind: schedKind,
          runAt: schedMode === 'once' ? runMs : 0,
          cron: schedMode === 'cron' ? schedCron.trim() : '',
          timezone: schedMode === 'cron' ? schedTimezone.trim() : '',
        }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '添加定时任务失败')
      setSchedUrl('')
      setSchedTitle('')
      setSchedAt(toLocalDateTimeInput(Date.now() + 3600_000))
      setToast(schedMode === 'cron' ? '已添加循环定时下载' : '已添加定时下载')
      await refreshSchedules()
    } catch (e: any) {
      setSchedError(e?.message || '添加定时任务失败')
    } finally {
      setSubBusy('')
    }
  }

  async function onSaveNotify(patch?: Partial<NotificationSettings>) {
    if (notifyBusy) return
    setNotifyBusy('save')
    setNotifyError('')
    try {
      const body: any = {
        kind: patch?.kind ?? notifyKind,
        url: patch?.url ?? notifyUrl,
      }
      if (patch?.feedEnabled !== undefined) body.feedEnabled = patch.feedEnabled
      const r = await fetch(`${API}/api/notifications`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '保存通知配置失败')
      setNotify({ ...EMPTY_NOTIFY, ...data })
      setNotifyKind(data.kind || 'off')
      setNotifyUrl(data.url || '')
      setToast('通知配置已保存')
    } catch (e: any) {
      setNotifyError(e?.message || '保存通知配置失败')
    } finally {
      setNotifyBusy('')
    }
  }

  async function onTestNotify() {
    if (notifyBusy) return
    setNotifyBusy('test')
    setNotifyError('')
    try {
      const r = await fetch(`${API}/api/notifications/test`, { method: 'POST' })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '测试通知发送失败')
      setToast('测试通知已发送')
      await refreshNotify()
    } catch (e: any) {
      setNotifyError(e?.message || '测试通知发送失败')
    } finally {
      setNotifyBusy('')
    }
  }

  async function onToggleFeed() {
    if (notifyBusy) return
    setNotifyBusy('feed')
    setNotifyError('')
    try {
      const r = await fetch(`${API}/api/notifications`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ feedEnabled: !notify.feedEnabled }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '更新 RSS 失败')
      setNotify({ ...EMPTY_NOTIFY, ...data })
      setToast(data.feedEnabled ? '已开启 RSS 输出' : '已关闭 RSS 输出')
    } catch (e: any) {
      setNotifyError(e?.message || '更新 RSS 失败')
    } finally {
      setNotifyBusy('')
    }
  }

  async function onRotateFeed() {
    if (notifyBusy) return
    if (!window.confirm('重新生成后旧 RSS 地址会立即失效，继续？')) return
    setNotifyBusy('rotate')
    setNotifyError('')
    try {
      const r = await fetch(`${API}/api/notifications`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ rotateFeedToken: true }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '生成新地址失败')
      setNotify({ ...EMPTY_NOTIFY, ...data })
      setToast('已生成新的 RSS 地址')
    } catch (e: any) {
      setNotifyError(e?.message || '生成新地址失败')
    } finally {
      setNotifyBusy('')
    }
  }

  async function onCreateToken() {
    if (tokenBusy) return
    setTokenBusy('create')
    try {
      const r = await fetch(`${API}/api/api-tokens`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name: tokenName.trim(), scope: tokenScope }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '创建 API 令牌失败')
      setNewToken(String(data?.token || ''))
      setTokenName('')
      setToast('API 令牌已创建，请立即复制保存')
      await refreshTokens()
    } catch (e: any) {
      setNotifyError(e?.message || '创建 API 令牌失败')
    } finally {
      setTokenBusy('')
    }
  }

  async function onDeleteToken(entry: ApiTokenEntry) {
    if (tokenBusy) return
    if (!window.confirm(`删除 API 令牌「${entry.name || entry.id}」？`)) return
    setTokenBusy(`del:${entry.id}`)
    try {
      const r = await fetch(`${API}/api/api-tokens/${encodeURIComponent(entry.id)}`, { method: 'DELETE' })
      if (r.status === 404) {
        await refreshTokens()
        return
      }
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '删除失败')
      setTokens(prev => prev.filter(t => t.id !== entry.id))
      setToast('API 令牌已删除')
    } catch (e: any) {
      setNotifyError(e?.message || '删除失败')
    } finally {
      setTokenBusy('')
    }
  }

  function copyText(text: string, message: string) {
    const fallback = () => {
      const area = document.createElement('textarea')
      area.value = text
      document.body.appendChild(area)
      area.select()
      try { document.execCommand('copy') } catch { /* ignore */ }
      document.body.removeChild(area)
      setToast(message)
    }
    if (navigator.clipboard?.writeText) {
      navigator.clipboard.writeText(text).then(() => setToast(message)).catch(fallback)
    } else {
      fallback()
    }
  }

  async function onRunDueSchedules() {
    if (subBusy) return
    setSubBusy('schedule-run')
    setSchedError('')
    try {
      const r = await fetch(`${API}/api/schedules/run`, { method: 'POST' })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '执行失败')
      const ran = Number(data?.ran) || 0
      setToast(ran > 0 ? `已执行 ${ran} 个到期定时下载` : '没有到期的定时下载')
      await refreshSchedules()
    } catch (e: any) {
      setSchedError(e?.message || '执行失败')
    } finally {
      setSubBusy('')
    }
  }

  async function onDeleteSchedule(item: ScheduledEntry) {
    if (subBusy) return
    setSubBusy(`schedule-del:${item.id}`)
    setSchedError('')
    try {
      const r = await fetch(`${API}/api/schedules/${encodeURIComponent(item.id)}`, { method: 'DELETE' })
      if (r.status === 404) {
        await refreshSchedules()
        return
      }
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '删除失败')
      setSchedules(prev => prev.filter(s => s.id !== item.id))
      setToast('已删除定时任务')
    } catch (e: any) {
      setSchedError(e?.message || '删除失败')
    } finally {
      setSubBusy('')
    }
  }


  return (
    <>
    <section className="me-section">
      <h2 className="me-title">网络与 Cookie</h2>
      <div className="setting-row static">
        <span className="setting-icon">{iconBolt}</span>
        <span className="setting-label">下载代理</span>
        <input
          className="sync-input setting-input"
          placeholder="留空直连，如 http://127.0.0.1:7890"
          value={proxyDraft}
          disabled={proxySaving}
          onChange={e => setProxyDraft(e.target.value)}
          onBlur={onSaveProxy}
          onKeyDown={e => { if (e.key === 'Enter') (e.target as HTMLInputElement).blur() }}
          aria-label="下载代理"
        />
      </div>
      <div className="sync-card">
        <div className="sync-hint">
          代理仅支持 http / https / socks5，仅影响后续解析与下载，不影响历史同步。
        </div>
        <div className="setting-row static cookie-row">
          <span className="setting-label">Cookie 登录态</span>
          <span className="setting-value">
            {cookieStats.count > 0
              ? `${cookieStats.count} 条 · ${cookieStats.domains.length} 个域名${cookieStats.expired > 0 ? ` · ${cookieStats.expired} 条已过期` : ''}`
              : '未导入'}
          </span>
        </div>
        {cookieStats.domains.length > 0 && (
          <div className="cookie-domains">
            {cookieStats.domains.slice(0, 6).map(d => (
              <span className="cookie-domain" key={d.domain}>{d.domain} · {d.count}</span>
            ))}
            {cookieStats.domains.length > 6 && (
              <span className="cookie-domain">等 {cookieStats.domains.length} 个域名</span>
            )}
          </div>
        )}
        <div className="sync-manual">
          <button className="primary-btn small" onClick={openCookieModal}>导入 Cookie</button>
          <button
            className="ghost-btn small"
            disabled={!cookieStats.count}
            onClick={onClearCookies}
          >
            清除 Cookie
          </button>
        </div>
        <div className="sync-hint">
          支持 Netscape cookies.txt（含 #HttpOnly_ 行）或浏览器导出的 Cookie JSON；
          仅保存在本机数据目录，不回显 Cookie 值，也不会随跨设备同步发送。
        </div>
      </div>
    </section>

    <section className="me-section">
      <h2 className="me-title">配置备份</h2>
      <div className="sync-card">
        <div className="sync-hint">
          导出与跨端同步快照同格式：包含安全设置、解析历史与收藏、播放进度、订阅、定时任务与站点规则；
          不包含 Cookie、代理、通知渠道、API 令牌与下载路径等本机私有项。导入按合并处理，不会覆盖较新的本机设置。
        </div>
        <div className="config-backup-actions">
          <button className="primary-btn small" disabled={configBusy} onClick={onExportConfig}>
            {configBusy ? '处理中…' : '导出配置'}
          </button>
          <label className={`ghost-btn small config-backup-label ${configBusy ? 'disabled' : ''}`}>
            导入配置
            <input
              type="file"
              accept=".json,application/json"
              hidden
              disabled={configBusy}
              onChange={e => {
                const file = e.target.files?.[0] || null
                e.target.value = ''
                onImportConfigFile(file)
              }}
            />
          </label>
        </div>
        {configError && <div className="sync-error">{configError}</div>}
      </div>
    </section>

    <section className="me-section">
      <div className="section-head">
        <h2 className="me-title">订阅更新 <span className="me-count">{subscriptions.length}</span></h2>
        <div className="toolbar">
          <button
            className="ghost-btn small"
            disabled={!!subBusy}
            onClick={() => onRunSubscription()}
          >
            {subBusy === 'run-all' ? '检查中…' : '检查到期订阅'}
          </button>
        </div>
      </div>
      <div className="sync-card sub-card">
        <div className="sub-form">
          <input
            className="sync-input"
            placeholder="频道 / 合集 / 视频链接"
            value={subUrl}
            onChange={e => setSubUrl(e.target.value)}
            aria-label="订阅链接"
          />
          <input
            className="sync-input sub-title-input"
            placeholder="标题（可选）"
            value={subTitle}
            onChange={e => setSubTitle(e.target.value)}
            aria-label="订阅标题"
          />
          <select
            className="setting-select"
            value={subKind}
            onChange={e => setSubKind(e.target.value === 'audio' ? 'audio' : 'video')}
            aria-label="订阅类型"
          >
            <option value="video">视频</option>
            <option value="audio">音频</option>
          </select>
          <select
            className="setting-select"
            value={subInterval}
            onChange={e => setSubInterval(Number(e.target.value) || 360)}
            aria-label="检查间隔"
          >
            {[15, 30, 60, 180, 360, 720, 1440, 10080].map(m => (
              <option key={m} value={m}>每 {fmtInterval(m)}</option>
            ))}
          </select>
          <button
            className="primary-btn small"
            disabled={subBusy === 'add' || !subUrl.trim()}
            onClick={onAddSubscription}
          >
            {subBusy === 'add' ? '添加中…' : '添加订阅'}
          </button>
        </div>
        <details className="sub-filter">
          <summary>过滤与命名（可选）</summary>
          <div className="sub-filter-grid">
            <label>
              <span>包含关键词</span>
              <input
                className="sync-input"
                placeholder="多个用逗号分隔"
                value={subInclude}
                onChange={e => setSubInclude(e.target.value)}
              />
            </label>
            <label>
              <span>排除关键词</span>
              <input
                className="sync-input"
                placeholder="多个用逗号分隔"
                value={subExclude}
                onChange={e => setSubExclude(e.target.value)}
              />
            </label>
            <label>
              <span>最短时长（秒）</span>
              <input
                className="sync-input"
                type="number"
                min={0}
                max={604800}
                value={subMinDur}
                onChange={e => setSubMinDur(Number(e.target.value) || 0)}
              />
            </label>
            <label>
              <span>最长时长（秒）</span>
              <input
                className="sync-input"
                type="number"
                min={0}
                max={604800}
                value={subMaxDur}
                onChange={e => setSubMaxDur(Number(e.target.value) || 0)}
              />
            </label>
            <label>
              <span>每次最多新增</span>
              <input
                className="sync-input"
                type="number"
                min={1}
                max={200}
                value={subMaxPerRun}
                onChange={e => setSubMaxPerRun(Math.min(200, Math.max(1, Number(e.target.value) || 50)))}
              />
            </label>
            <label>
              <span>命名模板</span>
              <input
                className="sync-input"
                placeholder="留空使用全局模板"
                value={subNameTemplate}
                onChange={e => setSubNameTemplate(e.target.value)}
              />
            </label>
          </div>
          <div className="sub-filter-checks">
            <label>
              <input
                type="checkbox"
                checked={subSkipShorts}
                onChange={e => setSubSkipShorts(e.target.checked)}
              />
              <span>跳过 Shorts 短视频</span>
            </label>
            <label>
              <input
                type="checkbox"
                checked={subSkipLive}
                onChange={e => setSubSkipLive(e.target.checked)}
              />
              <span>跳过直播回放</span>
            </label>
          </div>
        </details>
        <div className="sync-hint">
          后台每 30 秒检查到期订阅，自动展开频道 / 合集 / 播放列表，按关键词、时长、Shorts / 直播回放和单次上限过滤后，只把新条目加入下载队列。
        </div>
        {subscriptions.length === 0 && <div className="sync-empty">尚未添加订阅。</div>}
        {subscriptions.length > 0 && (
          <div className="sync-device-list">
            {subscriptions.map(sub => (
              <div className={`sync-device sub-item ${sub.enabled ? '' : 'paused'}`} key={sub.id}>
                <div className="sync-device-main">
                  <div className="sync-device-name" title={sub.url}>
                    {sub.title || sub.url}
                  </div>
                  <div className="sync-device-sub">
                    {sub.kind === 'audio' ? '音频' : '视频'} · 每 {fmtInterval(sub.intervalMinutes)}
                    {sub.seenUrls?.length ? ` · 已记录 ${sub.seenUrls.length} 条` : ''}
                  </div>
                  {subFilterSummary(sub) && (
                    <div className="sync-device-sub">过滤：{subFilterSummary(sub)}</div>
                  )}
                  <div className="sync-device-sub">{subStatusText(sub)}</div>
                </div>
                <div className="sync-actions">
                  <button
                    className="ghost-btn small"
                    disabled={!!subBusy}
                    onClick={() => onRunSubscription(sub)}
                  >
                    {subBusy === `run:${sub.id}` ? '检查中…' : '立即检查'}
                  </button>
                  <button
                    className="ghost-btn small"
                    disabled={!!subBusy}
                    onClick={() => onToggleSubscription(sub)}
                  >
                    {sub.enabled ? '停用' : '启用'}
                  </button>
                  <button
                    className="ghost-btn small"
                    disabled={!!subBusy}
                    onClick={() => onDeleteSubscription(sub)}
                  >
                    删除
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
        {subError && <div className="sync-error">{subError}</div>}
      </div>
    </section>

    <section className="me-section">
      <div className="section-head">
        <h2 className="me-title">定时下载 <span className="me-count">{schedules.length}</span></h2>
        <div className="toolbar">
          <button
            className="ghost-btn small"
            disabled={!!subBusy}
            onClick={onRunDueSchedules}
          >
            {subBusy === 'schedule-run' ? '执行中…' : '执行到期任务'}
          </button>
        </div>
      </div>
      <div className="sync-card sub-card">
        <div className="sub-form">
          <input
            className="sync-input"
            placeholder="要定时下载的链接"
            value={schedUrl}
            onChange={e => setSchedUrl(e.target.value)}
            aria-label="定时下载链接"
          />
          <input
            className="sync-input sub-title-input"
            placeholder="标题（可选）"
            value={schedTitle}
            onChange={e => setSchedTitle(e.target.value)}
            aria-label="定时下载标题"
          />
          <select
            className="setting-select"
            value={schedKind}
            onChange={e => setSchedKind(e.target.value === 'audio' ? 'audio' : 'video')}
            aria-label="定时下载类型"
          >
            <option value="video">视频</option>
            <option value="audio">音频</option>
          </select>
          <select
            className="setting-select"
            value={schedMode}
            onChange={e => setSchedMode(e.target.value === 'cron' ? 'cron' : 'once')}
            aria-label="定时方式"
          >
            <option value="once">单次</option>
            <option value="cron">循环 cron</option>
          </select>
          {schedMode === 'once' ? (
            <input
              className="sync-input sched-time-input"
              type="datetime-local"
              value={schedAt}
              onChange={e => setSchedAt(e.target.value)}
              aria-label="执行时间"
            />
          ) : (
            <>
              <input
                className="sync-input sched-time-input"
                placeholder="cron 分 时 日 月 周，如 0 3 * * *"
                value={schedCron}
                onChange={e => setSchedCron(e.target.value)}
                aria-label="cron 表达式"
              />
              <input
                className="sync-input sched-time-input"
                placeholder="时区，如 Asia/Shanghai"
                value={schedTimezone}
                onChange={e => setSchedTimezone(e.target.value)}
                aria-label="时区"
              />
            </>
          )}
          <button
            className="primary-btn small"
            disabled={
              subBusy === 'schedule-add'
              || !schedUrl.trim()
              || (schedMode === 'once' ? !schedAt : !schedCron.trim())
            }
            onClick={onAddSchedule}
          >
            {subBusy === 'schedule-add' ? '添加中…' : '添加定时'}
          </button>
        </div>
        <div className="sync-hint">
          支持单次与 5 段 cron 循环（分 时 日 月 周，带时区）；到点后自动加入下载队列，
          停机期间错过的到期任务会在恢复后补跑一次。
        </div>
        {schedules.length === 0 && <div className="sync-empty">尚未添加定时下载。</div>}
        {schedules.length > 0 && (
          <div className="sync-device-list">
            {schedules.map(item => (
              <div className="sync-device sub-item" key={item.id}>
                <div className="sync-device-main">
                  <div className="sync-device-name" title={item.url}>
                    {item.title || item.url}
                  </div>
                  <div className="sync-device-sub">
                    {item.kind === 'audio' ? '音频' : '视频'} ·{' '}
                    {item.cron
                      ? `循环 cron ${item.cron}${item.timezone ? `（${item.timezone}）` : ''}`
                      : item.status === 'pending'
                        ? '单次'
                        : item.status === 'done' ? '已入队' : item.status === 'error' ? '失败' : item.status} ·{' '}
                    {item.status === 'pending'
                      ? `下次 ${fmtDateTime(item.runAt)}`
                      : `${fmtDateTime(item.runAt)}`}
                    {item.error ? ` · ${item.error}` : ''}
                  </div>
                </div>
                <div className="sync-actions">
                  <button
                    className="ghost-btn small"
                    disabled={!!subBusy}
                    onClick={() => onDeleteSchedule(item)}
                  >
                    删除
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
        {schedError && <div className="sync-error">{schedError}</div>}
      </div>
    </section>

    <section className="me-section">
      <div className="section-head">
        <h2 className="me-title">通知与 RSS</h2>
        <div className="toolbar">
          <button className="ghost-btn small" disabled={!!notifyBusy} onClick={onTestNotify}>
            {notifyBusy === 'test' ? '发送中…' : '发送测试通知'}
          </button>
        </div>
      </div>
      <div className="sync-card sub-card">
        <div className="sub-form">
          <select
            className="setting-select"
            value={notifyKind}
            onChange={e => setNotifyKind(e.target.value)}
            aria-label="通知渠道"
          >
            <option value="off">关闭通知</option>
            <option value="ntfy">ntfy</option>
            <option value="bark">Bark</option>
            <option value="telegram">Telegram</option>
            <option value="wecom">企业微信机器人</option>
            <option value="webhook">Webhook</option>
          </select>
          <input
            className="sync-input"
            placeholder={
              notifyKind === 'telegram'
                ? 'https://api.telegram.org/bot<TOKEN>/sendMessage?chat_id=<ID>'
                : '通知地址（支持 http/https）'
            }
            value={notifyUrl}
            onChange={e => setNotifyUrl(e.target.value)}
            aria-label="通知地址"
          />
          <button className="primary-btn small" disabled={!!notifyBusy} onClick={() => onSaveNotify()}>
            {notifyBusy === 'save' ? '保存中…' : '保存通知'}
          </button>
        </div>
        <div className="sync-hint">
          订阅发现新条目时发送通知。ntfy / Bark / Telegram / 企业微信 / Webhook（带签名事件体的 JSON）
          均可用；通知地址含密钥，不会随跨设备同步发送。
        </div>
        {notify.lastNotifyError && <div className="sync-error">最近通知失败：{notify.lastNotifyError}</div>}
        <div className="sync-manual" style={{ marginTop: 10 }}>
          <button className="ghost-btn small" disabled={!!notifyBusy} onClick={onToggleFeed}>
            {notify.feedEnabled ? '关闭 RSS 输出' : '开启 RSS 输出'}
          </button>
          {notify.feedEnabled && (
            <>
              <button
                className="ghost-btn small"
                onClick={() => copyText(`${window.location.origin}${notify.feedPath}`, '已复制 RSS 地址')}
              >
                复制 RSS 地址
              </button>
              <button className="ghost-btn small" disabled={!!notifyBusy} onClick={onRotateFeed}>
                重新生成地址
              </button>
              <a
                className="ghost-btn small"
                href={notify.feedPath}
                target="_blank"
                rel="noreferrer"
              >
                打开 RSS
              </a>
            </>
          )}
        </div>
        {notify.feedEnabled && notify.feedPath && (
          <div className="sync-hint token-mono">
            RSS：{window.location.origin}
            {notify.feedPath}
          </div>
        )}
        {notifyError && <div className="sync-error">{notifyError}</div>}
      </div>
    </section>

    <section className="me-section">
      <div className="section-head">
        <h2 className="me-title">OpenAPI 与 API 令牌 <span className="me-count">{tokens.length}</span></h2>
        <div className="toolbar">
          <a className="ghost-btn small" href={`${API}/api/openapi.json`} target="_blank" rel="noreferrer">
            查看 OpenAPI
          </a>
        </div>
      </div>
      <div className="sync-card sub-card">
        <div className="sub-form">
          <input
            className="sync-input"
            placeholder="令牌备注名（可选）"
            value={tokenName}
            onChange={e => setTokenName(e.target.value)}
            aria-label="令牌名称"
          />
          <select
            className="setting-select"
            value={tokenScope}
            onChange={e => setTokenScope(e.target.value === 'write' ? 'write' : 'read')}
            aria-label="令牌权限"
          >
            <option value="read">只读 read</option>
            <option value="write">读写 write</option>
          </select>
          <button
            className="primary-btn small"
            disabled={!!tokenBusy}
            onClick={onCreateToken}
          >
            {tokenBusy === 'create' ? '创建中…' : '创建令牌'}
          </button>
        </div>
        <div className="sync-hint">
          供脚本 / 浏览器扩展调用 /api/*；请求头使用 Authorization: Bearer &lt;令牌&gt;。
          只读令牌只能 GET，写令牌可调用解析、下载、订阅等接口；明文仅创建时显示一次。
        </div>
        {newToken && (
          <div className="sync-hint token-mono">
            新令牌：{newToken}{' '}
            <button
              className="ghost-btn small"
              onClick={() => copyText(newToken, '已复制 API 令牌')}
            >
              复制
            </button>
            <button className="ghost-btn small" onClick={() => setNewToken('')}>
              隐藏
            </button>
          </div>
        )}
        {tokens.length === 0 && <div className="sync-empty">尚未创建 API 令牌。</div>}
        {tokens.length > 0 && (
          <div className="sync-device-list">
            {tokens.map(entry => (
              <div className="sync-device sub-item" key={entry.id}>
                <div className="sync-device-main">
                  <div className="sync-device-name">{entry.name || 'API Token'}</div>
                  <div className="sync-device-sub">
                    {entry.scope === 'write' ? '读写 write' : '只读 read'} · 创建 {fmtDateTime(entry.createdAt)}
                    {entry.lastUsedAt ? ` · 最近使用 ${fmtDateTime(entry.lastUsedAt)}` : ' · 未使用'}
                  </div>
                </div>
                <div className="sync-actions">
                  <button
                    className="ghost-btn small"
                    disabled={!!tokenBusy}
                    onClick={() => onDeleteToken(entry)}
                  >
                    删除
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </section>

{cookieOpen && (
  <div className="modal" onClick={closeCookieModal}>
    <div className="modal-body paste-modal" onClick={e => e.stopPropagation()}>
      <div className="modal-head">
        <span className="modal-title">导入 Cookie</span>
        <button className="icon-btn modal-close" onClick={closeCookieModal} title="关闭" disabled={cookieBusy}>
          {iconClose}
        </button>
      </div>
      <div className="paste-body">
        <div className="sync-hint">
          支持 Netscape cookies.txt（含 #HttpOnly_ 行）或浏览器导出的 Cookie JSON。
          导入内容仅保存在本机数据目录，不会回显 Cookie 值，也不会随跨设备同步发送。
        </div>
        <input
          className="cookie-file"
          type="file"
          accept=".txt,.json,text/plain,application/json"
          disabled={cookieBusy}
          onChange={e => {
            const file = e.target.files?.[0] || null
            onPickCookieFile(file)
            e.target.value = ''
          }}
        />
        <textarea
          className="paste-area cookie-area"
          value={cookieText}
          disabled={cookieBusy}
          onChange={e => setCookieText(e.target.value)}
          placeholder={'可直接粘贴 Netscape cookies.txt 文本或浏览器导出的 JSON：\n# Netscape HTTP Cookie File\n.example.com\tTRUE\t/\tTRUE\t0\tname\tvalue'}
        />
        {cookieError && <div className="sync-error">{cookieError}</div>}
        <div className="paste-foot">
          <span className="playlist-count">
            {cookieText.trim() ? `待导入内容 ${cookieText.length.toLocaleString()} 字符` : '选择文件或粘贴内容'}
          </span>
          <div className="toolbar">
            <button className="ghost-btn small" disabled={cookieBusy} onClick={closeCookieModal}>取消</button>
            <button
              className="primary-btn small"
              disabled={cookieBusy || !cookieText.trim()}
              onClick={onImportCookies}
            >
              {cookieBusy ? '导入中…' : '导入并保存'}
            </button>
          </div>
        </div>
      </div>
    </div>
  </div>
)}

    </>
  )
}
