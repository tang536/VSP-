using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace VSP.Core;

/// <summary>回收站条目。删除的下载文件/重复文件先移入这里，可恢复或永久删除。</summary>
public sealed class TrashEntry
{
    public string Id { get; init; } = "";
    public string FileName { get; init; } = "";
    public string OriginalPath { get; init; } = "";
    public long Size { get; init; }
    public string Title { get; init; } = "";
    public long DeletedAt { get; init; }
}

/// <summary>文件回收站：按条目子目录保存文件与 meta.json，支持列出、恢复、永久删除与清空。</summary>
public sealed class TrashService
{
    private sealed class TrashMeta
    {
        public string Id { get; set; } = "";
        public string FileName { get; set; } = "";
        public string OriginalPath { get; set; } = "";
        public long Size { get; set; }
        public string Title { get; set; } = "";
        public long DeletedAt { get; set; }
    }

    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };

    private readonly object _gate = new();
    private readonly string _root;

    public TrashService(string dataDir)
    {
        _root = Path.Combine(dataDir, "trash");
    }

    public string Root => _root;

    private static TrashEntry? ReadEntry(string dir)
    {
        try
        {
            var metaFile = Path.Combine(dir, "meta.json");
            if (!File.Exists(metaFile)) return null;
            var meta = JsonSerializer.Deserialize<TrashMeta>(File.ReadAllText(metaFile), JsonOpts);
            if (meta is null || string.IsNullOrWhiteSpace(meta.Id)) return null;
            var file = Path.Combine(dir, meta.FileName);
            var size = File.Exists(file) ? new FileInfo(file).Length : meta.Size;
            return new TrashEntry
            {
                Id = meta.Id,
                FileName = meta.FileName,
                OriginalPath = meta.OriginalPath,
                Size = size,
                Title = meta.Title,
                DeletedAt = meta.DeletedAt,
            };
        }
        catch { return null; }
    }

    public List<TrashEntry> List()
    {
        var list = new List<TrashEntry>();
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
            if (string.IsNullOrWhiteSpace(path) || !File.Exists(path)) return false;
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
                try
                {
                    File.Move(full, dest);
                }
                catch (IOException)
                {
                    File.Copy(full, dest, overwrite: true);
                    File.Delete(full);
                }
                var meta = new TrashMeta
                {
                    Id = id,
                    FileName = name,
                    OriginalPath = full,
                    Size = File.Exists(dest) ? new FileInfo(dest).Length : 0,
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
                if (!File.Exists(src)) return (false, "", "回收站中的文件已丢失");
                var target = string.IsNullOrWhiteSpace(meta.OriginalPath)
                    ? src
                    : Path.GetFullPath(meta.OriginalPath);
                var parent = Path.GetDirectoryName(target);
                if (string.IsNullOrWhiteSpace(parent)) return (false, "", "原始路径无效");
                Directory.CreateDirectory(parent);
                if (File.Exists(target))
                {
                    var stem = Path.GetFileNameWithoutExtension(target);
                    var ext = Path.GetExtension(target);
                    var n = 1;
                    while (File.Exists(target))
                        target = Path.Combine(parent, $"{stem} (恢复 {n++}){ext}");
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

public sealed record StorageStatRow(string Name, long Size, int Count);

public sealed record StorageStats(
    string DownloadDir, long TotalBytes, int TotalFiles,
    IReadOnlyList<StorageStatRow> Folders, IReadOnlyList<StorageStatRow> Extensions,
    int TrashCount, long TrashBytes);

/// <summary>桌面端空间统计、重复文件清理与 M3U 播放列表导入导出。</summary>
public static class StorageMaintenance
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

    public static StorageStats BuildStats(string dir, TrashService trash)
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
                        var sep = rel.IndexOfAny([Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar]);
                        var folder = sep < 0 ? "（根目录）" : rel[..sep];
                        folders.TryGetValue(folder, out var fv);
                        folders[folder] = (fv.Size + info.Length, fv.Count + 1);
                        var ext = string.IsNullOrWhiteSpace(info.Extension) ? "（无扩展名）" : info.Extension.ToLowerInvariant();
                        exts.TryGetValue(ext, out var ev);
                        exts[ext] = (ev.Size + info.Length, ev.Count + 1);
                    }
                    catch { }
                }
            }
            catch { }
        }
        var trashStats = trash.Stats();
        return new StorageStats(
            dir, totalBytes, totalFiles,
            folders.OrderByDescending(kv => kv.Value.Size).Take(12)
                .Select(kv => new StorageStatRow(kv.Key, kv.Value.Size, kv.Value.Count)).ToList(),
            exts.OrderByDescending(kv => kv.Value.Size).Take(12)
                .Select(kv => new StorageStatRow(kv.Key, kv.Value.Size, kv.Value.Count)).ToList(),
            trashStats.Count, trashStats.Size);
    }

    public static int CleanDuplicates(string root, IEnumerable<string> deletePaths, TrashService trash, List<string> errors)
    {
        int moved = 0;
        foreach (var raw in deletePaths ?? Enumerable.Empty<string>())
        {
            var path = (raw ?? "").Trim();
            if (path.Length == 0) continue;
            if (!IsUnderRoot(root, path))
            {
                errors.Add("拒绝删除下载目录之外的文件：" + path);
                continue;
            }
            if (!File.Exists(path))
            {
                errors.Add("文件不存在：" + path);
                continue;
            }
            if (trash.MoveToTrash(path, "重复文件")) moved++;
            else errors.Add("移入回收站失败：" + path);
        }
        return moved;
    }

    public static (string Content, int Count) BuildM3u(string dir)
    {
        var sb = new StringBuilder();
        sb.AppendLine("#EXTM3U");
        int count = 0;
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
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
                sb.Append("#EXTINF:-1,").AppendLine(Path.GetFileNameWithoutExtension(full));
                sb.AppendLine(full);
                count++;
            }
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
            if (line.Length == 0 || line.StartsWith('#')) continue;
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
