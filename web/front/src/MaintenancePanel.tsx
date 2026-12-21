import { useEffect, useState } from 'react'

const API = ''

async function readJson(r: Response): Promise<any> {
  const text = await r.text()
  if (!text.trim()) throw new Error('服务端没有返回数据，请重试')
  try {
    return JSON.parse(text)
  } catch {
    throw new Error(text.trim().slice(0, 200))
  }
}

function fmtBytes(n: number): string {
  const v = Number(n) || 0
  if (v < 1024) return `${v} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let x = v / 1024
  let i = 0
  while (x >= 1024 && i < units.length - 1) {
    x /= 1024
    i++
  }
  return `${x.toFixed(x >= 100 ? 0 : x >= 10 ? 1 : 2)} ${units[i]}`
}

type StatEntry = { name: string; size: number; count: number }

type StorageStats = {
  downloadDir: string
  totalBytes: number
  totalFiles: number
  folders: StatEntry[]
  extensions: StatEntry[]
  trashCount: number
  trashBytes: number
}

type TrashEntry = {
  id: string
  fileName: string
  originalPath: string
  size: number
  title: string
  deletedAt: number
}

type DupGroup = {
  size: number
  hash: string
  keep: string
  paths: string[]
  wasted: number
}

type DupResult = {
  root: string
  scannedFiles: number
  groups: DupGroup[]
  duplicateFiles: number
  wastedBytes: number
}

type RuleEntry = {
  name: string
  hosts: string[]
  builtin?: boolean
  kind?: string
  pattern?: string
  referer?: string
  urlTemplate?: string
  group?: string | number
}

const EMPTY_STATS: StorageStats = {
  downloadDir: '',
  totalBytes: 0,
  totalFiles: 0,
  folders: [],
  extensions: [],
  trashCount: 0,
  trashBytes: 0,
}

export default function MaintenancePanel({
  setToast,
  lang = 'zh',
}: {
  setToast: (msg: string) => void
  lang?: 'zh' | 'en'
}) {
  const L = (zh: string, en: string) => (lang === 'en' ? en : zh)
  const [stats, setStats] = useState<StorageStats>(EMPTY_STATS)
  const [statsLoading, setStatsLoading] = useState(false)
  const [trash, setTrash] = useState<TrashEntry[]>([])
  const [trashBusy, setTrashBusy] = useState('')
  const [dup, setDup] = useState<DupResult | null>(null)
  const [dupLoading, setDupLoading] = useState(false)
  const [dupBusy, setDupBusy] = useState(false)
  const [dupChecked, setDupChecked] = useState<Record<string, boolean>>({})
  const [m3uContent, setM3uContent] = useState('')
  const [m3uCount, setM3uCount] = useState(0)
  const [m3uBusy, setM3uBusy] = useState('')
  const [m3uImport, setM3uImport] = useState('')
  const [m3uKind, setM3uKind] = useState<'video' | 'audio'>('video')
  const [m3uPrefix, setM3uPrefix] = useState('')
  const [m3uTemplate, setM3uTemplate] = useState('')
  const [rules, setRules] = useState<RuleEntry[]>([])
  const [rulesLoading, setRulesLoading] = useState(false)
  const [rulesBusy, setRulesBusy] = useState('')
  const [rulesError, setRulesError] = useState('')
  const [rulesEdit, setRulesEdit] = useState(false)
  const [rulesDraft, setRulesDraft] = useState('[]')

  const customRules = rules.filter(r => !r.builtin)

  const refreshStats = async () => {
    setStatsLoading(true)
    try {
      const r = await fetch(`${API}/api/storage/stats`)
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '读取空间统计失败')
      setStats({
        ...EMPTY_STATS,
        ...d,
        folders: Array.isArray(d?.folders) ? d.folders : [],
        extensions: Array.isArray(d?.extensions) ? d.extensions : [],
      })
    } catch (e: any) {
      setToast(`${L('读取空间统计失败', 'Failed to load storage stats')}：${e?.message || ''}`)
    } finally {
      setStatsLoading(false)
    }
  }

  const refreshTrash = async () => {
    try {
      const r = await fetch(`${API}/api/trash`)
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '读取回收站失败')
      setTrash(Array.isArray(d?.items) ? d.items : [])
    } catch (e: any) {
      setToast(`${L('读取回收站失败', 'Failed to load trash')}：${e?.message || ''}`)
    }
  }

  const loadRules = async () => {
    setRulesLoading(true)
    setRulesError('')
    try {
      const r = await fetch(`${API}/api/rules`)
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '读取站点规则失败')
      const list: RuleEntry[] = Array.isArray(d) ? d : []
      setRules(list)
      setRulesDraft(JSON.stringify(list.filter(x => !x.builtin), null, 2))
    } catch (e: any) {
      setRulesError(e?.message || '读取站点规则失败')
    } finally {
      setRulesLoading(false)
    }
  }

  useEffect(() => {
    void refreshStats()
    void refreshTrash()
    void loadRules()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  async function onRestoreTrash(entry: TrashEntry) {
    if (trashBusy) return
    setTrashBusy(`restore:${entry.id}`)
    try {
      const r = await fetch(`${API}/api/trash/restore`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ id: entry.id }),
      })
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '恢复失败')
      setToast(`${L('已恢复', 'Restored')}：${d.path || entry.fileName}`)
      await Promise.all([refreshTrash(), refreshStats()])
    } catch (e: any) {
      setToast(`${L('恢复失败', 'Restore failed')}：${e?.message || ''}`)
    } finally {
      setTrashBusy('')
    }
  }

  async function onDeleteTrash(entry: TrashEntry) {
    if (trashBusy) return
    if (!window.confirm(`${L('永久删除该文件？此操作不可恢复', 'Permanently delete this file? This cannot be undone')}\n${entry.fileName}`)) return
    setTrashBusy(`delete:${entry.id}`)
    try {
      const r = await fetch(`${API}/api/trash/delete`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ id: entry.id }),
      })
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '删除失败')
      setToast(L('已永久删除', 'Permanently deleted'))
      await Promise.all([refreshTrash(), refreshStats()])
    } catch (e: any) {
      setToast(`${L('删除失败', 'Delete failed')}：${e?.message || ''}`)
    } finally {
      setTrashBusy('')
    }
  }

  async function onEmptyTrash() {
    if (trashBusy || trash.length === 0) return
    if (!window.confirm(L('确定清空回收站？所有文件将被永久删除。', 'Empty the trash? All files will be permanently deleted.'))) return
    setTrashBusy('empty')
    try {
      const r = await fetch(`${API}/api/trash/empty`, { method: 'POST' })
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '清空失败')
      setToast(`${L('已清空回收站，释放', 'Trash emptied, freed')} ${fmtBytes(d.freed || 0)}`)
      await Promise.all([refreshTrash(), refreshStats()])
    } catch (e: any) {
      setToast(`${L('清空失败', 'Empty failed')}：${e?.message || ''}`)
    } finally {
      setTrashBusy('')
    }
  }

  async function onScanDuplicates() {
    if (dupLoading) return
    setDupLoading(true)
    try {
      const r = await fetch(`${API}/api/duplicates`)
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '扫描失败')
      setDup({
        root: d.root || '',
        scannedFiles: Number(d.scannedFiles) || 0,
        groups: Array.isArray(d.groups) ? d.groups : [],
        duplicateFiles: Number(d.duplicateFiles) || 0,
        wastedBytes: Number(d.wastedBytes) || 0,
      })
      setDupChecked({})
      setToast(`扫描完成：发现 ${Number(d.duplicateFiles) || 0} 个重复文件`)
    } catch (e: any) {
      setToast(`${L('扫描重复文件失败', 'Duplicate scan failed')}：${e?.message || ''}`)
    } finally {
      setDupLoading(false)
    }
  }

  const selectedDupPaths = Object.keys(dupChecked).filter(p => dupChecked[p])

  function checkAllDuplicateCopies() {
    if (!dup) return
    const next: Record<string, boolean> = {}
    for (const g of dup.groups) {
      for (const p of g.paths) {
        if (p !== g.keep) next[p] = true
      }
    }
    setDupChecked(next)
  }

  async function onCleanDuplicates() {
    if (dupBusy || selectedDupPaths.length === 0) return
    if (!window.confirm(`${L('将选中的重复文件移入回收站？', 'Move selected duplicate files to trash?')} (${selectedDupPaths.length})`)) return
    setDupBusy(true)
    try {
      const r = await fetch(`${API}/api/duplicates/clean`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ paths: selectedDupPaths }),
      })
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '清理失败')
      const failed = Number(d.failed) || 0
      setToast(`已移入回收站 ${Number(d.moved) || 0} 个文件${failed > 0 ? `，${failed} 个失败` : ''}`)
      await refreshStats()
      await refreshTrash()
      await onScanDuplicates()
    } catch (e: any) {
      setToast(`${L('清理重复文件失败', 'Cleanup failed')}：${e?.message || ''}`)
    } finally {
      setDupBusy(false)
    }
  }

  async function onExportM3u() {
    setM3uBusy('export')
    try {
      const r = await fetch(`${API}/api/m3u/export`)
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '导出失败')
      setM3uContent(String(d.content || ''))
      setM3uCount(Number(d.count) || 0)
      setToast(`已生成 M3U 播放列表，共 ${Number(d.count) || 0} 条`)
    } catch (e: any) {
      setToast(`${L('导出 M3U 失败', 'M3U export failed')}：${e?.message || ''}`)
    } finally {
      setM3uBusy('')
    }
  }

  async function onCopyM3u() {
    const text = m3uContent || (await (await fetch(`${API}/api/m3u/export`)).text())
    if (!m3uContent) {
      setM3uContent(text)
      setM3uCount(Math.max(0, text.split('\n').filter(l => l.trim().startsWith('#EXTINF')).length))
    }
    try {
      if (navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(text)
      } else {
        const ta = document.createElement('textarea')
        ta.value = text
        document.body.appendChild(ta)
        ta.select()
        document.execCommand('copy')
        document.body.removeChild(ta)
      }
      setToast('已复制 M3U 内容')
    } catch {
      setToast(L('复制失败，请手动选择内容', 'Copy failed, please select the content manually'))
    }
  }

  async function onImportM3u() {
    if (m3uBusy) return
    const content = m3uImport.trim()
    if (!content) {
      setToast('请粘贴 M3U 内容或先选择 .m3u / .m3u8 文件')
      return
    }
    setM3uBusy('import')
    try {
      const r = await fetch(`${API}/api/m3u/import`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          content,
          kind: m3uKind,
          titlePrefix: m3uPrefix.trim(),
          nameTemplate: m3uTemplate.trim(),
        }),
      })
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '导入失败')
      const parts = [`已入队 ${Number(d.count) || 0} 个任务`]
      if (Number(d.skipped) > 0) parts.push(`${Number(d.skipped)} 个已在队列`)
      if (Number(d.failed) > 0) parts.push(`${Number(d.failed)} 个失败`)
      setToast(parts.join('，'))
      if (Number(d.count) > 0) setM3uImport('')
      await refreshStats()
    } catch (e: any) {
      setToast(`${L('导入 M3U 失败', 'M3U import failed')}：${e?.message || ''}`)
    } finally {
      setM3uBusy('')
    }
  }

  function onPickM3uFile(file: File | null) {
    if (!file) return
    if (file.size > 4 * 1024 * 1024) {
      setToast('M3U 文件过大（最多 4MB）')
      return
    }
    const reader = new FileReader()
    reader.onload = () => {
      setM3uImport(String(reader.result || ''))
      setToast(`已读取文件：${file.name}`)
    }
    reader.onerror = () => setToast('读取文件失败')
    reader.readAsText(file, 'utf-8')
  }

  async function onSaveRules() {
    if (rulesBusy) return
    let parsed: unknown
    try {
      parsed = JSON.parse(rulesDraft)
    } catch (e: any) {
      setRulesError(`JSON 格式不正确：${e?.message || ''}`)
      return
    }
    if (!Array.isArray(parsed)) {
      setRulesError('自定义规则必须是 JSON 数组')
      return
    }
    setRulesBusy('save')
    setRulesError('')
    try {
      const r = await fetch(`${API}/api/rules/save`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ rules: parsed }),
      })
      const d = await readJson(r)
      if (!r.ok) throw new Error(d?.detail || '保存失败')
      const list: RuleEntry[] = Array.isArray(d?.rules) ? d.rules : []
      setRules(list)
      setRulesDraft(JSON.stringify(list.filter(x => !x.builtin), null, 2))
      setToast(`已保存 ${Number(d.count) || 0} 条自定义规则`)
    } catch (e: any) {
      setRulesError(e?.message || '保存站点规则失败')
    } finally {
      setRulesBusy('')
    }
  }

  return (
    <>
      <section className="me-section" aria-labelledby="storage-stats-title">
        <div className="section-head">
          <h2 className="me-title" id="storage-stats-title">
            {L('存储空间', 'Storage')} <span className="me-count">{stats.totalFiles}</span>
          </h2>
          <div className="toolbar">
            <button className="ghost-btn small" onClick={() => void refreshStats()} disabled={statsLoading}>
              {statsLoading ? L('统计中…', 'Scanning…') : L('刷新统计', 'Refresh')}
            </button>
          </div>
        </div>
        <div className="sync-card maint-card">
          <div className="maint-stats-grid">
            <div className="maint-stat">
              <span className="maint-stat-label">{L('下载目录占用', 'Downloads used')}</span>
              <strong className="maint-stat-value">{fmtBytes(stats.totalBytes)}</strong>
              <span className="maint-stat-sub">{stats.totalFiles} {L('个文件', 'files')}</span>
            </div>
            <div className="maint-stat">
              <span className="maint-stat-label">{L('回收站占用', 'Trash used')}</span>
              <strong className="maint-stat-value">{fmtBytes(stats.trashBytes)}</strong>
              <span className="maint-stat-sub">{stats.trashCount} {L('个文件', 'files')}</span>
            </div>
          </div>
          {stats.downloadDir && (
            <div className="maint-path" title={stats.downloadDir}>
              {stats.downloadDir}
            </div>
          )}
          {stats.folders.length > 0 && (
            <div className="maint-bars" aria-label={L('文件夹占用', 'Folder usage')}>
              {stats.folders.map(f => {
                const pct = stats.totalBytes > 0 ? Math.max(2, Math.round((f.size / stats.totalBytes) * 100)) : 0
                return (
                  <div className="maint-bar-row" key={`folder-${f.name}`}>
                    <span className="maint-bar-name" title={f.name}>{f.name}</span>
                    <span className="maint-bar-track">
                      <span className="maint-bar-fill" style={{ width: `${pct}%` }} />
                    </span>
                    <span className="maint-bar-value">{fmtBytes(f.size)} · {f.count}</span>
                  </div>
                )
              })}
            </div>
          )}
          {stats.extensions.length > 0 && (
            <div className="maint-chips" aria-label={L('扩展名分布', 'Extensions')}>
              {stats.extensions.map(ext => (
                <span className="playlist-chip" key={`ext-${ext.name}`}>
                  {ext.name} · {fmtBytes(ext.size)} · {ext.count}
                </span>
              ))}
            </div>
          )}
        </div>
      </section>

      <section className="me-section" aria-labelledby="trash-title">
        <div className="section-head">
          <h2 className="me-title" id="trash-title">
            {L('回收站', 'Trash')} <span className="me-count">{trash.length}</span>
          </h2>
          <div className="toolbar">
            <button className="ghost-btn small" onClick={() => void refreshTrash()}>
              {L('刷新', 'Refresh')}
            </button>
            <button className="ghost-btn small" onClick={() => void onEmptyTrash()} disabled={trash.length === 0 || !!trashBusy}>
              {L('清空回收站', 'Empty trash')}
            </button>
          </div>
        </div>
        <div className="sync-hint setting-hint">
          {L(
            '删除任务时文件会先移入回收站，可恢复或永久删除；重复文件清理也会移入这里。',
            'Files deleted with a task are moved to trash first and can be restored or removed permanently. Duplicate cleanup also moves files here.',
          )}
        </div>
        {trash.length === 0 ? (
          <div className="empty">{L('回收站是空的', 'Trash is empty')}</div>
        ) : (
          <div className="history-list">
            {trash.map(entry => (
              <div className="history-row maint-trash-row" key={entry.id}>
                <div className="maint-trash-main">
                  <span className="history-title" title={entry.originalPath}>
                    {entry.title || entry.fileName}
                  </span>
                  <span className="history-meta">
                    <span>{entry.fileName}</span>
                    <span>{fmtBytes(entry.size)}</span>
                    <span>{entry.deletedAt ? new Date(entry.deletedAt).toLocaleString() : ''}</span>
                    <span className="maint-path-inline" title={entry.originalPath}>{entry.originalPath}</span>
                  </span>
                </div>
                <div className="history-actions">
                  <button
                    className="ghost-btn small"
                    onClick={() => void onRestoreTrash(entry)}
                    disabled={!!trashBusy}
                  >
                    {trashBusy === `restore:${entry.id}` ? '恢复中…' : L('恢复', 'Restore')}
                  </button>
                  <button
                    className="ghost-btn small danger"
                    onClick={() => void onDeleteTrash(entry)}
                    disabled={!!trashBusy}
                  >
                    {L('永久删除', 'Delete')}
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
      </section>

      <section className="me-section" aria-labelledby="dup-title">
        <div className="section-head">
          <h2 className="me-title" id="dup-title">
            {L('重复文件清理', 'Duplicate files')}
            {dup && <span className="me-count">{dup.duplicateFiles}</span>}
          </h2>
          <div className="toolbar">
            <button className="ghost-btn small" onClick={() => void onScanDuplicates()} disabled={dupLoading}>
              {dupLoading ? L('扫描中…', 'Scanning…') : L('扫描重复文件', 'Scan duplicates')}
            </button>
          </div>
        </div>
        <div className="sync-hint setting-hint">
          {L(
            '按文件大小预筛后计算 SHA-256；每组保留首个文件，其余可勾选后移入回收站。仅允许清理下载目录内的文件。',
            'Pre-filter by size then SHA-256; the first file of each group is kept, others can be selected and moved to trash. Only files inside the downloads folder are allowed.',
          )}
        </div>
        {dup && (
          <div className="sync-card maint-card">
            <div className="maint-dup-head">
              <span>
                {L('已扫描', 'Scanned')} {dup.scannedFiles} {L('个文件，发现', 'files, found')} {dup.groups.length} {L('组重复，可释放', 'groups, reclaimable')} {fmtBytes(dup.wastedBytes)}
              </span>
              {dup.groups.length > 0 && (
                <div className="toolbar">
                  <button className="ghost-btn small" onClick={checkAllDuplicateCopies}>
                    {L('勾选重复副本', 'Select copies')}
                  </button>
                  <button className="ghost-btn small" onClick={() => setDupChecked({})}>
                    {L('全部不选', 'Clear')}
                  </button>
                  <button
                    className="primary-btn small"
                    disabled={selectedDupPaths.length === 0 || dupBusy}
                    onClick={() => void onCleanDuplicates()}
                  >
                    {dupBusy ? '清理中…' : `${L('移入回收站', 'Move to trash')} (${selectedDupPaths.length})`}
                  </button>
                </div>
              )}
            </div>
            {dup.groups.length === 0 ? (
              <div className="empty">{L('没有发现重复文件', 'No duplicates found')}</div>
            ) : (
              dup.groups.map((g, gi) => (
                <div className="maint-dup-group" key={`${g.hash}-${gi}`}>
                  <div className="maint-dup-title">
                    {L('重复组', 'Group')} {gi + 1} · {fmtBytes(g.size)} · {L('浪费', 'wasted')} {fmtBytes(g.wasted)} · {g.hash}
                  </div>
                  {g.paths.map(p => {
                    const isKeep = p === g.keep
                    return (
                      <label className="maint-dup-row" key={p}>
                        <input
                          type="checkbox"
                          checked={!!dupChecked[p]}
                          disabled={isKeep}
                          onChange={e => setDupChecked(prev => ({ ...prev, [p]: e.target.checked }))}
                        />
                        <span className="maint-dup-path" title={p}>{p}</span>
                        {isKeep && <span className="playlist-chip">{L('保留', 'Keep')}</span>}
                      </label>
                    )
                  })}
                </div>
              ))
            )}
          </div>
        )}
      </section>

      <section className="me-section" aria-labelledby="m3u-title">
        <div className="section-head">
          <h2 className="me-title" id="m3u-title">{L('M3U 播放列表', 'M3U playlist')}</h2>
          <div className="toolbar">
            <button className="ghost-btn small" onClick={() => void onExportM3u()} disabled={m3uBusy === 'export'}>
              {m3uBusy === 'export' ? '生成中…' : L('生成导出内容', 'Generate')}
            </button>
            <button className="ghost-btn small" onClick={() => void onCopyM3u()}>
              {L('复制内容', 'Copy')}
            </button>
            <a className="ghost-btn small" href={`${API}/api/m3u/export?raw=1`} download>
              {L('下载 .m3u8', 'Download .m3u8')}
            </a>
          </div>
        </div>
        <div className="sync-card maint-card">
          <div className="maint-m3u-grid">
            <div>
              <div className="maint-label">
                {L('导出（下载目录媒体 + 已完成任务）', 'Export (media files + completed tasks)')}
                {m3uCount > 0 && <span className="me-count">{m3uCount}</span>}
              </div>
              <textarea
                className="paste-area maint-m3u-area"
                readOnly
                value={m3uContent}
                placeholder={L('点击「生成导出内容」预览 M3U 文本', 'Click "Generate" to preview M3U text')}
                aria-label={L('导出的 M3U 内容', 'Exported M3U content')}
              />
            </div>
            <div>
              <div className="maint-label">{L('导入 M3U 到下载队列', 'Import M3U into queue')}</div>
              <textarea
                className="paste-area maint-m3u-area"
                value={m3uImport}
                onChange={e => setM3uImport(e.target.value)}
                placeholder={L('粘贴 M3U / M3U8 文本，或选择文件…', 'Paste M3U / M3U8 text or pick a file…')}
                aria-label={L('待导入的 M3U 内容', 'M3U content to import')}
              />
              <div className="maint-m3u-options">
                <label className="playlist-filter-check">
                  <span>{L('类型', 'Kind')}</span>
                  <select
                    className="setting-select"
                    value={m3uKind}
                    onChange={e => setM3uKind(e.target.value === 'audio' ? 'audio' : 'video')}
                    aria-label={L('导入类型', 'Import kind')}
                  >
                    <option value="video">{L('视频（最佳画质）', 'Video (best)')}</option>
                    <option value="audio">{L('音频（仅音频）', 'Audio only')}</option>
                  </select>
                </label>
                <input
                  className="sync-input setting-input"
                  value={m3uPrefix}
                  onChange={e => setM3uPrefix(e.target.value)}
                  placeholder={L('标题前缀（可选）', 'Title prefix (optional)')}
                  aria-label={L('标题前缀', 'Title prefix')}
                />
                <input
                  className="sync-input setting-input"
                  value={m3uTemplate}
                  onChange={e => setM3uTemplate(e.target.value)}
                  placeholder={L('命名模板（可选）', 'Name template (optional)')}
                  aria-label={L('命名模板', 'Name template')}
                />
              </div>
              <div className="toolbar">
                <input
                  type="file"
                  accept=".m3u,.m3u8,text/plain"
                  onChange={e => {
                    onPickM3uFile(e.target.files?.[0] || null)
                    e.currentTarget.value = ''
                  }}
                  aria-label={L('选择 M3U 文件', 'Pick M3U file')}
                />
                <button
                  className="primary-btn small"
                  onClick={() => void onImportM3u()}
                  disabled={m3uBusy === 'import' || !m3uImport.trim()}
                >
                  {m3uBusy === 'import' ? '导入中…' : L('导入并加入队列', 'Import to queue')}
                </button>
              </div>
            </div>
          </div>
        </div>
      </section>

      <section className="me-section" aria-labelledby="rules-title">
        <div className="section-head">
          <h2 className="me-title" id="rules-title">
            {L('站点规则', 'Site rules')} <span className="me-count">{rules.length}</span>
          </h2>
          <div className="toolbar">
            <button className="ghost-btn small" onClick={() => void loadRules()} disabled={rulesLoading}>
              {rulesLoading ? '读取中…' : L('刷新规则', 'Refresh')}
            </button>
            <button
              className={`ghost-btn small${rulesEdit ? ' active' : ''}`}
              aria-pressed={rulesEdit}
              onClick={() => setRulesEdit(v => !v)}
            >
              {rulesEdit ? L('收起编辑', 'Close editor') : L('编辑自定义规则', 'Edit custom rules')}
            </button>
          </div>
        </div>
        <div className="sync-hint setting-hint">
          {L(
            '内置规则与自定义规则（最多 100 条）：支持 referer / direct / regex / json 类型，自定义规则可设置 hosts、pattern、referer、urlTemplate 与 group。',
            'Built-in and custom rules (up to 100): referer / direct / regex / json kinds with hosts, pattern, referer, urlTemplate and group.',
          )}
        </div>
        {rulesError && <div className="error" role="alert">{rulesError}</div>}
        {rules.length === 0 && !rulesLoading ? (
          <div className="empty">{L('暂无站点规则', 'No site rules')}</div>
        ) : (
          <div className="maint-rules-list">
            {rules.map((r, i) => (
              <div className="sync-card maint-rule-card" key={`${r.name}-${i}`}>
                <div className="maint-rule-head">
                  <strong className="maint-rule-name">{r.name || 'custom'}</strong>
                  <span className={`playlist-chip${r.builtin ? '' : ' custom'}`}>
                    {r.builtin ? L('内置', 'Built-in') : (r.kind || 'custom')}
                  </span>
                </div>
                <div className="maint-chips">
                  {(r.hosts || []).map(h => (
                    <span className="playlist-chip" key={`${r.name}-${h}`}>{h}</span>
                  ))}
                </div>
                {(r.pattern || r.referer || r.urlTemplate || r.group !== undefined) && (
                  <div className="maint-rule-detail">
                    {r.referer && <span>referer: {r.referer}</span>}
                    {r.urlTemplate && <span>urlTemplate: {r.urlTemplate}</span>}
                    {r.pattern && <span>pattern: {r.pattern}</span>}
                    {r.group !== undefined && r.group !== '' && <span>group: {String(r.group)}</span>}
                  </div>
                )}
              </div>
            ))}
          </div>
        )}
        {rulesEdit && (
          <div className="sync-card maint-card">
            <div className="maint-label">
              {L('自定义规则 JSON（仅非内置规则，共', 'Custom rules JSON (non-built-in only,')} {customRules.length} {L('条）', ')')}
            </div>
            <textarea
              className="paste-area maint-rules-editor"
              value={rulesDraft}
              onChange={e => setRulesDraft(e.target.value)}
              spellCheck={false}
              aria-label={L('自定义规则 JSON', 'Custom rules JSON')}
            />
            <div className="toolbar">
              <button
                className="ghost-btn small"
                onClick={() => setRulesDraft(JSON.stringify(customRules, null, 2))}
              >
                {L('还原', 'Reset')}
              </button>
              <button
                className="primary-btn small"
                onClick={() => void onSaveRules()}
                disabled={rulesBusy === 'save'}
              >
                {rulesBusy === 'save' ? '保存中…' : L('保存规则', 'Save rules')}
              </button>
            </div>
          </div>
        )}
      </section>
    </>
  )
}
