using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Channels;
using System.Threading.Tasks;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Hosting;

// ---------------- 回收站 / 存储统计 / 重复文件 / LIVE 事件 ----------------

sealed record TrashEntryDto(
    string Id, string FileName, string OriginalPath, long Size, string Title, long DeletedAt);

sealed class TrashMeta
{
    public string Id { get; set; } = "";
    public string FileName { get; set; } = "";
    public string OriginalPath { get; set; } = "";
    public long Size { get; set; }
    public string Title { get; set; } = "";
    public long DeletedAt { get; set; }
}

/// <summary>删除文件先移到数据目录下的回收站，可恢复或彻底清空。</summary>
sealed class TrashManager
{
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };
    private readonly object _gate = new();
    private readonly string _root;

    public TrashManager(string dataDir)
    {
        _root = Path.Combine(dataDir, "trash");
    }

    public string Root => _root;

    private static long PathSize(string path)
    {
        try
        {
            if (File.Exists(path)) return new FileInfo(path).Length;
            if (Directory.Exists(path))
            {
                long total = 0;
                foreach (var file in Directory.EnumerateFiles(path, "*", SearchOption.AllDirectories))
                {
                    try { total += new FileInfo(file).Length; } catch { }
                }
                return total;
            }
        }
        catch { }
        return 0;
    }

    private static void CopyDirectory(string source, string dest)
    {
        Directory.CreateDirectory(dest);
        foreach (var file in Directory.EnumerateFiles(source))
        {
            var target = Path.Combine(dest, Path.GetFileName(file));
            File.Copy(file, target, overwrite: true);
        }
        foreach (var dir in Directory.EnumerateDirectories(source))
        {
            var target = Path.Combine(dest, Path.GetFileName(dir));
            CopyDirectory(dir, target);
        }
    }

    private TrashEntryDto? ReadEntry(string dir)
    {
        try
        {
            var metaFile = Path.Combine(dir, "meta.json");
            if (!File.Exists(metaFile)) return null;
            var meta = JsonSerializer.Deserialize<TrashMeta>(File.ReadAllText(metaFile), JsonOpts);
            if (meta is null || string.IsNullOrWhiteSpace(meta.Id)) return null;
            var file = Path.Combine(dir, meta.FileName);
            var exists = File.Exists(file) || Directory.Exists(file);
            var size = exists ? PathSize(file) : meta.Size;
            return new TrashEntryDto(meta.Id, meta.FileName, meta.OriginalPath, size, meta.Title, meta.DeletedAt);
        }
        catch { return null; }
    }

    public List<TrashEntryDto> List()
    {
        var list = new List<TrashEntryDto>();
        lock (_gate)
        {
            if (!Directory.Exists(_root)) return list;
            foreach (var dir in Directory.EnumerateDirectories(_root))
            {
                var entry = ReadEntry(dir);
                if (entry is not null) list.Add(entry);
            }
        }
        return list.OrderByDescending(e => e.DeletedAt).ToList();
    }

    public bool MoveToTrash(string path, string title = "")
    {
        try
        {
            if (string.IsNullOrWhiteSpace(path)) return false;
            var isFile = File.Exists(path);
            var isDir = !isFile && Directory.Exists(path);
            if (!isFile && !isDir) return false;
            var full = Path.GetFullPath(path);
            var name = Path.GetFileName(full);
            if (string.IsNullOrWhiteSpace(name)) return false;
            lock (_gate)
            {
                Directory.CreateDirectory(_root);
                var id = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString() + "-" +
                         Guid.NewGuid().ToString("N")[..8];
                var dir = Path.Combine(_root, id);
                Directory.CreateDirectory(dir);
                var dest = Path.Combine(dir, name);
                if (isFile)
                {
                    try
                    {
                        File.Move(full, dest);
                    }
                    catch (IOException)
                    {
                        // 跨卷或目标已存在：复制后删除源文件。
                        File.Copy(full, dest, overwrite: true);
                        File.Delete(full);
                    }
                }
                else
                {
                    try
                    {
                        Directory.Move(full, dest);
                    }
                    catch (IOException)
                    {
                        // 跨卷：递归复制后删除原目录。
                        CopyDirectory(full, dest);
                        Directory.Delete(full, true);
                    }
                }
                var meta = new TrashMeta
                {
                    Id = id,
                    FileName = name,
                    OriginalPath = full,
                    Size = PathSize(dest),
                    Title = title ?? "",
                    DeletedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                };
                File.WriteAllText(Path.Combine(dir, "meta.json"),
                    JsonSerializer.Serialize(meta, JsonOpts));
            }
            return true;
        }
        catch { return false; }
    }

    private string? FindDirById(string id)
    {
        if (string.IsNullOrWhiteSpace(id) || !Directory.Exists(_root)) return null;
        foreach (var dir in Directory.EnumerateDirectories(_root))
        {
            var entry = ReadEntry(dir);
            if (entry is not null && string.Equals(entry.Id, id, StringComparison.Ordinal)) return dir;
        }
        return null;
    }

    public (bool Ok, string Path, string Error) Restore(string id)
    {
        lock (_gate)
        {
            try
            {
                var dir = FindDirById((id ?? "").Trim());
                if (dir is null) return (false, "", "回收站条目不存在");
                var metaFile = Path.Combine(dir, "meta.json");
                var meta = JsonSerializer.Deserialize<TrashMeta>(File.ReadAllText(metaFile), JsonOpts);
                if (meta is null) return (false, "", "回收站条目损坏");
                var src = Path.Combine(dir, meta.FileName);
                var srcIsDir = Directory.Exists(src);
                if (!File.Exists(src) && !srcIsDir)
                    return (false, "", "回收站中的文件已丢失");
                var target = string.IsNullOrWhiteSpace(meta.OriginalPath)
                    ? src
                    : Path.GetFullPath(meta.OriginalPath);
                var parent = Path.GetDirectoryName(target);
                if (string.IsNullOrWhiteSpace(parent)) return (false, "", "原始路径无效");
                Directory.CreateDirectory(parent);
                var n = 1;
                if (srcIsDir)
                {
                    var baseName = Path.GetFileName(target.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
                    while (File.Exists(target) || Directory.Exists(target))
                        target = Path.Combine(parent, $"{baseName} (恢复 {n++})");
                    try
                    {
                        Directory.Move(src, target);
                    }
                    catch (IOException)
                    {
                        CopyDirectory(src, target);
                        Directory.Delete(src, true);
                    }
                }
                else
                {
                    if (File.Exists(target) || Directory.Exists(target))
                    {
                        var stem = Path.GetFileNameWithoutExtension(target);
                        var ext = Path.GetExtension(target);
                        while (File.Exists(target) || Directory.Exists(target))
                        {
                            target = Path.Combine(parent, $"{stem} (恢复 {n++}){ext}");
                        }
                    }
                    try
                    {
                        File.Move(src, target);
                    }
                    catch (IOException)
                    {
                        File.Copy(src, target, overwrite: false);
                        File.Delete(src);
                    }
                }
                try { Directory.Delete(dir, true); } catch { }
                return (true, target, "");
            }
            catch (Exception ex)
            {
                return (false, "", ex.Message);
            }
        }
    }

    public (bool Ok, long Size, string Error) DeletePermanent(string id)
    {
        lock (_gate)
        {
            try
            {
                var dir = FindDirById((id ?? "").Trim());
                if (dir is null) return (false, 0, "回收站条目不存在");
                var entry = ReadEntry(dir);
                var size = entry?.Size ?? 0;
                Directory.Delete(dir, true);
                return (true, size, "");
            }
            catch (Exception ex)
            {
                return (false, 0, ex.Message);
            }
        }
    }

    public (int Count, long Freed) Empty()
    {
        lock (_gate)
        {
            int count = 0;
            long freed = 0;
            if (!Directory.Exists(_root)) return (0, 0);
            foreach (var dir in Directory.EnumerateDirectories(_root).ToList())
            {
                try
                {
                    var entry = ReadEntry(dir);
                    if (entry is not null)
                    {
                        count++;
                        freed += entry.Size;
                    }
                    Directory.Delete(dir, true);
                }
                catch { }
            }
            return (count, freed);
        }
    }

    public (int Count, long Size) Stats()
    {
        lock (_gate)
        {
            int count = 0;
            long size = 0;
            if (!Directory.Exists(_root)) return (0, 0);
            foreach (var dir in Directory.EnumerateDirectories(_root))
            {
                var entry = ReadEntry(dir);
                if (entry is null) continue;
                count++;
                size += entry.Size;
            }
            return (count, size);
        }
    }
}

