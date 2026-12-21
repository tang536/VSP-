using System.Globalization;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;

namespace VSP.Desktop.Views;

/// <summary>合集 / 主页条目（带时长、来源与直播回放标记）。</summary>
public sealed record PlaylistRowData(string Url, string Title, int Duration = 0, string Source = "", bool LiveReplay = false);

/// <summary>合集 / 主页元信息。</summary>
public sealed record PlaylistChannelData(string Title, string Uploader, string Avatar, int Total, string Source, bool HasMore, string NextCursor);

/// <summary>一页合集条目与续页游标。</summary>
public sealed record PlaylistPageData(List<PlaylistRowData> Items, PlaylistChannelData? Channel, bool HasMore, string NextCursor);

public delegate Task<PlaylistPageData?> PlaylistPageLoader(int offset, string cursor);

/// <summary>合集 / 频道条目选择：支持搜索、排序、全选 / 反选与加载更多。</summary>
public sealed class PlaylistWindow : Window
{
    private sealed class RowModel
    {
        public PlaylistRowData Data { get; init; } = new("", "");
        public bool Checked { get; set; } = true;
    }

    private readonly List<RowModel> _rows = new();
    private readonly StackPanel _listPanel = new() { Spacing = 2 };
    private readonly TextBox _search = new() { Watermark = "搜索标题、站点或链接", Width = 240 };
    private readonly ComboBox _sort = new()
    {
        Width = 140,
        ItemsSource = new[] { "默认顺序", "按标题", "时长从长到短", "时长从短到长" },
        SelectedIndex = 0,
    };
    private readonly TextBlock _countText = new();
    private readonly TextBlock _channelText = new();
    private readonly Button _okButton = new();
    private readonly Button _loadMore = new() { Content = "加载更多" };
    private readonly bool _playMode;
    private readonly PlaylistPageLoader? _loader;
    private PlaylistChannelData? _channel;
    private bool _hasMore;
    private string _cursor = "";
    private bool _loadingMore;
    private List<RowModel> _visibleRows = new();

    public PlaylistWindow(
        IReadOnlyList<PlaylistRowData> items,
        bool playMode = false,
        PlaylistChannelData? channel = null,
        bool hasMore = false,
        string nextCursor = "",
        PlaylistPageLoader? loader = null)
    {
        _playMode = playMode;
        _channel = channel;
        _hasMore = hasMore;
        _cursor = nextCursor ?? "";
        _loader = loader;
        Title = playMode ? "选择要播放的合集条目" : "选择合集条目";
        Width = 620;
        Height = 680;
        MinWidth = 480;
        MinHeight = 440;
        CanResize = true;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = Application.Current?.FindResource("AppBackground") as IBrush;

        var root = new Grid
        {
            RowDefinitions = new RowDefinitions("Auto,*,Auto"),
            Margin = new Thickness(24, 20, 24, 18),
        };

        var top = new StackPanel { Spacing = 8 };

        // 主页 / 频道信息
        _channelText.FontSize = 12.5;
        _channelText.Opacity = 0.75;
        _channelText.TextWrapping = TextWrapping.Wrap;
        top.Children.Add(_channelText);
        UpdateChannelText();

        var header = new Grid { ColumnDefinitions = new ColumnDefinitions("*,Auto") };
        header.Children.Add(new TextBlock
        {
            Text = playMode ? "选择要播放的合集条目" : "选择合集条目",
            FontSize = 17,
            FontWeight = FontWeight.SemiBold,
            VerticalAlignment = VerticalAlignment.Center,
        });
        var selectButtons = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 6,
        };
        var selectAll = new Button { Content = "全选" };
        selectAll.Classes.Add("ghost");
        selectAll.Classes.Add("small");
        selectAll.Click += (_, _) => SetAll(true);
        var selectNone = new Button { Content = "全不选" };
        selectNone.Classes.Add("ghost");
        selectNone.Classes.Add("small");
        selectNone.Click += (_, _) => SetAll(false);
        var invert = new Button { Content = "反选" };
        invert.Classes.Add("ghost");
        invert.Classes.Add("small");
        invert.Click += (_, _) => InvertVisible();
        selectButtons.Children.Add(selectAll);
        selectButtons.Children.Add(selectNone);
        selectButtons.Children.Add(invert);
        Grid.SetColumn(selectButtons, 1);
        header.Children.Add(selectButtons);
        top.Children.Add(header);

