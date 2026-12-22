using System.Text.Json;
using Avalonia.Controls;
using Avalonia.Interactivity;
using VSP.Core;

namespace VSP.Desktop.Views;

public partial class AiSettingsWindow : Window
{
    private readonly PythonEngine? _engine;
    private readonly string _proxy;
    private readonly string _cookieFile;
    private bool _hasKey;

    public AiSettingsWindow() : this(null, "", "", "https://api.openai.com/v1", false, "", "gpt-4o-mini", "whisper-1") { }

    public AiSettingsWindow(PythonEngine? engine, string proxy, string cookieFile,
        string baseUrl, bool hasKey, string masked, string chatModel, string transcribeModel)
    {
        InitializeComponent();
        _engine = engine;
        _proxy = proxy ?? "";
        _cookieFile = cookieFile ?? "";
        _hasKey = hasKey;
        BaseUrlBox.Text = string.IsNullOrWhiteSpace(baseUrl) ? "https://api.openai.com/v1" : baseUrl;
        ChatModelBox.Text = string.IsNullOrWhiteSpace(chatModel) ? "gpt-4o-mini" : chatModel;
        TranscribeModelBox.Text = string.IsNullOrWhiteSpace(transcribeModel) ? "whisper-1" : transcribeModel;
        UpdateKeyState(hasKey, masked);
    }

    private void UpdateKeyState(bool hasKey, string masked)
    {
        _hasKey = hasKey;
        ApiKeyBox.PlaceholderText = hasKey ? $"已保存：{masked}（留空保持不变）" : "sk-...";
        KeyHintText.Text = hasKey ? $"当前 Key：{masked}" : "尚未保存 API Key";
        ClearKeyButton.IsVisible = hasKey;
    }

    private string BuildPayload(bool clearKey, bool includeKey = true)
    {
        var payload = new Dictionary<string, object?>
        {
            ["baseUrl"] = BaseUrlBox.Text?.Trim() ?? "",
            ["chatModel"] = ChatModelBox.Text?.Trim() ?? "",
            ["transcribeModel"] = TranscribeModelBox.Text?.Trim() ?? "",
        };
        if (clearKey) payload["clearApiKey"] = true;
        else if (includeKey && !string.IsNullOrWhiteSpace(ApiKeyBox.Text))
            payload["apiKey"] = ApiKeyBox.Text!.Trim();
        return JsonSerializer.Serialize(payload);
    }

    private async Task<(bool Ok, string Error)> SaveConfigAsync(bool clearKey)
    {
        if (_engine is null) return (false, "解析引擎不可用");
        try
        {
            var json = await _engine.SetAiConfigAsync(BuildPayload(clearKey));
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.TryGetProperty("error", out var err) && err.ValueKind == JsonValueKind.String &&
                !string.IsNullOrWhiteSpace(err.GetString()))
                return (false, err.GetString() ?? "保存失败");
            var hasKey = false;
            if (root.TryGetProperty("hasKey", out var hk))
                hasKey = hk.ValueKind == JsonValueKind.True ||
                    (hk.ValueKind == JsonValueKind.Number && hk.TryGetInt32(out var n) && n != 0);
            var masked = root.TryGetProperty("apiKeyMasked", out var mk) && mk.ValueKind == JsonValueKind.String
                ? mk.GetString() ?? "" : "";
            UpdateKeyState(hasKey, masked);
            ApiKeyBox.Text = "";
            return (true, "");
        }
        catch (Exception ex)
        {
            return (false, ex.Message);
        }
    }

    private void SetBusy(bool busy)
    {
        ClearKeyButton.IsEnabled = !busy;
        TestButton.IsEnabled = !busy;
    }

    private async void Save_Click(object? sender, RoutedEventArgs e)
    {
        SetBusy(true);
        try
        {
            var (ok, error) = await SaveConfigAsync(false);
            if (!ok)
            {
                StatusText.Text = "保存 AI 配置失败：" + error;
                return;
            }
            Close(true);
        }
        finally { SetBusy(false); }
    }

    private async void ClearKey_Click(object? sender, RoutedEventArgs e)
    {
        SetBusy(true);
        try
        {
            StatusText.Text = "正在清除 API Key…";
            var (ok, error) = await SaveConfigAsync(true);
            StatusText.Text = ok ? "已清除 AI API Key" : "清除 API Key 失败：" + error;
        }
        finally { SetBusy(false); }
    }

    private async void Test_Click(object? sender, RoutedEventArgs e)
    {
        if (_engine is null)
        {
            StatusText.Text = "解析引擎不可用";
            return;
        }
        SetBusy(true);
        try
        {
            StatusText.Text = "正在保存配置并测试连接…";
            var (ok, error) = await SaveConfigAsync(false);
            if (!ok)
            {
                StatusText.Text = "连接测试失败：" + error;
                return;
            }
            var json = await _engine.AiOperationAsync("{\"action\":\"test\"}", _proxy, _cookieFile);
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            var success = true;
            if (root.TryGetProperty("ok", out var okProp))
                success = okProp.ValueKind == JsonValueKind.True ||
                    (okProp.ValueKind == JsonValueKind.Number && okProp.TryGetInt32(out var n) && n != 0);
            if (!success)
            {
                var msg = root.TryGetProperty("error", out var err) && err.ValueKind == JsonValueKind.String
                    ? err.GetString() ?? "AI 连接测试失败" : "AI 连接测试失败";
                StatusText.Text = "连接测试失败：" + msg;
                return;
            }
            var model = root.TryGetProperty("chatModel", out var m) && m.ValueKind == JsonValueKind.String
                ? m.GetString() ?? "" : "";
            var reply = root.TryGetProperty("reply", out var r) && r.ValueKind == JsonValueKind.String
                ? r.GetString() ?? "" : "";
            if (reply.Length > 30) reply = reply[..30] + "…";
            StatusText.Text = $"AI 连接正常：{model}{(reply.Length > 0 ? $"（{reply}）" : "")}";
        }
        catch (Exception ex)
        {
            StatusText.Text = "连接测试失败：" + ex.Message;
        }
        finally { SetBusy(false); }
    }

    private void Cancel_Click(object? sender, RoutedEventArgs e) => Close(false);
}
