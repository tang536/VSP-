const DEFAULTS = { mode: "web", baseUrl: "http://127.0.0.1/", port: 80 };
const MENU_ID = "vsp-parse";

chrome.runtime.onInstalled.addListener(() => {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({
      id: MENU_ID,
      title: "用 VSP 解析",
      contexts: ["page", "link", "selection", "action"]
    });
  });
});

function firstUrl(text) {
  const match = String(text || "").match(/https?:\/\/[^\s<>"']+/i);
  return match ? match[0].replace(/[.,;:!?)\]}，。；：！？）】》”’]+$/g, "") : "";
}

function normalizeBase(value, port) {
  let base = String(value || DEFAULTS.baseUrl).trim();
  if (!/^https?:\/\//i.test(base)) base = "http://" + base;
  if (!base.endsWith("/")) base += "/";
  try {
    const url = new URL(base);
    const p = Number.isInteger(port) && port >= 1 && port <= 65535 ? port : DEFAULTS.port;
    url.port = String(p);
    url.hash = "";
    return url.toString();
  } catch (_) {
    return DEFAULTS.baseUrl;
  }
}

async function openVsp(rawUrl, rawText) {
  const [settings, local] = await Promise.all([
    chrome.storage.sync.get(DEFAULTS),
    chrome.storage.local.get({ token: "" })
  ]);
  const text = String(rawText || "").slice(0, 4000);
  const url = firstUrl(rawUrl) || (rawUrl || "").trim();
  if (!url && !text) return;

  if (settings.mode === "desktop") {
    const params = new URLSearchParams();
    if (url) params.set("url", url);
    if (text && text !== url) params.set("text", text);
    await chrome.tabs.create({ url: "vsp://parse?" + params.toString() });
    return;
  }

  const base = normalizeBase(settings.baseUrl, settings.port);
  const params = new URLSearchParams();
  if (url) params.set("url", url);
  if (text && text !== url) params.set("text", text);
  if (!params.toString()) return;
  const token = String(local.token || "").trim();
  // 令牌只放在 URL 片段里，不上传到服务器日志；前端读取后立即从地址栏清除。
  let target = base + "?" + params.toString();
  if (token) target += "#token=" + encodeURIComponent(token);

  // 已经打开过 VSP Web 标签页时复用并更新地址，避免每次新开一堆标签页。
  try {
    const tabs = await chrome.tabs.query({});
    const existing = tabs.find((tab) => tab.id != null && String(tab.url || "").startsWith(base));
    if (existing) {
      await chrome.tabs.update(existing.id, { url: target, active: true });
      if (existing.windowId != null) {
        await chrome.windows.update(existing.windowId, { focused: true });
      }
      return;
    }
  } catch (_) {
    // 查询失败时回退到新开标签页
  }
  await chrome.tabs.create({ url: target });
}

chrome.contextMenus.onClicked.addListener((info, tab) => {
  if (info.menuItemId !== MENU_ID) return;
  const selection = info.selectionText || "";
  const url = info.linkUrl || firstUrl(selection) || info.pageUrl || tab?.url || "";
  const text = selection && !firstUrl(selection) ? selection : "";
  openVsp(url, text || selection);
});

chrome.action.onClicked.addListener((tab) => {
  if (!tab) return;
  openVsp(tab.url || "", "");
});

chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  if (message?.type === "vsp-open") {
    openVsp(message.url || "", message.text || "").then(
      () => sendResponse({ ok: true }),
      (error) => sendResponse({ ok: false, error: String(error) })
    );
    return true;
  }
  return false;
});