static class StorageTools
{
    private static readonly HashSet<string> MediaExts = new(StringComparer.OrdinalIgnoreCase)
    {
        ".mp4", ".mkv", ".webm", ".flv", ".mov", ".m4v", ".avi", ".ts", ".mpg", ".mpeg",
        ".mp3", ".m4a", ".flac", ".wav", ".aac", ".ogg", ".opus", ".wma",
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp",
    };

    public static bool IsMediaFile(string path) => MediaExts.Contains(Path.GetExtension(path));

    public static bool IsUnderRoot(string root, string path)
    {
        try
        {
            var r = Path.GetFullPath(root).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                    + Path.DirectorySeparatorChar;
            var p = Path.GetFullPath(path);
            return p.StartsWith(r, OperatingSystem.IsWindows()
                ? StringComparison.OrdinalIgnoreCase
                : StringComparison.Ordinal);
        }
        catch { return false; }
    }

    public static object BuildStats(string dir, TrashManager trash)
    {
        long totalBytes = 0;
        int totalFiles = 0;
        var folders = new Dictionary<string, (long Size, int Count)>(StringComparer.OrdinalIgnoreCase);
        var exts = new Dictionary<string, (long Size, int Count)>(StringComparer.OrdinalIgnoreCase);
        if (Directory.Exists(dir))
        {
            try
            {
                foreach (var file in Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories))
                {
                    try
                    {
                        var info = new FileInfo(file);
                        if (!info.Exists) continue;
                        totalBytes += info.Length;
                        totalFiles++;
                        var rel = Path.GetRelativePath(dir, file);
                        var sep = rel.IndexOfAny(new[] { Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar });
                        var folder = sep < 0 ? "（根目录）" : rel[..sep];
                        folders.TryGetValue(folder, out var fv);
                        folders[folder] = (fv.Size + info.Length, fv.Count + 1);
                        var ext = string.IsNullOrWhiteSpace(info.Extension) ? "（无扩展名）" : info.Extension.ToLowerInvariant();
                        exts.TryGetValue(ext, out var ev);
                        exts[ext] = (ev.Size + info.Length, ev.Count + 1);
                    }
                    catch { /* skip inaccessible */ }
                }
            }
            catch { /* directory inaccessible */ }
        }
        var trashStats = trash.Stats();
        return new
        {
            downloadDir = dir,
            totalBytes,
            totalFiles,
            folders = folders.OrderByDescending(kv => kv.Value.Size).Take(12)
                .Select(kv => new { name = kv.Key, size = kv.Value.Size, count = kv.Value.Count }).ToList(),
            extensions = exts.OrderByDescending(kv => kv.Value.Size).Take(12)
                .Select(kv => new { name = kv.Key, size = kv.Value.Size, count = kv.Value.Count }).ToList(),
            trashCount = trashStats.Count,
            trashBytes = trashStats.Size,
        };
    }

    private static string? HashFile(string path)
    {
        try
        {
            using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16,
                FileOptions.SequentialScan);
            using var sha = SHA256.Create();
            var hash = sha.ComputeHash(stream);
            return Convert.ToHexString(hash).ToLowerInvariant();
        }
        catch { return null; }
    }

    public static object ScanDuplicates(string dir, int maxFiles = 40000)
    {
        var bySize = new Dictionary<long, List<string>>();
        int scanned = 0;
        if (Directory.Exists(dir))
        {
            try
            {
                foreach (var file in Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories))
                {
                    if (scanned >= maxFiles) break;
                    try
                    {
                        var info = new FileInfo(file);
                        if (!info.Exists || info.Length <= 0) continue;
                        scanned++;
                        if (!bySize.TryGetValue(info.Length, out var list))
                        {
                            list = new List<string>();
                            bySize[info.Length] = list;
                        }
                        list.Add(file);
                    }
                    catch { }
                }
            }
            catch { }
        }
        var groups = new List<(long Size, string Hash, string Keep, List<string> Paths, long Wasted)>();
        long wasted = 0;
        int dupFiles = 0;
        foreach (var kv in bySize.Where(kv => kv.Value.Count > 1).OrderByDescending(kv => kv.Key * (kv.Value.Count - 1)))
        {
            var byHash = new Dictionary<string, List<string>>(StringComparer.Ordinal);
            foreach (var file in kv.Value)
            {
                var h = HashFile(file);
                if (h is null) continue;
                if (!byHash.TryGetValue(h, out var list))
                {
                    list = new List<string>();
                    byHash[h] = list;
                }
                list.Add(file);
            }
            foreach (var hashGroup in byHash.Where(v => v.Value.Count > 1))
            {
                var paths = hashGroup.Value.OrderBy(p => p, StringComparer.OrdinalIgnoreCase).ToList();
                var groupWasted = kv.Key * (paths.Count - 1);
                wasted += groupWasted;
                dupFiles += paths.Count;
                groups.Add((kv.Key, hashGroup.Key[..16], paths[0], paths, groupWasted));
                if (groups.Count >= 500) break;
            }
            if (groups.Count >= 500) break;
        }
        return new
        {
            root = dir,
            scannedFiles = scanned,
            groups = groups.OrderByDescending(g => g.Wasted)
                .Select(g => new
                {
                    size = g.Size,
                    hash = g.Hash,
                    keep = g.Keep,
                    paths = g.Paths,
                    wasted = g.Wasted,
                }).ToList(),
            duplicateFiles = dupFiles,
            wastedBytes = wasted,
        };
    }

    public static int CleanDuplicates(string dir, IEnumerable<string> deletePaths, TrashManager trash, List<string> errors)
    {
        int moved = 0;
        foreach (var raw in deletePaths ?? Enumerable.Empty<string>())
        {
            var path = (raw ?? "").Trim();
            if (path.Length == 0) continue;
            if (!IsUnderRoot(dir, path))
            {
                errors.Add("拒绝删除下载目录之外的文件：" + path);
                continue;
            }
            if (!File.Exists(path))
            {
                errors.Add("文件不存在：" + path);
                continue;
            }
            if (trash.MoveToTrash(path, "重复文件"))
            {
                moved++;
            }
            else
            {
                errors.Add("移入回收站失败：" + path);
            }
        }
        return moved;
    }

    public static IEnumerable<(string Path, string Title)> CollectM3uEntries(
        DownloadTaskManager mgr, string dir)
    {
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var (path, title) in mgr.CompletedMedia())
        {
            if (string.IsNullOrWhiteSpace(path) || !File.Exists(path)) continue;
            if (!seen.Add(Path.GetFullPath(path))) continue;
            yield return (Path.GetFullPath(path), string.IsNullOrWhiteSpace(title) ? Path.GetFileName(path) : title);
        }
        if (Directory.Exists(dir))
        {
            IEnumerable<string> files;
            try { files = Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories).ToList(); }
            catch { files = Array.Empty<string>(); }
            foreach (var file in files.OrderBy(p => p, StringComparer.OrdinalIgnoreCase))
            {
                if (!IsMediaFile(file)) continue;
                var full = Path.GetFullPath(file);
                if (!seen.Add(full)) continue;
                yield return (full, Path.GetFileNameWithoutExtension(full));
            }
        }
    }

    public static string BuildM3u(DownloadTaskManager mgr, string dir) =>
        BuildM3uData(mgr, dir).Content;

    public static (string Content, int Count) BuildM3uData(DownloadTaskManager mgr, string dir)
    {
        var sb = new StringBuilder();
        sb.AppendLine("#EXTM3U");
        int count = 0;
        foreach (var (path, title) in CollectM3uEntries(mgr, dir))
        {
            sb.Append("#EXTINF:-1,").AppendLine((title ?? "").Replace('\r', ' ').Replace('\n', ' '));
            sb.AppendLine(path);
            count++;
        }
        return (sb.ToString(), count);
    }

    public static List<string> ParseM3uUrls(string content, int max = 200)
    {
        var urls = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var rawLine in (content ?? "").Split('\n'))
        {
            var line = rawLine.Trim().Trim('\uFEFF');
            if (line.Length == 0 || line.StartsWith("#")) continue;
            var bar = line.IndexOf('|');
            if (bar > 0) line = line[..bar].Trim();
            var match = Regex.Match(line, @"https?://[^\s""'<>]+", RegexOptions.IgnoreCase);
            if (!match.Success) continue;
            var url = match.Value.TrimEnd(',', ';', ')', ']');
            if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)) continue;
            if (uri.Scheme is not ("http" or "https")) continue;
            if (!seen.Add(url)) continue;
            urls.Add(url);
            if (urls.Count >= max) break;
        }
        return urls;
    }
}

