const DEFAULTS = { mode: "web", baseUrl: "http://127.0.0.1/" };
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
  return match ? match[0].replace(/[.,;:!?)\]}，。！？；：]+$/g, "") : "";
}

function normalizeBase(value) {
  let base = String(value || DEFAULTS.baseUrl).trim();
  if (!/^https?:\/\//i.test(base)) base = "http://" + base;
  if (!base.endsWith("/")) base += "/";
  return base;
}

async function openVsp(rawUrl, rawText) {
  const settings = await chrome.storage.sync.get(DEFAULTS);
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

  const base = normalizeBase(settings.baseUrl);
  const params = new URLSearchParams();
  if (url) params.set("url", url);
  if (text && text !== url) params.set("text", text);
  if (!params.toString()) return;
  const target = base + (base.includes("?") ? "&" : "?") + params.toString();

  // 已经有打开的 VSP Web 标签页时复用它，避免每次新开一堆标签页。
  try {
    const tabs = await chrome.tabs.query({ url: base.replace(/\/$/, "") + "*" });
    const existing = tabs.find((tab) => tab.id != null);
    if (existing) {
      await chrome.tabs.update(existing.id, { url: target, active: true });
      if (existing.windowId != null) {
        await chrome.windows.update(existing.windowId, { focused: true });
      }
      return;
    }
  } catch (_) {
    // 查询失败时退回新开标签页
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
