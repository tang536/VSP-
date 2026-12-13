using System.Text;

namespace VSP.Core;

/// <summary>把解析历史导出成 Excel 可直接打开的 CSV（不含 BOM，写入端决定编码）。</summary>
public static class HistoryExport
{
    public static string ToCsv(IEnumerable<HistoryEntry> entries)
    {
        var sb = new StringBuilder();
        sb.AppendLine("标题,链接,作者,站点,解析时间,收藏");
        foreach (var entry in entries)
        {
            var fields = new[]
            {
                entry.Title, entry.Url, entry.Uploader, entry.Source,
                entry.Time.ToString("yyyy-MM-dd HH:mm:ss"), entry.Favorite ? "是" : "否",
            };
            sb.AppendLine(string.Join(',', fields.Select(Field)));
        }
        return sb.ToString();
    }

    private static string Field(string? value)
    {
        value ??= "";
        return value.Contains(',') || value.Contains('"') || value.Contains('\n') || value.Contains('\r')
            ? "\"" + value.Replace("\"", "\"\"") + "\"" : value;
    }
}