sealed class LiveEventSubscription : IAsyncDisposable
{
    private readonly LiveEventHub _hub;
    private readonly Channel<string> _channel;
    private readonly CancellationTokenRegistration _reg;

    internal LiveEventSubscription(LiveEventHub hub, Channel<string> channel, CancellationToken ct)
    {
        _hub = hub;
        _channel = channel;
        _reg = ct.Register(() => hub.Unsubscribe(channel));
    }

    public ChannelReader<string> Reader => _channel.Reader;

    public ValueTask DisposeAsync()
    {
        _reg.Dispose();
        _hub.Unsubscribe(_channel);
        return ValueTask.CompletedTask;
    }
}

/// <summary>SSE 订阅中心：任务队列 / 订阅状态变化时推送给所有已连接页面。</summary>
sealed class LiveEventHub
{
    private readonly object _gate = new();
    private readonly List<Channel<string>> _subs = new();

    public int Count
    {
        get { lock (_gate) return _subs.Count; }
    }

    public LiveEventSubscription Subscribe(CancellationToken ct)
    {
        var channel = Channel.CreateBounded<string>(new BoundedChannelOptions(32)
        {
            FullMode = BoundedChannelFullMode.DropOldest,
            SingleReader = true,
            SingleWriter = false,
        });
        lock (_gate) _subs.Add(channel);
        return new LiveEventSubscription(this, channel, ct);
    }

