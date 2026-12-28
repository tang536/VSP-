const MENU_ID = "vsp-parse";
const DESKTOP_SCHEME = "vsp://parse?";

chrome.runtime.onInstalled.addListener(() => {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({
      id: MENU_ID,
      title: "用 VSP 桌面端解析",
      contexts: ["page", "link", "selection", "action"]
    });
  });
});

function firstUrl(text) {
  const match = String(text || "").match(/https?:\/\/[^\s<>"']+/i);
  return match ? match[0].replace(/[.,;:!?)\]}，。；：！？）】》”’]+$/g, "") : "";
}

async function openVsp(rawUrl, rawText) {
  const text = String(rawText || "").slice(0, 4000);
  const url = firstUrl(rawUrl) || (rawUrl || "").trim();
  if (!url && !text) return;
  const params = new URLSearchParams();
  if (url) params.set("url", url);
  if (text && text !== url) params.set("text", text);
  if (!params.toString()) return;
  await chrome.tabs.create({ url: DESKTOP_SCHEME + params.toString() });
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
