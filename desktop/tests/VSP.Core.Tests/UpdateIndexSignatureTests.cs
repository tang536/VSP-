using System.Text.Json;
using VSP.Core;
using Xunit;

namespace VSP.Core.Tests;

public class UpdateIndexSignatureTests
{
    private const string GiteeIndex = "https://gitee.com/tang-rongqiang/VSP/raw/main/desktop/dist/latest.json";
    private const string GithubIndex = "https://raw.githubusercontent.com/tang536/VSP-/main/desktop/dist/latest.json";

    private static string RepoRoot()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null)
        {
            if (File.Exists(Path.Combine(dir.FullName, "version.json"))
                && Directory.Exists(Path.Combine(dir.FullName, "desktop")))
                return dir.FullName;
            dir = dir.Parent;
        }
        throw new InvalidOperationException("cannot locate repository root");
    }

    private static JsonElement FixtureIndex(out string publicKey)
    {
        var path = Path.Combine(RepoRoot(), "tests", "fixtures", "signed_index.json");
        using var doc = JsonDocument.Parse(File.ReadAllText(path));
        publicKey = doc.RootElement.GetProperty("publicKeySpkiBase64").GetString()!;
        return doc.RootElement.GetProperty("index").Clone();
    }

    [Fact]
    public void FixtureVerifiesWithEmbeddedTestKey()
    {
        var index = FixtureIndex(out var publicKey);
        Assert.True(UpdateIndexSignature.Verify(index, publicKey));
        Assert.True(UpdateIndexSignature.HasSignature(index));
    }

    [Fact]
    public void FixtureDoesNotVerifyWithProductionPinnedKey()
    {
        var index = FixtureIndex(out _);
        Assert.False(UpdateIndexSignature.Verify(index));
    }

    [Fact]
    public void TamperedFieldsFailVerification()
    {
        var index = FixtureIndex(out var publicKey);
        var tamperedVersion = JsonDocument.Parse(JsonSerializer.Serialize(index, new JsonSerializerOptions
        {
            WriteIndented = false,
        })).RootElement.Clone();

        var nodes = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(tamperedVersion.GetRawText())!;
        var swapped = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(tamperedVersion.GetRawText())!;
        swapped["version"] = JsonDocument.Parse("\"9.9.9\"").RootElement.Clone();
        using var doc = JsonDocument.Parse(JsonSerializer.Serialize(swapped));
        Assert.False(UpdateIndexSignature.Verify(doc.RootElement, publicKey));

        using var tamperedDoc = JsonDocument.Parse(JsonSerializer.Serialize(nodes));
        Assert.True(UpdateIndexSignature.Verify(tamperedDoc.RootElement, publicKey));
    }

    [Fact]
    public void InvalidShapesFailVerification()
    {
        using var obj = JsonDocument.Parse("{}");
        Assert.False(UpdateIndexSignature.Verify(obj.RootElement));
        Assert.False(UpdateIndexSignature.HasSignature(obj.RootElement));
        using var badAlg = JsonDocument.Parse("{\"signature\":{\"alg\":\"RS256\",\"value\":\"AAAA\"}}");
        Assert.False(UpdateIndexSignature.Verify(badAlg.RootElement));
        using var badValue = JsonDocument.Parse("{\"signature\":{\"alg\":\"ES256\",\"value\":\"not-base64!\"}}");
        Assert.False(UpdateIndexSignature.Verify(badValue.RootElement));
    }

    [Fact]
    public void CheckedInDesktopIndexIsSignedWithPinnedKey()
    {
        var path = Path.Combine(RepoRoot(), "desktop", "dist", "latest.json");
        using var doc = JsonDocument.Parse(File.ReadAllText(path));
        Assert.True(UpdateIndexSignature.HasSignature(doc.RootElement));
        Assert.True(UpdateIndexSignature.Verify(doc.RootElement));
        Assert.Equal("desktop", doc.RootElement.GetProperty("platform").GetString());
    }

    [Fact]
    public void CanonicalJsonIsDeterministicForChineseAndEscapes()
    {
        using var doc = JsonDocument.Parse("{\"b\":1,\"a\":\"中文\\n\\\"q\\\"\\\\\",\"flag\":true,\"none\":null}");
        var canonical = UpdateIndexSignature.CanonicalJson(doc.RootElement);
        Assert.Equal("{\"a\":\"中文\\n\\\"q\\\"\\\\\",\"b\":1,\"flag\":true,\"none\":null}", canonical);
    }

    [Fact]
    public void ParseSignedRawIndexAcceptsValidAndRejectsTamperedOrUnsigned()
    {
        var path = Path.Combine(RepoRoot(), "desktop", "dist", "latest.json");
        var raw = File.ReadAllText(path);
        using var indexDoc = JsonDocument.Parse(raw);
        var version = indexDoc.RootElement.GetProperty("version").GetString()!;
        var msiName = $"Toolbox-Setup-v{version}.msi";
        var parsed = UpdateService.Parse(GiteeIndex, raw);
        Assert.NotNull(parsed);
        Assert.Equal(version, parsed!.Version);
        Assert.Contains(".msi", parsed.DownloadUrl, StringComparison.OrdinalIgnoreCase);
        Assert.NotNull(parsed.Sha256);

        var github = UpdateService.Parse(GithubIndex, raw);
        Assert.NotNull(github);

        var unsigned = raw.Replace("\"signature\"", "\"signature_disabled\"");
        Assert.Null(UpdateService.Parse(GiteeIndex, unsigned));

        var tampered = raw.Replace(msiName, "Toolbox-Setup-v9.9.9.msi");
        Assert.NotEqual(raw, tampered);
        Assert.Null(UpdateService.Parse(GithubIndex, tampered));
    }

    [Fact]
    public void ReleaseApiResponseStillWorksWithoutSignatureButRejectsApkOnly()
    {
        const string release = """
        {
          "tag_name": "desktop-v1.8.0",
          "name": "desktop",
          "body": "notes",
          "assets": [
            {"name": "Toolbox-Setup-v1.8.0.msi", "browser_download_url": "https://example.com/Toolbox-Setup-v1.8.0.msi", "digest": "sha256:ABCDEF"}
          ]
        }
        """;
        var parsed = UpdateService.Parse("https://api.github.com/repos/tang536/VSP-/releases/latest", release);
        Assert.NotNull(parsed);
        Assert.Equal("1.8.0", parsed!.Version);
        Assert.Equal("notes", parsed.Notes);
        Assert.Equal("https://example.com/Toolbox-Setup-v1.8.0.msi", parsed.DownloadUrl);

        const string apkRelease = """
        {
          "tag_name": "v1.8.4",
          "assets": [
            {"name": "VSP-Parse-v1.8.4.apk", "browser_download_url": "https://example.com/VSP-Parse-v1.8.4.apk"}
          ]
        }
        """;
        Assert.Null(UpdateService.Parse("https://api.github.com/repos/tang536/VSP-/releases/latest", apkRelease));
    }

    [Fact]
    public void SignedRawIndexWithWrongSignatureIsRejected()
    {
        var raw = File.ReadAllText(Path.Combine(RepoRoot(), "desktop", "dist", "latest.json"));
        using var doc = JsonDocument.Parse(raw);
        var map = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(raw)!;
        var sig = map["signature"];
        var sigObj = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(sig.GetRawText())!;
        sigObj["value"] = JsonDocument.Parse("\"AAAA\"").RootElement.Clone();
        map["signature"] = JsonDocument.Parse(JsonSerializer.Serialize(sigObj)).RootElement.Clone();
        var wrong = JsonSerializer.Serialize(map);
        Assert.Null(UpdateService.Parse(GiteeIndex, wrong));
    }
}

public class UrlExtractorAndSecretTests
{
    [Fact]
    public void ExtractsFirstUrlAndTrimsPunctuation()
    {
        Assert.Equal("https://example.com/a?b=1", UrlExtractor.FirstHttpUrl("看这个 https://example.com/a?b=1，谢谢"));
        Assert.Equal("", UrlExtractor.FirstHttpUrl("no link here"));
        Assert.Equal("http://a.test/x", UrlExtractor.FirstHttpUrl("(http://a.test/x)"));
    }

    [Fact]
    public void SecretProtectorRoundTripOnWindowsOrPlainFallback()
    {
        const string secret = "http://user:pass@proxy.example:8080";
        var protectedValue = SecretProtector.Protect(secret);
        if (OperatingSystem.IsWindows())
        {
            Assert.True(SecretProtector.IsProtected(protectedValue));
            Assert.DoesNotContain("pass", protectedValue);
            Assert.Equal(secret, SecretProtector.Unprotect(protectedValue));
        }
        else
        {
            Assert.Equal(secret, protectedValue);
        }
    }
}
