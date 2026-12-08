// A link opened from a Chromium app window (`--app=`: t3-open, photos-open)
// to another site goes to the default browser (xdg-open, i.e. Firefox)
// instead of a Chromium tab. Links from normal Chromium windows, and
// same-site windows the app opens itself, stay in Chromium.
const HOST = "nixconf.link_handoff";

// New tab id -> origin of the app page that opened it. window.open() tabs
// start at about:blank; their real URL arrives with the first navigation.
const pending = new Map();

const isWeb = (url) => /^https?:\/\//.test(url || "");

async function appOrigin(tabId) {
  const tab = await chrome.tabs.get(tabId);
  const win = await chrome.windows.get(tab.windowId);
  return win.type !== "normal" && isWeb(tab.url) ? new URL(tab.url).origin : null;
}

function handoff(tabId, origin, url) {
  if (new URL(url).origin === origin) return;
  chrome.runtime.sendNativeMessage(HOST, { url }, (reply) => {
    // No host or a refusal: leave the tab where it is.
    if (chrome.runtime.lastError || !reply?.ok) return;
    chrome.tabs.remove(tabId);
  });
}

chrome.webNavigation.onCreatedNavigationTarget.addListener(async ({ sourceTabId, tabId, url }) => {
  let origin;
  try {
    origin = await appOrigin(sourceTabId);
  } catch {
    return;
  }
  if (!origin) return;
  if (isWeb(url)) handoff(tabId, origin, url);
  else pending.set(tabId, origin);
});

chrome.webNavigation.onBeforeNavigate.addListener(({ tabId, frameId, url }) => {
  if (frameId !== 0 || !pending.has(tabId) || !isWeb(url)) return;
  const origin = pending.get(tabId);
  pending.delete(tabId);
  handoff(tabId, origin, url);
});

chrome.tabs.onRemoved.addListener((tabId) => pending.delete(tabId));
