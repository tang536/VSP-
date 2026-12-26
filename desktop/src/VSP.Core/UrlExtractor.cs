using System.Text.RegularExpressions;

namespace VSP.Core;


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
