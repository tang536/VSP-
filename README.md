# 全能工具箱

一个把「在线解析 → 下载 → 本地看 / 传」串成一条链的工具，同一套设计语言做了三端：

- **Android 应用**：解析、下载、本地媒体、投屏式互传与远控、内置浏览器
- **Windows 桌面端**：解析、下载队列、文件管理、与手机同网直连互传
- **Web 端**：Vite + React 前端，ASP.NET Core 后端，浏览器里跑同一套解析引擎

当前版本：Android **1.9.1**（versionCode 11901）｜桌面 **1.7.4**
安装包见 [GitHub Releases](https://github.com/tang536/VSP-/releases/latest) 与 [Gitee Releases](https://gitee.com/tang-rongqiang/VSP/releases/latest)。

## 能做什么

### 解析

- B 站走 `playurl` 合流接口（`fnval=1`），直接拿带音轨的 mp4；DASH 分离流留作备用
- 抖音解析分享页 `_ROUTER_DATA` 里的 `play_addr`，`playwm` 换成 `play` 去水印，支持图集与原声；短链先跟随跳转
- 支持 B 站 UP 主空间（`space.bilibili.com/<mid>`）与抖音用户主页（`/user/<sec_uid>` 及分享短链）：自动列出公开作品，可在合集 / 主页条目里勾选播放或批量入队，也可加入订阅更新；抖音未登录时先列出最新一页，导入 Cookie 后可继续翻页
- 通用站点用 yt-dlp 兜底（桌面 UA + 按站点补 Referer），失败再走 HTML 兜底：抓页面、反转义、正则提取 `m3u8 / mp4 / m4v / webm / flv`、跟随一层 iframe、读 JSON-LD
- 相对地址连查询串一起拼回，避免丢签名参数导致 403
- 一次粘贴多条链接可批量解析（最多 12 条），视频 / 音频取第一条，图集保存全部图片
- 桌面与 Android 都能设置 HTTP 代理和 Cookie 文件，解析、下载、预览统一生效

### 下载

- 队列行内同时显示进度条、已下载 / 总大小、实时速度，支持暂停、继续、取消
- 音视频分离的流下载完用 `MediaExtractor + MediaMuxer` 合并，不解码不转码
- 断点续传（HTTP Range）、弱网重试、更新包下载走前台服务
- Android 下载时挂前台通知保活；桌面队列落盘，重启后仍能看到完成任务和可重试的未完成任务
- 图集多张图片自动改用 `(2)`、`(3)` 等不冲突文件名，不再互相覆盖
- 下载命名模板支持 `{title}`、`{id}`、`{uploader}`、`{quality}`、`{source}`、`{site}`、`{date}`、`{index}`、`{ext}`，可用 `/` 或 `\` 创建子目录；路径会拒绝穿越与非法盘符
- Android 可在「下载与解析设置」开启仅 Wi-Fi / 仅充电 / 低电量暂停下载，条件恢复自动继续（不影响手动暂停的任务）
- 自定义解析规则支持正则 `regex` 与 JSON 路径 `json`（可用 `urlTemplate` 拼直链、自定义 Referer），规则保存在引擎私有目录，不写进下载目录
- 批量下载、下载目录管理、视频一键提取配乐
- Android「我的 → 订阅与定时下载」支持订阅合集 / 主页 / 播放列表定期检查新内容，以及单次 / cron 定时下载（可选时区）；闹钟、开机 / 时间变化广播与下载服务轮询会补跑到期任务并提示下次执行时间

### 观看

- 视频默认竖屏预览态，下方一行「时长 · 分辨率 · 体积」和全屏入口，点全屏才转横屏
- 网络视频用 ExoPlayer 预览，直接复用解析结果的直链；失败自动重解析并补音轨
- 图片左右滑动切上一张 / 下一张，切图只换主图、解码在后台、连续快划按序号丢弃过期结果
- 双指缩放、双击放大、放大后单指拖动，大图按 2400px 采样解码
- 支持 `content://` 源，MediaStore / SAF 选中的文件都能播
- 本地视频 / 音频记住上次进度，下次打开自动续播；最近播放可直接接着看
- 视频自动匹配同目录同名字幕（`.srt / .vtt / .ass / .ssa`），也可手动选择或关闭
- Android 支持后台音频播放、播放队列（顺序 / 列表循环 / 单曲循环）与睡眠定时（15 / 30 / 60 / 90 分钟或播完当前停止）；下载通知栏可暂停 / 继续 / 取消 / 分享已完成文件
- Android、桌面与 Web 预览支持在线字幕（SRT / VTT / ASS / SSA）与字幕延迟、字号、描边、背景、底部位置调节；桌面响应系统媒体键，Web 使用 MediaSession 系统媒体控制
- 桌面合集窗口支持「播放合集」，Web 合集可勾选条目后「播放所选」，均进入预览队列
- Android 可把当前视频 / 音频投屏到同一局域网支持 UPnP AVTransport 的 DLNA 设备

### 本地媒体

- MediaStore 全量扫描视频 / 音频 / 图片，带进度与已扫计数；扫描完全手动触发
- 三类可分别过滤，也可设置「每次扫描只保留本次结果」
- Android 本地音频读取标题 / 艺术家 / 专辑等标签并按专辑 / 艺术家分组
- 自定义目录走 SAF，可指定任意文件夹；结果本地持久化，升级后仍在

### 互传与远控

- 同一 WiFi 下自动发现，也可扫码配对；手机与桌面端双向传文件
- Android 可把解析链接直接发送到已配对桌面端的下载队列
- 双向发送文本 / 剪贴板内容，对方收到后直接写入系统剪贴板
- 已配对设备间可同步解析历史、收藏与安全设置（深浅外观、主题色、自动字幕、字幕样式 / 延迟与队列模式），历史按链接并集、收藏取或、设置按修改时间与哈希决胜；不同步代理、Cookie、下载路径、图标、快捷键等本机设置
- 远控分「流畅 / 均衡 / 高清」三档，切换只重连画面流，不重新授权
- 手机端互传页只有图标入口，空态用加载动画过渡

### 内置浏览器

- Chrome 风格标签页总览：顶部新建标签、标签数量与网格/单列布局切换、搜索标签页；双列站点卡片支持点击切换和单卡关闭，关闭最后一个标签自动退出浏览器
- 多标签页 WebView 常驻宿主只切换显隐，切换后网页不白屏、保留滚动位置与历史
- 地址栏、前进后退、主页与窗口管理都是图标按钮；嗅探到的媒体资源点击后弹出「流畅播 / 下载 / 播放」底部操作层

### Web 端

- 浏览器里直接解析、预览与下载；支持把链接 / 分享文本 / txt、url、m3u 列表拖进页面，或批量粘贴多条链接
- 预览弹窗支持播放队列（顺序 / 列表循环 / 单曲循环）、睡眠定时（15 / 30 / 60 / 90 分钟或播完当前停止）、在线字幕（SRT / VTT / ASS / SSA）解析与延迟 / 字号 / 描边 / 背景 / 底部位置调节、系统 MediaSession 媒体控制；合集可勾选条目后「播放所选」
- 后端新增 `/api/preview-info` 与 `/api/subtitle-body` 预览接口（复用解析引擎），`/api/download-stream?preview=1` 返回内联文件并按扩展名设置 MIME
- 批量列表可逐条解析、一键全部入队；解析结果里也有「一键入队最佳画质」，频道 / 合集自动展开为条目入队
- 可作为 PWA 安装到主屏幕：Service Worker 缓存应用外壳，离线时仍能打开页面；支持系统分享目标，从手机 / 其他应用分享链接或文本进来后自动提取并清理地址栏参数
- 解析历史、收藏、并发数与字幕自动保存设置持久化在本机，下载队列与合集 / 字幕选择与 App 共用同一套引擎
- 「我的」页新增「网络与 Cookie」：代理地址失焦 / 回车即保存（支持 http / https / socks5），Cookie 可从文件或剪贴板导入 Netscape cookies.txt / 浏览器 JSON；只显示条数、过期数与域名分布，不回显值，可一键清除
- 「订阅更新」可添加频道 / 合集 / 视频链接，设置 15 分钟到 7 天的检查间隔；后台每 30 秒检查到期项，按已见链接去重后自动入队，也可手动检查、启停或删除
- 「定时下载」支持单次（本机时间）与 5 段 `cron` 循环（可带 `timezone`，默认 `Asia/Shanghai`），视频 / 音频均可；到期任务（包括停机后恢复时已到期）由后台轮询自动执行并补跑一次，也可手动触发到期检查
- 「通知与 RSS」：订阅发现新条目时可按 `webhook`、`ntfy`、`bark`、`telegram`、`wecom` 渠道推送并发送测试通知；开启 RSS 输出后提供带随机路径令牌的 `/feed/{token}.xml`（可轮换使旧地址失效）
- 「OpenAPI 与 API 令牌」：`/api/openapi.json` 提供接口描述；可创建 `read` / `write` 权限的 API 令牌，明文仅创建时返回一次，服务端只保存 SHA-256 哈希；只读令牌调用状态变更接口返回 403
- 后端默认只监听 `127.0.0.1`；需要局域网 / 容器访问时设置 `VSP_WEB_HOST=0.0.0.0`，并强烈建议同时设置 `VSP_WEB_TOKEN`（或旧变量 `VSP_WEB_PASSWORD`）。主令牌可用 `Authorization: Bearer`、`X-VSP-Token` 或首次校验后写入的 HttpOnly、SameSite=Strict Cookie，API 令牌走 `Authorization: Bearer` 或 `X-VSP-Token`；不接受 `?token=` 查询参数，避免令牌进入历史与访问日志。前端从 `#token=` 片段读取后只放内存，遇到 401 会弹框输入；未配置主令牌且未携带令牌时保持本机免密，显式携带无效令牌返回 401；失败 10 次锁定 5 分钟（429）
- 可选 HTTPS：设置 `VSP_WEB_CERT_PFX` 与 `VSP_WEB_CERT_PASSWORD`，或 `VSP_WEB_CERT_PEM` 与 `VSP_WEB_CERT_KEY` 时同时监听 HTTPS（默认端口 8443，可用 `VSP_WEB_HTTPS_PORT` 修改）
- 后端启用 CSP、nosniff、DENY、Referrer-Policy、Permissions-Policy 等安全头，不开放 CORS；所有状态变更请求和 `/api/open-folder` 都校验同源 / Fetch Metadata，跨站请求直接 403
- 「我的」页支持跨设备同步：Web 端只主动发现 / 配对附近已开启互传的桌面或手机（也可手动输入 IP），配对后合并历史、收藏与主题 / 强调色 / 自动字幕设置，不开放局域网监听端口
- 浏览器扩展 `browser-extension/`（Chrome / Edge 开发者模式加载）与 `bookmarklet.html`：右键页面 / 链接 / 选中文本即可送到 Web 端或桌面端 `vsp://`，不用新开按钮；扩展令牌只存 `chrome.storage.local`，通过 URL 片段 `#token=` 传给前端
- 桌面端安装后注册 `vsp://` 协议与右键「用 VSP 解析」，并支持从分享文案 / 剪贴板提取第一条链接

### 外观

- 深浅色 + 两套主题色（琥珀黄 / 樱花粉），两端色板一致；`P.accent` / `AccentTheme` 单点控制
- 所有对话框统一圆角卡片与品牌按钮，不用系统默认样式
- 纯原生控件渲染界面，界面层不套 WebView
- 文件页支持按时间 / 名称 / 大小排序，可多选批量重命名、批量删除

### 安全与隐私

- Android 更新包下载完成后与安装前都会核对索引里的 SHA-256，不匹配自动删除且不提供安装入口
- Android 代理设置使用 Android Keystore AES/GCM 加密落盘（旧明文自动迁移）；桌面端代理配置使用 Windows DPAPI 本机加密
- Android 默认禁止明文 HTTP，仅放行 `localhost` / `127.0.0.1`；局域网互传的原始 Socket 只接受回环与私网地址；云备份 / 设备迁移排除全部应用数据；前台服务声明类型并处理 Android 15+ `onTimeout`，下载超时会暂停并保留进度
- Android 长按设置页标题查看诊断信息（最近崩溃 / 更新失败摘要，已脱敏 IP 凭据、令牌、Cookie），可复制或分享
- 长按桌面图标提供「解析剪贴板」「下载队列」快捷方式；支持从分享文案里自动提取链接
- Web 后端默认仅本机可访问；可选访问令牌保护全部 `/api/*`，令牌只走请求头或 HttpOnly Cookie，查询参数无效；安全头、同源校验、登录失败限速与无 CORS 默认开启
- Web Cookie 只保存到本机数据目录，API 仅返回统计与域名分布，不回显 Cookie 值，也不参与跨设备同步
- 桌面更新索引使用 ECDSA P-256（ES256）签名，客户端内置公钥校验；raw 索引缺少签名或验签失败会被拒绝，Release API 响应若带签名也会校验；旧客户端会忽略新增的 `signature` 字段
- 发布脚本与 Gitee 同步只从 Secrets 读取令牌，错误信息统一脱敏；签名私钥与签名材料不入库，发布后清理临时文件
- 浏览器扩展令牌只存 `chrome.storage.local`，不写同步存储；通过 URL 片段传给 Web 前端，前端只放内存

## 目录结构

```
VSP解析/
├── .github/
│   ├── scripts/                  发布、索引签名、Gitee Release / main 同步脚本
│   └── workflows/                CI、Android / 桌面发布、Gitee main 同步
├── apk/                          Android 工程（Gradle + Java + Chaquopy）
│   └── app/src/main/
│       ├── java/com/vsp/app/     MainActivity（页面切换与观看层）、Automation / EngineRuntime（订阅与定时下载）、UpdateService、MediaUtil
│       ├── python/               vsp.py 解析核心、server.py 内置服务
│       └── res/                  布局 / 图标 / 主题色 / 网络安全与备份规则
├── desktop/                      Avalonia (.NET 10)
│   ├── src/VSP.Core/             解析、下载、设置、互传协议、更新索引验签
│   ├── src/VSP.Desktop/          Views / ViewModels / 主题
│   ├── tests/VSP.Core.Tests/     桌面端 xUnit 测试
│   ├── packaging/                WiX 安装包脚本、图标
│   └── tools/                    wix.exe 等打包工具
├── web/
│   ├── front/                    Vite + React + TypeScript（含 PWA / 分享目标）
│   └── back/                     ASP.NET Core (net10.0)，API / 下载 / 订阅 / Cookie / 安全
├── tests/                        Python 跨端、Web 安全、索引签名与扩展测试
├── browser-extension/            Chrome / Edge 扩展与书签小工具（右键发送到 Web / 桌面端）
├── mockups/                      设计稿
└── version.json                  版本号单一来源
```

## 从源码构建

### Android

```bash
cd apk
export ANDROID_HOME="$HOME/AppData/Local/Android/Sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export VSP_BUILD_PYTHON="$(command -v python3.12)"
./gradlew :app:assembleDebug     # 调试包
./gradlew :app:assembleRelease   # 发布包（需要签名）
```

- Chaquopy 需要 Python 3.12；`VSP_BUILD_PYTHON` 可显式指定解释器，未设置时回退到 `PATH`，否则会报 `Couldn't find Python 3.12`
- 签名需要 `apk/app/vsp-release.keystore` 与 `apk/app/keystore.properties`（不入库），见 `apk/签名与打包说明.txt`
- CI 只构建 debug APK；发布工作流会生成签名包并用 `apksigner` 校验

### 桌面端

```powershell
cd desktop
dotnet build .\VSP.Desktop.slnx -c Release
dotnet test .\tests\VSP.Core.Tests\VSP.Core.Tests.csproj -c Release --nologo
```

安装包由 `packaging/prepare_runtime.py` 准备运行时、`packaging/make_installer.py` 调 WiX 生成。桌面更新索引签名与验签逻辑在 `src/VSP.Core/UpdateIndexSignature.cs`，对应公钥固定在该文件，私钥不入库。

### Web 端

```bash
cd web/front
npm ci && npm run lint && npm run build
cd ../back
dotnet build back.csproj -c Release
dotnet run --project back.csproj -- --port 8080
```

- 后端默认监听 `127.0.0.1:80`，端口可用 `--port` / `VSP_PORT` 指定；`VSP_DATA_DIR` 可改数据目录
- 需要局域网访问时设置 `VSP_WEB_HOST=0.0.0.0`，并同时设置 `VSP_WEB_TOKEN` 或 `VSP_WEB_PASSWORD`
- 需要 HTTPS 时设置 `VSP_WEB_CERT_PFX` + `VSP_WEB_CERT_PASSWORD` 或 `VSP_WEB_CERT_PEM` + `VSP_WEB_CERT_KEY`（默认 8443，可用 `VSP_WEB_HTTPS_PORT` 修改）
- 后端会自动寻找带 `yt-dlp` 的 Python，也可用 `VSP_PYTHON` 指定；测试前先构建后端 DLL

### 测试

```bash
# 仓库根目录；Python 依赖 yt-dlp
python -m unittest discover -s tests -p "test_*.py" -v

# 桌面端
dotnet test desktop/tests/VSP.Core.Tests/VSP.Core.Tests.csproj -c Release --nologo

# Web 安全 / Cookie / 订阅测试会启动已构建的后端
dotnet build web/back/back.csproj -c Release
python -m unittest discover -s tests -p "test_web_security.py" -v
```

CI 分四个 job：Python + Web 构建 / 测试、桌面构建 / xUnit、Android debug 构建、扩展语法与令牌处理检查。

## 发布

版本号只在 `version.json` 里改，Gradle、MSBuild、安装包和更新索引都从这里取值。发布由 tag 触发：

1. 更新 `version.json`。只发一端时改对应版本；两端一起发时把两个版本放在同一个提交里，Android 同时递增 `versionCode`。
2. 打附注 tag。tag 正文会作为 Release 说明；正文为空时自动取上一个同平台 tag 到当前 tag 之间的提交标题：

   ```bash
   git tag -a v1.8.5 -F android-notes.md
   git tag -a desktop-v1.7.2 -F desktop-notes.md
   git push origin main v1.8.5 desktop-v1.7.2
   ```

3. GitHub Actions 会：
   - 校验 tag 与 `version.json` 完全一致；已存在 Release 的 tag 直接失败，已发布的 tag 不允许移动或复用；tag 必须指向 `main` 上已有的提交；
   - 构建 Android 签名包 `VSP-Parse-v<版本>.apk` 与 `Toolbox-Setup-v<版本>.msi`，并用 `apksigner` 校验 APK 签名；
   - 桌面发布必须配置 `VSP_INDEX_PRIVATE_KEY`，重新计算索引后附加 ECDSA P-256（ES256）签名；缺失时发布直接失败；
   - 创建 GitHub Release；
   - 配置了 `GITEE_TOKEN` Secret 时同步创建 / 更新 Gitee Release 并上传 APK / MSI（可重复执行，自动去重并附带 SHA-256 校验值）；
   - 把新的 `apk/dist/latest.json` / `desktop/dist/latest.json` 提交回 `main`，客户端检查更新时读取这两个索引；随后通过 Gitee API 同步白名单文件；
   - 新 Release 发布完成后删除旧版本 Release（GitHub / Gitee，只保留 `version.json` 中当前 Android / 桌面版本安装包与历史 tag），避免旧安装包继续被下载。

Android 签名需要在仓库 Secrets 里配置 `ANDROID_KEYSTORE_BASE64`（`vsp-release.keystore` 的 base64）、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`。桌面端 MSI 默认不签 Authenticode；配置 `WINDOWS_CERTIFICATE_BASE64`（PFX 的 base64）与 `WINDOWS_CERTIFICATE_PASSWORD` 后会在打包后自动签名并重新计算索引哈希。桌面更新索引必须配置 `VSP_INDEX_PRIVATE_KEY`（ES256 私钥 PEM，可为本机 `desktop/packaging/index-signing-key.pem` 的内容）；对应公钥已固定在 `desktop/src/VSP.Core/UpdateIndexSignature.cs`，私钥文件被 `.gitignore` 忽略，禁止提交。

`gitee-sync.yml` 与两个发布工作流会把 `version.json`、`apk/dist/latest.json`、`desktop/dist/latest.json`、`README.md` 同步到 Gitee `main`。同步走 Gitee API v5 contents：优先 PUT 更新，遇到 404 / 405 回退 POST；令牌只从 `GITEE_TOKEN` 读取，错误信息统一脱敏。未配置 `GITEE_TOKEN` 时跳过同步，需手动更新 Gitee Release 与 `latest.json`，客户端会在 Gitee 不可用时回退到 GitHub 源。

索引提交需要 Actions 对 `main` 有推送权限；如果分支保护禁止机器人推送，需要放行 GitHub Actions，或手动把构建产物对应的 `latest.json` 提交到 `main`。

## 未验证项

- Android 真机上的 UI、在线更新、远程播放、NSC / 前台服务超时行为、局域网原始 Socket 互传尚未在当前环境完成真机验证。
- 桌面 Authenticode 签名、Gitee Release / main 同步与索引签名的实际 CI 运行依赖仓库 Secrets 和外部凭据；本地只验证了脚本、单元测试与工作流静态检查。
- B 站字幕正向测试需要有效 Cookie；YouTube 在当前网络环境不可达；GitHub API / 下载偶发不稳定。

## 版本

版本号只在 `version.json` 里改，Gradle、MSBuild、安装包都从这里读。已发布的 tag 不移动、不复用；每次发版成功后自动清理旧版本 Release 安装包，只保留当前 Android / 桌面版本，历史 tag 继续保留。

- 1.9.1：Android 文件页底栏固定「删除 / 移动到 / 重命名 / 更多」，更多菜单新增分享原网页链接、文件详情页与内置浏览器打开原网页；重命名仅单选可用，详情页展示文件名、类型、大小、下载日期、下载链接、所在目录；去水印改为自动识别水印区域；主题与应用图标合并为一个入口；修复解析页视频 / 音频 / 图片跨 tab 串选；应用锁移除密码摘要提示，进场动画改为解锁后播放；解析历史「只看收藏」去掉星号；解析封面改用 720 poster；互传刷新增加旋转与 Toast 反馈；补齐 WebView 渲染与媒体设置；全局弹窗标题靠左，多选顶栏改为计数在左、全选 / 取消在右
- 1.8.12：Android 界面与交互全面打磨。播放器重做玻璃悬浮控制台、主题色播放键与渐变进度条，修复进度条不刷新 / 播放结束不满格与播放状态错乱，音量浮层固定到按钮上方，睡眠定时改为自定义分钟并支持激活态，队列补齐封面与播放模式，字幕弹窗与音频模式封面升级；本机媒体支持双指捏合与 −/+ 在 2~6 列间缩放；隐私空间改为空状态「导入文件」按钮、长按文件进入管理与多选移出，去掉常驻管理入口；互传页移除「正在发现附近设备…」提示；解析页结果卡支持放大与两行标题、解析过程可取消；下载支持选择片段 / 章节与设置开关；全局输入框、胶囊按钮、列表卡片与订阅 / 统计视觉统一
- 1.8.11：Android 进场动画全屏比例修复；解析结果页去冗余，仅音频并入推荐下载标题行；主题色与应用图标弹窗改版，下载 / 网络 / AI 设置弹窗统一底部按钮栏；通知图标与应用图标统一；多选返回键改为退出多选，存储管理返回键回到设置
- 1.8.10 / 1.7.4：三端新增任意片段下载与章节拆分（起止时间校验、章节输出目录、多文件任务管理与删除、本地媒体裁剪/章节导出），共享 Python 引擎新增 `clip_local` 与片段/章节参数；Android、桌面与 Web 新增 OpenAI 兼容 AI 配置（Key 脱敏保存/清除、连接测试）与 AI 转写字幕、字幕翻译（可双语）、视频摘要及 Markdown 保存；Android 修复隐私空间密码设置/修改/关闭流程，新增播放器与首页片段/章节/AI 入口；Web 后端新增 AI 配置与操作接口，预览页支持章节跳转与 AI 面板
- 1.8.6 / 1.7.3：Web 与桌面预览新增播放队列（顺序 / 列表循环 / 单曲循环）、睡眠定时、在线字幕正文解析（SRT / VTT / ASS / SSA）与延迟 / 字号 / 描边 / 背景 / 底部位置样式、合集「播放合集 / 播放所选」、桌面系统媒体键与 Web MediaSession；Web 后端新增 `/api/preview-info`、`/api/subtitle-body` 与内联 MIME 预览流；抖音解析支持主页 / 搜索 / 精选链接中的 `modal_id` / `vid` 以及 `slides`、`share/forward` 链接；Android 新增后台音频播放、播放队列与睡眠定时、字幕样式与延迟、下载通知操作、本地音频标签分组、订阅与定时下载、DLNA 投屏及向桌面队列发送链接；已配对设备间同步安全设置、定义与进度并支持配置备份导入导出
- 1.8.5 / 1.7.2：Web 增加代理 / Cookie 管理、订阅与定时下载、PWA 分享目标；后端补齐 CSP 等安全头、Bearer / `X-VSP-Token` / HttpOnly Cookie 鉴权、同源 CSRF 校验与登录失败限速；Android 收紧明文流量与备份、处理 dataSync 前台服务超时并保留下载进度；桌面更新索引改用 ECDSA P-256 签名并在客户端验签；Gitee `main` 白名单同步接入发布流程；发布成功后自动清理旧版本 Release 安装包；新增 GitHub Actions CI、Python 跨端测试与桌面 xUnit 测试，Web 后端与前端网络面板拆分
- 1.8.4 / 1.7.1：更新包增加 SHA-256 下载后与安装前双重校验；Android 支持仅 Wi-Fi / 仅充电 / 低电量暂停下载并自动恢复；代理配置改用 Keystore / DPAPI 本机加密；长按设置标题查看脱敏诊断信息、长按桌面图标直达解析剪贴板 / 下载队列；命名模板支持 `{site}`、`{date}`、`{index}` 与安全子目录；自定义解析规则支持正则 / JSON 路径；Web 后端默认仅监听本机并支持访问令牌；新增浏览器扩展与书签小工具，桌面端注册 `vsp://` 协议、右键「用 VSP 解析」与分享文案提取链接；发布流程支持 Gitee Release 自动同步
- 1.8.3 / 1.7.0：修复 Android 14 及以下系统更新下载时把多个镜像地址拼成一个地址、导致下载提示「服务器返回 404」的问题；恢复多源测速、断点续传与失败自动切换
- 1.8.2 / 1.7.0：桌面新增剪贴板链接监听与全局快捷键，Android 新增画中画与播放器亮度 / 音量 / 进度手势；下载增强（多连接直链、仅音频、合集 / 播放列表 / 频道整表入队、B 站多 P、弹幕 ASS 与在线字幕、HLS 直播录制）；Android 远控桌面改用低延迟 H.264 流；远程音频（桌面 WASAPI 回环 + Opus，手机低延迟播放与独立静音）；Android 输入法桥接桌面远控文字输入；站点字幕自动发现、多语言选择与优先语言自动保存；Web 端补齐历史与下载队列持久化、PWA 离线外壳、拖拽 / 批量粘贴、合集频道入队与移动端布局；已配对设备间同步解析历史、收藏与安全设置（深浅主题、强调色、自动字幕），不传代理 / Cookie / 路径等本机配置；修复 Android 下载完成的文件不出现在系统相册及启动崩溃，Android APK 与桌面安装包大幅瘦身
- 1.7.0 / 1.6.0：远控新增手机硬件 H.264 编码与桌面 Media Foundation 解码、自适应码率、MJPEG 自动回退；局域网互传 / 远控改用配对会话密钥并限速配对申请；桌面下载队列持久化、等待任务排序与失败任务批量重试；历史记录支持搜索、收藏与 CSV 导出；Android 支持单 / 多链接分享、ACTION_SEND_MULTIPLE 批量导入与后台下载服务
- 1.6.11 / 1.5.12：远程控制入口按设备类型收紧，只有电脑→电脑、手机→电脑显示远控按钮；120fps 远控稳定性提升，桌面端轻量读超时、ArrayPool 帧缓冲与 30 秒心跳，手机端双缓冲丢帧、高帧率自动 720p，主控端解码节流；修复多网卡/VPN 地址导致手机回连失败
- 1.6.10 / 1.5.11：修复电脑端残留远控假授权导致手机未等确认就进入黑屏控制页；桌面端按会话存活时间校验授权，手机端首帧 8 秒超时自动退回设备页；非全屏控制页全屏按钮缩小；解析页预览直接进入完整播放器，移除「全屏播放」按钮和分辨率提示；120fps 下降低手机预览解码开销
- 1.6.7 / 1.5.8：远控画质改为 480p / 720p / 1080p / 2K 实时分辨率，新增 30 / 60 / 90 / 120 帧帧率调节；画质弹层缩到 96dp，退出远控 X 回到顶部右侧，返回键直接结束远控；下载文件多选改为右上角「全选」，共享目录空态居中，未开启互传时按钮居中；桌面端按目标帧率采集，GDI 兜底改用 StretchBlt 直接缩放
- 1.6.6 / 1.5.7：远控页远程控制按钮移到设备示意图下方，发送文件/文本按钮缩小；进入远控自动横屏全屏，隐藏标题栏、文件区和发送按钮，消除竖屏大块留白；远控画质调整为 1600/1280/1024 宽，Android 解码改 RGB_565，桌面 GDI 截屏复用缓冲，降低单帧开销、改善远控帧率
- 1.6.5（Android）：修复抖音分享视频预览报 ExoPlayer 3002 的问题——签名直链 query 里出现 hls / m3u8 字样时，不再把普通 MP4 误判成 HLS 清单，普通 MP4 继续按 ProgressiveMediaSource 播放
- 1.5.6（桌面）：安装后的应用名称统一为「全能工具箱」，与手机端一致；安装包把 `app.ico` 安装到程序目录并写入卸载项的 `DisplayIcon`，Windows 设置 / 控制面板不再显示默认图标
- 1.6.4 / 1.5.5：修复多播放器文章页只显示前 6 段的问题（分段视频全部展开、按完整高度渲染并显示总段数）；抖音分享链接 / 文案无水印解析，支持 1080P 原画、720P、576P、原声与封面；桌面端补齐抖音签名模块
- 1.6.3 / 1.5.4：Android 13+ 返回键逐级返回、浏览器会话恢复与退出入口、本机媒体概览与空态、引擎状态文件移出下载目录、多播放器页面逐段解析、Windows 防火墙下手机发现兜底、ASS 字幕标签清理；下载重复检测修复、同时下载限 2 路、Android 批量解析可取消并显示进度、下载队列可清空已完成记录、图集批量入队不再卡主线程
- 1.6.2 / 1.5.3：批量链接解析、下载队列持久化与 Android 前台保活、图集多图并列保存、局域网文本 / 剪贴板互传、代理与 Cookie 设置、播放进度续播与字幕、最近播放、文件排序与批量重命名 / 删除、Android 剪贴板链接提示
- 桌面 1.5.2：应用图标主题（琥珀/樱花/石墨/自定义）、图标同步窗口·任务栏·托盘·快捷方式并异步改写 exe、下载更新与检查更新同行、弹窗去掉重复关闭按钮
- 1.6.1 / 1.5.1：解析页清空、三页顶栏统一、本地媒体搜索与分类、图片滑动进入视频/音频、内置浏览器站点兼容与单窗口布局、图标联动顶栏 V 标、抖音分享文案解析；桌面端更新说明弹窗、站点规则与重复文件可用、安装向导精简单页
- 1.6.0 / 1.5.0：粉色主题、设置收进独立页面、内置浏览器多窗口缩略图、进场动画可跳过、图标按钮统一、README 重写
- 1.5.1 / 1.4.1：互传与远控修复、文件预览与覆盖层修复
- 1.0.0：首发

## 说明

本项目用于学习与个人使用。解析与下载请遵守目标站点的服务条款与当地法律法规，不要用于侵权用途。