        var searchRow = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 8,
        };
        _search.TextChanged += (_, _) => RenderRows();
        _sort.SelectionChanged += (_, _) => RenderRows();
        searchRow.Children.Add(_search);
        searchRow.Children.Add(_sort);
        _loadMore.Classes.Add("ghost");
        _loadMore.Classes.Add("small");
        _loadMore.Click += async (_, _) => await LoadMoreAsync();
        _loadMore.IsVisible = _hasMore && _loader is not null;
        _loadMore.IsEnabled = _hasMore && _loader is not null;
        searchRow.Children.Add(_loadMore);
        top.Children.Add(searchRow);

        root.Children.Add(top);

        foreach (var item in items) AddRow(item);

        var scroll = new ScrollViewer
        {
            Content = _listPanel,
            Margin = new Thickness(0, 12, 0, 0),
            VerticalScrollBarVisibility = Avalonia.Controls.Primitives.ScrollBarVisibility.Auto,
        };
        Grid.SetRow(scroll, 1);
        root.Children.Add(scroll);

        var footer = new Grid
        {
            ColumnDefinitions = new ColumnDefinitions("*,Auto"),
            Margin = new Thickness(0, 14, 0, 0),
        };
        _countText.VerticalAlignment = VerticalAlignment.Center;
        _countText.Opacity = 0.7;
        _countText.FontSize = 12.5;
        footer.Children.Add(_countText);

        var buttons = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 8,
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        var cancel = new Button { Content = "取消", MinWidth = 88 };
        cancel.Classes.Add("ghost");
        cancel.Click += (_, _) => Close(null);
        _okButton.Content = _playMode ? "播放所选" : "加入所选";
        _okButton.MinWidth = 110;
        _okButton.Classes.Add("primary");
        _okButton.Click += (_, _) =>
        {
            var picked = _rows
                .Where(r => r.Checked)
                .Select(r => (r.Data.Url, r.Data.Title))
                .ToList();
            if (picked.Count > 0) Close(picked);
        };
        buttons.Children.Add(cancel);
        buttons.Children.Add(_okButton);
        Grid.SetColumn(buttons, 1);
        footer.Children.Add(buttons);
        Grid.SetRow(footer, 2);
        root.Children.Add(footer);

        Content = root;
        RenderRows();
    }

    private void AddRow(PlaylistRowData data)
    {
        if (string.IsNullOrWhiteSpace(data.Url)) return;
        if (_rows.Any(r => string.Equals(r.Data.Url, data.Url, StringComparison.OrdinalIgnoreCase))) return;
        _rows.Add(new RowModel { Data = data, Checked = true });
    }

    private void AddItems(IReadOnlyList<PlaylistRowData> items)
    {
        foreach (var item in items) AddRow(item);
    }

    private void UpdateChannelText()
    {
        if (_channel is null)
        {
            _channelText.IsVisible = false;
            return;
        }
        var name = !string.IsNullOrWhiteSpace(_channel.Title) ? _channel.Title : _channel.Uploader;
        if (string.IsNullOrWhiteSpace(name) && _channel.Total <= 0)
        {
            _channelText.IsVisible = false;
            return;
        }
        var parts = new List<string>();
        if (!string.IsNullOrWhiteSpace(_channel.Uploader) && _channel.Uploader != name) parts.Add(_channel.Uploader);
        if (_channel.Total > 0) parts.Add($"共 {_channel.Total} 条");
        if (!string.IsNullOrWhiteSpace(_channel.Source)) parts.Add(_channel.Source);
        _channelText.Text = (string.IsNullOrWhiteSpace(name) ? "主页" : "主页：" + name)
            + (parts.Count > 0 ? " · " + string.Join(" · ", parts) : "");
        _channelText.IsVisible = true;
    }

    private void RenderRows()
    {
        var query = (_search.Text ?? "").Trim();
        IEnumerable<RowModel> rows = _rows;
        if (query.Length > 0)
        {
            rows = rows.Where(r =>
                (r.Data.Title + " " + r.Data.Url + " " + r.Data.Source)
                    .Contains(query, StringComparison.OrdinalIgnoreCase));
        }
        var sortIndex = _sort.SelectedIndex;
        if (sortIndex == 1) rows = rows.OrderBy(r => string.IsNullOrWhiteSpace(r.Data.Title) ? r.Data.Url : r.Data.Title, StringComparer.CurrentCultureIgnoreCase);
        else if (sortIndex == 2) rows = rows.OrderByDescending(r => r.Data.Duration);
        else if (sortIndex == 3) rows = rows.OrderBy(r => r.Data.Duration);
        _visibleRows = rows.ToList();

        _listPanel.Children.Clear();
        if (_visibleRows.Count == 0)
        {
            _listPanel.Children.Add(new TextBlock
            {
                Text = _rows.Count == 0 ? "没有可选择的条目" : "没有符合筛选条件的条目",
                Opacity = 0.6,
                Margin = new Thickness(4, 10),
            });
        }
        else
        {
            var index = 1;
            foreach (var row in _visibleRows)
            {
                var suffix = new List<string>();
                if (row.Data.Duration > 0) suffix.Add(FormatDuration(row.Data.Duration));
                if (!string.IsNullOrWhiteSpace(row.Data.Source)) suffix.Add(row.Data.Source);
                if (row.Data.LiveReplay) suffix.Add("直播回放");
                var title = string.IsNullOrWhiteSpace(row.Data.Title) ? row.Data.Url : row.Data.Title;
                var text = $"{index++}. {title}" + (suffix.Count > 0 ? "  ·  " + string.Join(" · ", suffix) : "");
                var box = new CheckBox
                {
                    IsChecked = row.Checked,
                    Margin = new Thickness(0, 2),
                    Content = new TextBlock
                    {
                        Text = text,
                        TextTrimming = TextTrimming.CharacterEllipsis,
                        MaxWidth = 520,
                    },
                };
                var captured = row;
                box.IsCheckedChanged += (_, _) =>
                {
                    var value = box.IsChecked == true;
                    if (captured.Checked == value) return;
                    captured.Checked = value;
                    UpdateCount();
                };
                _listPanel.Children.Add(box);
            }
        }
        UpdateCount();
    }

    private void SetAll(bool value)
    {
        foreach (var row in _visibleRows) row.Checked = value;
        RenderRows();
    }

    private void InvertVisible()
    {
        foreach (var row in _visibleRows) row.Checked = !row.Checked;
        RenderRows();
    }

    private async Task LoadMoreAsync()
    {
        if (_loader is null || _loadingMore || !_hasMore) return;
        _loadingMore = true;
        _loadMore.IsEnabled = false;
        _loadMore.Content = "加载中…";
        var before = _rows.Count;
        try
        {
            var page = await _loader(_rows.Count, _cursor);
            if (page is not null)
            {
                AddItems(page.Items);
                if (page.Channel is not null)
                {
                    _channel = page.Channel;
                    UpdateChannelText();
                }
                _cursor = page.NextCursor ?? "";
                _hasMore = page.HasMore && _rows.Count > before;
                if (_rows.Count > before) RenderRows();
            }
        }
        catch (Exception ex)
        {
            _countText.Text = "加载更多失败：" + ex.Message;
        }
        finally
        {
            _loadingMore = false;
            _loadMore.Content = "加载更多";
            _loadMore.IsEnabled = _hasMore && _loader is not null;
            _loadMore.IsVisible = _hasMore && _loader is not null;
            UpdateCount();
        }
    }

    private static string FormatDuration(int seconds)
    {
        if (seconds <= 0) return "";
        var ts = TimeSpan.FromSeconds(seconds);
        return ts.TotalHours >= 1
            ? string.Format(CultureInfo.InvariantCulture, "{0}:{1:00}:{2:00}", (int)ts.TotalHours, ts.Minutes, ts.Seconds)
            : string.Format(CultureInfo.InvariantCulture, "{0}:{1:00}", ts.Minutes, ts.Seconds);
    }

    private void UpdateCount()
    {
        var selected = _rows.Count(r => r.Checked);
        var filterActive = _visibleRows.Count != _rows.Count;
        _countText.Text = $"已选择 {selected} / {_rows.Count} 个"
            + (filterActive ? $" · 当前显示 {_visibleRows.Count}" : "");
        _okButton.Content = $"{(_playMode ? "播放所选" : "加入所选")} ({selected})";
        _okButton.IsEnabled = selected > 0;
    }
}
