using System.Text.Json;

namespace VSP.Core;

/// <summary>一条“最近播放”记录。Key 通常是本地文件的完整路径。</summary>
public sealed class PlaybackEntry
{
    public string Key { get; set; } = "";
    public string Title { get; set; } = "";
    public bool IsAudio { get; set; }
    public double PositionSeconds { get; set; }
    public double DurationSeconds { get; set; }
    public DateTime LastPlayed { get; set; }
}

/// <summary>
/// 播放进度 + 最近播放的轻量持久化，放在 %APPDATA%\VSP解析\playback.json。
/// 播放器每 5 秒落一次盘，避免频繁写文件；退出时再补一次。
/// </summary>
public sealed class PlaybackStore
{
    private sealed class PlaybackDto
    {
        public Dictionary<string, long> Positions { get; set; } = [];
        public List<PlaybackEntry> Recent { get; set; } = [];
    }

    private readonly object _gate = new();
    private readonly string _dir;
    private readonly string _file;
    private PlaybackDto _data;

    public PlaybackStore()
    {
        _dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "VSP解析");
        _file = Path.Combine(_dir, "playback.json");
        _data = Load();
    }

    public IReadOnlyList<PlaybackEntry> Recent
    {
        get
        {
            lock (_gate)
            {
                // 文件被移动/删除后不再出现在最近播放里。
                return _data.Recent
                    .Where(r => !string.IsNullOrEmpty(r.Key))
                    .OrderByDescending(r => r.LastPlayed)
                    .Take(12)
                    .ToList();
            }
        }
    }

    public long GetPosition(string key)
    {
        if (string.IsNullOrWhiteSpace(key)) return 0;
        lock (_gate)
            return _data.Positions.TryGetValue(key, out var ms) ? Math.Max(0, ms) : 0;
    }

    public void SavePosition(string key, long positionMs, long durationMs)
    {
        if (string.IsNullOrWhiteSpace(key)) return;
        // 开头几秒和结尾几秒不记，避免下次一打开就快进到片尾。
        var usable = durationMs > 0 && positionMs > 5000 && positionMs < durationMs - 5000;
        lock (_gate)
        {
            if (usable)
            {
                _data.Positions[key] = positionMs;
                var entry = _data.Recent.FirstOrDefault(r => r.Key == key);
                if (entry is not null)
                {
                    entry.PositionSeconds = positionMs / 1000.0;
                    entry.DurationSeconds = durationMs / 1000.0;
                }
            }
            else
            {
                _data.Positions.Remove(key);
                var entry = _data.Recent.FirstOrDefault(r => r.Key == key);
                if (entry is not null)
                {
                    entry.PositionSeconds = 0;
                    entry.DurationSeconds = durationMs > 0 ? durationMs / 1000.0 : entry.DurationSeconds;
                }
            }
            SaveLocked();
        }
    }

    public void ClearPosition(string key)
    {
        if (string.IsNullOrWhiteSpace(key)) return;
        lock (_gate)
        {
            _data.Positions.Remove(key);
            var entry = _data.Recent.FirstOrDefault(r => r.Key == key);
            if (entry is not null) entry.PositionSeconds = 0;
            SaveLocked();
        }
    }

    public void AddRecent(string key, string title, bool isAudio)
    {
        if (string.IsNullOrWhiteSpace(key)) return;
        lock (_gate)
        {
            _data.Recent.RemoveAll(r => r.Key == key);
            _data.Recent.Insert(0, new PlaybackEntry
            {
                Key = key,
                Title = string.IsNullOrWhiteSpace(title) ? Path.GetFileName(key) : title,
                IsAudio = isAudio,
                PositionSeconds = _data.Positions.TryGetValue(key, out var ms) ? ms / 1000.0 : 0,
                LastPlayed = DateTime.Now,
            });
            if (_data.Recent.Count > 12) _data.Recent.RemoveRange(12, _data.Recent.Count - 12);
            SaveLocked();
        }
    }

    /// <summary>文件重命名后同步播放进度和最近播放记录，避免“看过但忘了”的条目消失。</summary>
    public void RenameKey(string oldKey, string newKey)
    {
        if (string.IsNullOrWhiteSpace(oldKey) || string.IsNullOrWhiteSpace(newKey)) return;
        lock (_gate)
        {
            if (_data.Positions.Remove(oldKey, out var ms)) _data.Positions[newKey] = ms;
            foreach (var entry in _data.Recent.Where(r => r.Key == oldKey))
            {
                entry.Key = newKey;
                entry.Title = Path.GetFileName(newKey);
            }
            SaveLocked();
        }
    }

    public void RemoveKey(string key)
    {
        if (string.IsNullOrWhiteSpace(key)) return;
        lock (_gate)
        {
            _data.Positions.Remove(key);
            _data.Recent.RemoveAll(r => r.Key == key);
            SaveLocked();
        }
    }

    private PlaybackDto Load()
    {
        try
        {
            if (File.Exists(_file))
            {
                var data = JsonSerializer.Deserialize<PlaybackDto>(File.ReadAllText(_file));
                if (data is not null)
                {
                    data.Positions ??= [];
                    data.Recent ??= [];
                    return data;
                }
            }
        }
        catch { }
        return new PlaybackDto();
    }

    private void SaveLocked()
    {
        try
        {
            Directory.CreateDirectory(_dir);
            File.WriteAllText(_file, JsonSerializer.Serialize(_data, new JsonSerializerOptions { WriteIndented = true }));
        }
        catch { }
    }
}
