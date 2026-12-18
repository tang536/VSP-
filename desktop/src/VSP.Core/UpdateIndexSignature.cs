using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace VSP.Core;

/// <summary>
/// 桌面更新索引（desktop/dist/latest.json）的 ECDSA P-256 验签。
/// 签名由发布工作流用仓库 Secret 中的私钥生成，客户端内置公钥校验；
/// 老版本客户端会忽略多出来的 signature 字段，保持向后兼容。
/// </summary>
public static class UpdateIndexSignature
{
    /// <summary>与 .github/scripts/index_signature.py 对应的规范化 JSON 前缀。</summary>
    public const string PayloadPrefix = "vsp-update-index-v1\n";
    public const string Algorithm = "ES256";

    // 仅公钥；对应私钥只保存在发布环境 Secret / 本机忽略文件里，不随仓库分发。
    public const string PinnedPublicKeySpkiBase64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEdcmIlvE+K9lLOhcCO8UD9jGflFhP2eV8CJl4KxNmZgyFMQ03ksRWxmk7CGs35RVFtfBHJpxTzvBZhY7d2eCsZQ==";

    public static bool HasSignature(JsonElement root) =>
        root.ValueKind == JsonValueKind.Object && root.TryGetProperty("signature", out _);

    /// <summary>校验索引签名；publicKeySpkiBase64 为空时使用内置公钥。</summary>
    public static bool Verify(JsonElement root, string? publicKeySpkiBase64 = null)
    {
        try
        {
            if (root.ValueKind != JsonValueKind.Object) return false;
            if (!root.TryGetProperty("signature", out var signature)
                || signature.ValueKind != JsonValueKind.Object)
                return false;
            var alg = signature.TryGetProperty("alg", out var algEl) && algEl.ValueKind == JsonValueKind.String
                ? algEl.GetString() : null;
            if (!string.Equals(alg, Algorithm, StringComparison.Ordinal)) return false;
            var value = signature.TryGetProperty("value", out var valEl) && valEl.ValueKind == JsonValueKind.String
                ? valEl.GetString() : null;
            if (string.IsNullOrWhiteSpace(value)) return false;

            var der = Convert.FromBase64String(value);
            var payload = BuildPayload(root);
            using var ecdsa = ECDsa.Create();
            ecdsa.ImportSubjectPublicKeyInfo(
                Convert.FromBase64String(publicKeySpkiBase64 ?? PinnedPublicKeySpkiBase64), out _);
            return ecdsa.VerifyData(payload, der, HashAlgorithmName.SHA256,
                DSASignatureFormat.Rfc3279DerSequence);
        }
        catch
        {
            return false;
        }
    }

    public static byte[] BuildPayload(JsonElement root)
    {
        var canonical = CanonicalJson(root, skipTopLevelSignature: true);
        var prefix = Encoding.UTF8.GetBytes(PayloadPrefix);
        var body = Encoding.UTF8.GetBytes(canonical);
        var payload = new byte[prefix.Length + body.Length];
        Buffer.BlockCopy(prefix, 0, payload, 0, prefix.Length);
        Buffer.BlockCopy(body, 0, payload, prefix.Length, body.Length);
        return payload;
    }

    /// <summary>
    /// 与 index_signature.py 的 canonical_json 逐字节一致的紧凑 JSON 序列化：
    /// 对象键按序数排序、无多余空白、中文等非 ASCII 字符保持原样、控制字符用 \u00xx。
    /// </summary>
    public static string CanonicalJson(JsonElement root, bool skipTopLevelSignature = false)
    {
        var sb = new StringBuilder();
        WriteValue(sb, root, skipTopLevelSignature);
        return sb.ToString();
    }

    private static void WriteValue(StringBuilder sb, JsonElement element, bool skipTopLevelSignature)
    {
        switch (element.ValueKind)
        {
            case JsonValueKind.Null:
                sb.Append("null");
                break;
            case JsonValueKind.True:
                sb.Append("true");
                break;
            case JsonValueKind.False:
                sb.Append("false");
                break;
            case JsonValueKind.Number:
                sb.Append(element.GetRawText());
                break;
            case JsonValueKind.String:
                WriteString(sb, element.GetString() ?? "");
                break;
            case JsonValueKind.Array:
                sb.Append('[');
                var firstItem = true;
                foreach (var item in element.EnumerateArray())
                {
                    if (!firstItem) sb.Append(',');
                    firstItem = false;
                    WriteValue(sb, item, false);
                }
                sb.Append(']');
                break;
            case JsonValueKind.Object:
                sb.Append('{');
                var props = new List<JsonProperty>();
                foreach (var prop in element.EnumerateObject())
                {
                    if (skipTopLevelSignature && prop.NameEquals("signature")) continue;
                    props.Add(prop);
                }
                props.Sort((a, b) => string.CompareOrdinal(a.Name, b.Name));
                var firstProp = true;
                foreach (var prop in props)
                {
                    if (!firstProp) sb.Append(',');
                    firstProp = false;
                    WriteString(sb, prop.Name);
                    sb.Append(':');
                    WriteValue(sb, prop.Value, false);
                }
                sb.Append('}');
                break;
            default:
                throw new InvalidOperationException($"unsupported JSON kind: {element.ValueKind}");
        }
    }

    private static void WriteString(StringBuilder sb, string text)
    {
        sb.Append('"');
        foreach (var ch in text)
        {
            switch (ch)
            {
                case '"': sb.Append("\\\""); break;
                case '\\': sb.Append("\\\\"); break;
                case '\b': sb.Append("\\b"); break;
                case '\f': sb.Append("\\f"); break;
                case '\n': sb.Append("\\n"); break;
                case '\r': sb.Append("\\r"); break;
                case '\t': sb.Append("\\t"); break;
                default:
                    if (ch < 0x20) sb.Append("\\u").Append(((int)ch).ToString("x4"));
                    else sb.Append(ch);
                    break;
            }
        }
        sb.Append('"');
    }
}
