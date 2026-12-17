const DEFAULTS = { mode: "web", baseUrl: "http://127.0.0.1/" };
const modeEl = document.getElementById("mode");
const baseEl = document.getElementById("baseUrl");
const statusEl = document.getElementById("status");

chrome.storage.sync.get(DEFAULTS).then((settings) => {
  modeEl.value = settings.mode === "desktop" ? "desktop" : "web";
  baseEl.value = settings.baseUrl || DEFAULTS.baseUrl;
  syncDisabled();
});

function syncDisabled() {
  baseEl.disabled = modeEl.value === "desktop";
}

modeEl.addEventListener("change", syncDisabled);

document.getElementById("save").addEventListener("click", async () => {
  await chrome.storage.sync.set({
    mode: modeEl.value,
    baseUrl: (baseEl.value || DEFAULTS.baseUrl).trim()
  });
  statusEl.textContent = "已保存";
  setTimeout(() => { statusEl.textContent = ""; }, 2000);
});