    internal void Unsubscribe(Channel<string> channel)
    {
        lock (_gate) _subs.Remove(channel);
        try { channel.Writer.TryComplete(); } catch { }
    }

    public void PublishRaw(string frame)
    {
        List<Channel<string>> snapshot;
        lock (_gate) snapshot = _subs.ToList();
        foreach (var ch in snapshot) ch.Writer.TryWrite(frame);
    }

    public static string BuildFrame(string eventName, string dataJson)
    {
        var safe = (dataJson ?? "{}").Replace("\r", " ").Replace("\n", " ");
        return $"event: {eventName}\ndata: {safe}\n\n";
    }

    public static async Task WriteEventAsync(HttpResponse response, string eventName, string dataJson,
        CancellationToken ct)
    {
        await response.WriteAsync(BuildFrame(eventName, dataJson), ct);
        await response.Body.FlushAsync(ct);
    }

    public void Publish(string eventName, string dataJson) => PublishRaw(BuildFrame(eventName, dataJson));
}

sealed class LiveEventsPublisher : BackgroundService
{
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
    };
    private readonly DownloadTaskManager _mgr;
    private readonly WebStore _store;
    private readonly LiveEventHub _hub;

    public LiveEventsPublisher(DownloadTaskManager mgr, WebStore store, LiveEventHub hub)
    {
        _mgr = mgr;
        _store = store;
        _hub = hub;
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        string lastTasks = "";
        string lastSubs = "";
        int tick = 0;
        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                var tasksJson = JsonSerializer.Serialize(_mgr.Snapshot(), JsonOpts);
                if (tasksJson != lastTasks)
                {
                    lastTasks = tasksJson;
                    if (_hub.Count > 0) _hub.Publish("tasks", tasksJson);
                }
                var subs = _store.GetSubscriptions()
                    .Select(s => new { s.Id, s.Enabled, s.LastRunAt, s.LastStatus, s.LastAdded, s.LastError })
                    .ToList();
                var subsJson = JsonSerializer.Serialize(subs, JsonOpts);
                if (subsJson != lastSubs)
                {
                    lastSubs = subsJson;
                    if (_hub.Count > 0) _hub.Publish("subscriptions", subsJson);
                }
            }
            catch { }
            if (tick++ % 15 == 0 && _hub.Count > 0) _hub.PublishRaw(": ping\n\n");
            try { await Task.Delay(1200, stoppingToken); }
            catch { break; }
        }
    }
}
