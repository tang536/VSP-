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
}

type ScheduledEntry = {
  id: string
  url: string
  title: string
  kind: 'video' | 'audio' | string
  saveDir: string
  runAt: number
  createdAt: number
  status: string
  taskId: string
  error: string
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
}: {
  setToast: (msg: string) => void
  iconBolt: ReactNode
  iconClose: ReactNode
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
  const [subBusy, setSubBusy] = useState('')
  const [subError, setSubError] = useState('')
  const [schedules, setSchedules] = useState<ScheduledEntry[]>([])
  const [schedUrl, setSchedUrl] = useState('')
  const [schedTitle, setSchedTitle] = useState('')
  const [schedKind, setSchedKind] = useState<'video' | 'audio'>('video')
  const [schedAt, setSchedAt] = useState(() => toLocalDateTimeInput(Date.now() + 3600_000))
  const [schedError, setSchedError] = useState('')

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

  useEffect(() => {
    refreshConfig()
    refreshCookieStats()
    refreshSubscriptions()
    refreshSchedules()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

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
        }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '添加失败')
      setSubUrl('')
      setSubTitle('')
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
      const errors = results.filter((item: any) => item?.status === 'error')
      if (errors.length > 0) {
        setSubError(String(errors[0]?.error || '部分订阅检查失败'))
        setToast(`检查完成，新增 ${added} 个任务，${errors.length} 个订阅失败`)
      } else if (!sub && results.length === 0) {
        setToast('没有到期的订阅')
      } else {
        setToast(`检查完成，新增 ${added} 个下载任务`)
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
    if (!Number.isFinite(runMs) || runMs <= 0) {
      setSchedError('请选择执行时间')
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
          runAt: runMs,
        }),
      })
      const data = await readJson(r)
      if (!r.ok) throw new Error(data?.detail || '添加定时任务失败')
      setSchedUrl('')
      setSchedTitle('')
      setSchedAt(toLocalDateTimeInput(Date.now() + 3600_000))
      setToast('已添加定时下载')
      await refreshSchedules()
    } catch (e: any) {
      setSchedError(e?.message || '添加定时任务失败')
    } finally {
      setSubBusy('')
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
        <div className="sync-hint">
          后台每 30 秒检查到期订阅，自动展开频道 / 合集 / 播放列表，去重后只把新条目加入下载队列。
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
          <input
            className="sync-input sched-time-input"
            type="datetime-local"
            value={schedAt}
            onChange={e => setSchedAt(e.target.value)}
            aria-label="执行时间"
          />
          <button
            className="primary-btn small"
            disabled={subBusy === 'schedule-add' || !schedUrl.trim() || !schedAt}
            onClick={onAddSchedule}
          >
            {subBusy === 'schedule-add' ? '添加中…' : '添加定时'}
          </button>
        </div>
        <div className="sync-hint">
          到点后自动加入下载队列；关闭页面或重启后端后仍会按保存的时间执行。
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
                    {item.kind === 'audio' ? '音频' : '视频'} · {item.status === 'pending'
                      ? `计划 ${fmtDateTime(item.runAt)}`
                      : `${item.status === 'done' ? '已入队' : item.status === 'error' ? '失败' : item.status} · ${fmtDateTime(item.runAt)}`}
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
