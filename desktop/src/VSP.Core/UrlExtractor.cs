using System.Text.RegularExpressions;

namespace VSP.Core;

/// <summary>从分享文案 / 剪贴板文本中提取第一条 http(s) 链接，去掉末尾中英文标点。</summary>
public static class UrlExtractor
{
    private static readonly Regex HttpUrl = new(
        @"https?://[^\s<>""'，。；！？、）】》”’]+", RegexOptions.IgnoreCase | RegexOptions.Compiled);

    public static string FirstHttpUrl(string? text)
    {
        if (string.IsNullOrEmpty(text)) return "";
        var match = HttpUrl.Match(text);
        if (!match.Success) return "";
        return match.Value.TrimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}',
            '，', '。', '！', '？', '；', '：', '、', '）', '】', '》', '”', '’');
    }
}
