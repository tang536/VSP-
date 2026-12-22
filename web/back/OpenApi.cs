using System;
using System.Collections.Generic;

static class OpenApiDocs
{
    private static object Op(string summary, string method = "200", string description = "OK", string tag = "通用")
        => new
        {
            tags = new[] { tag },
            summary,
            responses = new Dictionary<string, object>
            {
                [method] = new { description },
                ["400"] = new { description = "请求参数错误" },
                ["401"] = new { description = "需要访问令牌" },
            },
        };

    private static object OkOp(string summary, string method = "200", string description = "OK", string tag = "通用")
    {
        var op = new Dictionary<string, object>
        {
            ["tags"] = new[] { tag },
            ["summary"] = summary,
            ["responses"] = new Dictionary<string, object>
            {
                [method] = new { description },
            },
        };
        return op;
    }

    private static object PathItem(params (string Method, object Op)[] ops)
    {
        var item = new Dictionary<string, object>();
        foreach (var (method, op) in ops) item[method] = op;
        return item;
    }

    public static object Build(string version)
    {
        var paths = new Dictionary<string, object>
        {
            ["/api/config"] = PathItem(
                ("get", OkOp("读取配置", tag: "配置")),
                ("post", Op("更新配置（代理 / 并发 / 同步开关 / 命名模板 / 解析缓存 / 字幕样式 / 队列模式 / 后处理等）", tag: "配置"))),
            ["/api/config/export"] = PathItem(
                ("get", OptOk("导出配置备份（与同步快照同格式，不含 Cookie / 代理 / 令牌等本机私有项）", "配置"))),
            ["/api/config/import"] = PathItem(
                ("post", Op("导入配置备份（按合并处理，不覆盖较新本机设置，保留本机下载路径与任务运行态）", tag: "配置"))),
            ["/api/ai/config"] = PathItem(
                ("get", OkOp("读取 AI 配置（API Key 仅返回脱敏值）", tag: "AI")),
                ("post", Op("保存 AI 配置（服务地址 / API Key / 对话模型 / 转写模型）", tag: "AI"))),
            ["/api/ai/operation"] = PathItem(
                ("post", Op("AI 操作（action: transcribe 转写字幕 / translate 翻译字幕 / summarize 摘要 / test 连接测试）", tag: "AI"))),
            ["/api/open-folder"] = PathItem(
                ("get", OptOk("打开系统默认下载目录"))),
            ["/api/parse"] = PathItem(
                ("post", Op("解析链接（返回标题、格式、音轨、章节与字幕列表）", tag: "解析"))),
            ["/api/playlist"] = PathItem(
                ("post", Op("读取合集 / 频道（支持 offset / cursor 分页与主页信息、条目时长，返回 hasMore / nextCursor）", tag: "解析"))),
            ["/api/playlist/download"] = PathItem(
                ("post", Op("合集条目批量入队下载", tag: "解析"))),
            ["/api/danmaku"] = PathItem(
                ("post", Op("读取 B 站视频实时弹幕（返回按时间排序的弹幕事件，不落盘）", tag: "解析"))),
            ["/api/subtitles"] = PathItem(
                ("post", Op("读取在线字幕语言列表", tag: "字幕"))),
            ["/api/subtitles/download"] = PathItem(
                ("post", Op("下载在线字幕到保存目录", tag: "字幕"))),
            ["/api/preview-info"] = PathItem(
                ("post", Op("解析预览直链、可选独立音轨、章节与多音轨列表（支持 hintUrl 快路径、fallback 重解析与 audioFormatId 选轨）", tag: "解析"))),
            ["/api/subtitle-body"] = PathItem(
                ("post", Op("读取在线字幕正文（临时目录下载，不写用户下载目录）", tag: "字幕"))),
            ["/api/history"] = PathItem(
                ("get", OkOp("解析历史", tag: "历史"))),
            ["/api/history/favorite"] = PathItem(
                ("post", Op("切换历史收藏", tag: "历史"))),
            ["/api/history/remove"] = PathItem(
                ("post", Op("删除单条历史", tag: "历史"))),
            ["/api/history/clear"] = PathItem(
                ("post", OkOp("清空解析历史", tag: "历史"))),
            ["/api/history/clear-unfavorited"] = PathItem(
                ("post", OkOp("清空未收藏历史", tag: "历史"))),
            ["/api/history/export"] = PathItem(
                ("get", OptOk("导出历史 CSV", tag: "历史"))),
            ["/api/sync/status"] = PathItem(
                ("get", OkOp("跨设备同步状态", tag: "同步"))),
            ["/api/sync/discover"] = PathItem(
                ("post", Op("发现附近可同步设备", tag: "同步"))),
            ["/api/sync/pair"] = PathItem(
                ("post", Op("配对同步设备", tag: "同步"))),
            ["/api/sync/run"] = PathItem(
                ("post", Op("与已配对设备同步", tag: "同步"))),
            ["/api/sync/unpair"] = PathItem(
                ("post", OkOp("解除同步配对", tag: "同步"))),
            ["/api/cookies"] = PathItem(
                ("get", OkOp("Cookie 统计（不返回 Cookie 值）", tag: "Cookie")),
                ("post", Op("导入 Cookie 文本", tag: "Cookie")),
                ("delete", OkOp("清空 Cookie", tag: "Cookie"))),
            ["/api/subscriptions"] = PathItem(
                ("get", OkOp("订阅列表", tag: "订阅与定时")),
                ("post", Op("新增 / 更新订阅（支持关键词过滤、时长过滤、仅未下载、发布时间限制等）", tag: "订阅与定时"))),
            ["/api/subscriptions/{id}"] = PathItem(
                ("delete", OkOp("删除订阅", tag: "订阅与定时"))),
            ["/api/subscriptions/run"] = PathItem(
                ("post", OkOp("立即检查订阅", tag: "订阅与定时"))),
            ["/api/schedules"] = PathItem(
                ("get", OkOp("定时任务列表", tag: "订阅与定时")),
                ("post", Op("新增定时下载（runAt 或 cron + timezone）", tag: "订阅与定时"))),
            ["/api/schedules/{id}"] = PathItem(
                ("delete", OkOp("删除定时任务", tag: "订阅与定时"))),
            ["/api/schedules/run"] = PathItem(
                ("post", OkOp("执行到期定时任务（含停机后补跑）", tag: "订阅与定时"))),
            ["/api/notifications"] = PathItem(
                ("get", OkOp("通知与 RSS 配置", tag: "通知")),
                ("post", Op("更新通知 / RSS 配置", tag: "通知"))),
            ["/api/notifications/test"] = PathItem(
                ("post", Op("发送测试通知", tag: "通知"))),
            ["/api/api-tokens"] = PathItem(
                ("get", OkOp("API 令牌列表（不返回明文）", tag: "令牌")),
                ("post", Op("创建 API 令牌（read / write）", tag: "令牌"))),
            ["/api/api-tokens/{id}"] = PathItem(
                ("delete", OkOp("删除 API 令牌", tag: "令牌"))),
            ["/api/openapi.json"] = PathItem(
                ("get", OkOp("本 OpenAPI 文档", tag: "通用"))),
            ["/feed/{token}.xml"] = PathItem(
                ("get", OptOk("RSS 订阅输出", tag: "通知"))),
            ["/api/quick-download"] = PathItem(
                ("post", Op("一键入队下载（自动展开合集）", tag: "下载队列"))),
            ["/api/download"] = PathItem(
                ("post", Op("新建下载任务（支持优先级、限速、任意片段裁剪 startSec/endSec 与按章节拆分 splitChapters/chapters）", tag: "下载队列"))),
            ["/api/tasks"] = PathItem(
                ("get", OkOp("下载队列快照", tag: "下载队列"))),
            ["/api/tasks/{id}"] = PathItem(
                ("get", OptOk("获取单个下载任务", tag: "下载队列")),
                ("delete", OptOk("删除任务（已完成文件 / 拆分目录移入回收站）", tag: "下载队列"))),
            ["/api/pause"] = PathItem(
                ("post", Op("暂停下载任务（taskId 查询参数）", tag: "下载队列"))),
            ["/api/resume"] = PathItem(
                ("post", Op("继续下载任务（taskId 查询参数）", tag: "下载队列"))),
            ["/api/retry"] = PathItem(
                ("post", Op("重试下载任务（taskId 查询参数）", tag: "下载队列"))),
            ["/api/move"] = PathItem(
                ("post", Op("调整队列顺序（taskId、delta 查询参数）", tag: "下载队列"))),
            ["/api/cancel"] = PathItem(
                ("post", Op("取消下载任务（taskId 查询参数）", tag: "下载队列"))),
            ["/api/tasks/priority"] = PathItem(
                ("post", Op("设置任务优先级（-1 / 0 / 1）", tag: "下载队列"))),
            ["/api/tasks/retry-failed"] = PathItem(
                ("post", Op("重试全部失败任务", tag: "下载队列"))),
            ["/api/tasks/clear-finished"] = PathItem(
                ("post", OkOp("清理已完成 / 失败任务记录", tag: "下载队列"))),
            ["/api/download-stream"] = PathItem(
                ("get", OptOk("浏览器原生下载 / 预览流（preview=1 时内联并按扩展名返回 MIME）", "下载队列"))),
            ["/api/proxy"] = PathItem(
                ("get", OptOk("流式代理（解决防盗链 / CORS，支持 Range）", "下载队列"))),
            ["/api/events"] = PathItem(
                ("get", new
                {
                    tags = new[] { "事件流" },
                    summary = "SSE 实时事件流（tasks / subscriptions 事件，含初始快照与心跳）",
                    responses = new Dictionary<string, object>
                    {
                        ["200"] = new { description = "text/event-stream" },
                        ["401"] = new { description = "需要访问令牌" },
                    },
                })),
            ["/api/trash"] = PathItem(
                ("get", OkOp("回收站列表（含总大小）", tag: "存储与回收站"))),
            ["/api/trash/restore"] = PathItem(
                ("post", Op("恢复回收站文件到原路径", tag: "存储与回收站"))),
            ["/api/trash/delete"] = PathItem(
                ("post", Op("永久删除回收站条目", tag: "存储与回收站"))),
            ["/api/trash/empty"] = PathItem(
                ("post", OkOp("清空回收站", tag: "存储与回收站"))),
            ["/api/storage/stats"] = PathItem(
                ("get", OkOp("下载目录空间统计（总大小、文件夹 / 扩展名分布、回收站占用）", "存储与回收站"))),
            ["/api/duplicates"] = PathItem(
                ("get", OkOp("扫描下载目录中的重复媒体文件（按大小预筛 + SHA-256）", "存储与回收站"))),
            ["/api/duplicates/clean"] = PathItem(
                ("post", Op("清理指定重复文件（移入回收站，限制在下载目录内）", tag: "存储与回收站"))),
            ["/api/m3u/export"] = PathItem(
                ("get", OptOk("导出下载目录与已完成任务为 M3U 播放列表（raw=1 返回文件流）", "M3U"))),
            ["/api/m3u/import"] = PathItem(
                ("post", Op("解析 M3U 文本中的链接并批量加入下载队列", tag: "M3U"))),
            ["/api/rules"] = PathItem(
                ("get", OkOp("站点规则列表（内置规则与自定义规则）", tag: "规则"))),
            ["/api/rules/save"] = PathItem(
                ("post", Op("保存自定义站点规则（最多 100 条，支持 referer / direct / regex / json）", tag: "规则"))),
        };

        return new
        {
            openapi = "3.0.3",
            info = new
            {
                title = "VSP 解析 Web API",
                version,
                description = "本机 Web 服务 API。可使用页面访问令牌（Authorization: Bearer）或分权限 API 令牌（read 只读 / write 可写）。OpenAPI 已覆盖全部内置接口（含 SSE、回收站、重复清理、空间统计、M3U 导入导出、规则可视化与保存）。",
            },
            components = new
            {
                securitySchemes = new
                {
                    bearerAuth = new { type = "http", scheme = "bearer", bearerFormat = "VSP-Token" },
                },
            },
            security = new[] { new Dictionary<string, string[]> { ["bearerAuth"] = Array.Empty<string>() } },
            paths,
        };
    }

    private static object OptOk(string summary, string tag = "通用")
        => new Dictionary<string, object>
        {
            ["tags"] = new[] { tag },
            ["summary"] = summary,
            ["responses"] = new Dictionary<string, object>
            {
                ["200"] = new { description = "OK" },
            },
        };
}
