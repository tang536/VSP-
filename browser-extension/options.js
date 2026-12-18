const DEFAULTS = { mode: "web", baseUrl: "http://127.0.0.1/", port: 80 };
const modeEl = document.getElementById("mode");
const baseEl = document.getElementById("baseUrl");
const portEl = document.getElementById("port");
const tokenEl = document.getElementById("token");
const statusEl = document.getElementById("status");

Promise.all([
  chrome.storage.sync.get(DEFAULTS),
  chrome.storage.local.get({ token: "" })
]).then(([settings, local]) => {
  modeEl.value = settings.mode === "desktop" ? "desktop" : "web";
  baseEl.value = settings.baseUrl || DEFAULTS.baseUrl;
  portEl.value = Number.isInteger(settings.port) && settings.port > 0 ? settings.port : DEFAULTS.port;
  tokenEl.value = local.token || "";
  syncDisabled();
});

function syncDisabled() {
  const desktop = modeEl.value === "desktop";
  baseEl.disabled = desktop;
  portEl.disabled = desktop;
  tokenEl.disabled = desktop;
}

modeEl.addEventListener("change", syncDisabled);

document.getElementById("save").addEventListener("click", async () => {
  const rawPort = Number.parseInt(portEl.value, 10);
  const port = Number.isInteger(rawPort) && rawPort >= 1 && rawPort <= 65535 ? rawPort : DEFAULTS.port;
  const token = (tokenEl.value || "").trim();
  await chrome.storage.sync.set({
    mode: modeEl.value,
    baseUrl: (baseEl.value || DEFAULTS.baseUrl).trim(),
    port
  });
  // 令牌只存本机，不随浏览器账号同步到其它设备。
  await chrome.storage.local.set({ token });
  portEl.value = port;
  statusEl.textContent = "已保存";
  setTimeout(() => { statusEl.textContent = ""; }, 2000);
});
