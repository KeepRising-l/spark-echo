// SparkEcho Service Worker（兼容 Chrome / Microsoft Edge MV3）
// 职责：管理原生侧边栏与右键菜单、代理所有后端 HTTP 与 SSE 流（绕开网页 CSP / CORS / Mixed Content / PNA）。

const nativePanels = new Set(); // { port, windowId }
let pendingNativeSelection = null;

function ensureSidePanelBehavior() {
  try {
    if (chrome.sidePanel?.setPanelBehavior) {
      chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: true }).catch(() => {});
    }
  } catch {
    // 忽略旧版内核不支持
  }
}

function registerContextMenus() {
  try {
    chrome.contextMenus.removeAll(() => {
      void chrome.runtime.lastError;
      chrome.contextMenus.create(
        {
          id: "sparkecho-ask",
          title: "用 SparkEcho 划词伴学解答",
          contexts: ["selection"],
        },
        () => {
          void chrome.runtime.lastError;
        }
      );
    });
  } catch {
    // ignore
  }
}

function normalizeSelection(raw) {
  return {
    selectedText: String(raw?.selectedText || "").trim().slice(0, 2000),
    sourceUrl: String(raw?.sourceUrl || ""),
    pageTitle: String(raw?.pageTitle || ""),
    ts: Date.now(),
  };
}

function pushToNativePanel(payload, windowId) {
  for (const entry of nativePanels) {
    const windowMatched =
      typeof windowId !== "number" ||
      typeof entry.windowId !== "number" ||
      entry.windowId === windowId;
    if (!windowMatched) continue;
    try {
      entry.port.postMessage({ type: "SELECTION", payload });
      return true;
    } catch {
      nativePanels.delete(entry);
    }
  }
  return false;
}

function savePendingSelection(payload) {
  pendingNativeSelection = payload;
  return chrome.storage.local.set({ pendingSelection: payload }).catch(() => {});
}

function clearPendingSelection() {
  pendingNativeSelection = null;
  return chrome.storage.local.remove("pendingSelection").catch(() => {});
}

function openNativeSidePanelSync(tab) {
  if (!chrome.sidePanel?.open || !tab) {
    return Promise.reject(new Error("sidePanel.open unavailable"));
  }
  if (typeof tab.windowId === "number") {
    return chrome.sidePanel.open({ windowId: tab.windowId });
  }
  if (typeof tab.id === "number") {
    return chrome.sidePanel.open({ tabId: tab.id });
  }
  return Promise.reject(new Error("no tab or windowId"));
}

function fallbackOpenDrawer(tabId, payload) {
  if (typeof tabId !== "number") return;
  try {
    chrome.tabs.sendMessage(
      tabId,
      payload
        ? { type: "OPEN_DRAWER_WITH_SELECTION", payload }
        : { type: "TOGGLE_DRAWER" },
      () => {
        void chrome.runtime.lastError;
      }
    );
  } catch {
    // 浏览器内置页不允许注入 content script
  }
}

ensureSidePanelBehavior();

chrome.runtime.onInstalled.addListener(() => {
  ensureSidePanelBehavior();
  registerContextMenus();
});

chrome.runtime.onStartup.addListener(() => {
  ensureSidePanelBehavior();
  registerContextMenus();
});

// 兼容兜底：若浏览器未接管 openPanelOnActionClick，则手动打开原生侧边栏或页内抽屉
chrome.action.onClicked.addListener((tab) => {
  openNativeSidePanelSync(tab).catch(() => {
    fallbackOpenDrawer(tab?.id, null);
  });
});

// 右键菜单划词解答：优先开原生侧边栏，若被浏览器策略拒绝则自动开页内抽屉
chrome.contextMenus.onClicked.addListener((info, tab) => {
  if (info.menuItemId !== "sparkecho-ask" || !info.selectionText) return;
  const payload = normalizeSelection({
    selectedText: info.selectionText,
    sourceUrl: info.pageUrl || tab?.url || "",
    pageTitle: tab?.title || "",
  });
  if (!payload.selectedText) return;

  const openPromise = openNativeSidePanelSync(tab);
  const pushed = pushToNativePanel(payload, tab?.windowId);
  if (!pushed) {
    savePendingSelection(payload);
  }
  openPromise.catch(() => {
    clearPendingSelection();
    fallbackOpenDrawer(tab?.id, payload);
  });
});

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (!msg || typeof msg !== "object") return false;

  if (msg.type === "OPEN_TAB" && msg.url) {
    chrome.tabs.create({ url: String(msg.url) }, () => {
      void chrome.runtime.lastError;
      sendResponse({ ok: true });
    });
    return true;
  }

  if (msg.type === "API_REQUEST" && msg.url) {
    handleApiRequest(msg)
      .then((result) => sendResponse(result))
      .catch((err) => sendResponse({ ok: false, status: 0, error: err?.message || "请求失败" }));
    return true;
  }

  return false;
});

async function handleApiRequest(msg) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), msg.timeoutMs || 15000);
  try {
    const res = await fetch(msg.url, {
      method: msg.method || "GET",
      headers: msg.headers || {},
      body: msg.body ?? undefined,
      signal: controller.signal,
    });
    const text = await res.text();
    let data = null;
    try {
      data = text ? JSON.parse(text) : null;
    } catch {
      data = text;
    }
    return { ok: res.ok, status: res.status, data };
  } catch (err) {
    const isAbort = err?.name === "AbortError";
    return {
      ok: false,
      status: 0,
      error: isAbort
        ? "请求超时，请检查后端服务状态"
        : `无法连接后端（${msg.url}），请确认 SparkEcho 后端已启动`,
    };
  } finally {
    clearTimeout(timeout);
  }
}

chrome.runtime.onConnect.addListener((port) => {
  if (port.name === "sparkecho-native-panel") {
    const entry = { port, windowId: null };
    nativePanels.add(entry);

    port.onMessage.addListener((msg) => {
      if (msg?.type === "HELLO") {
        if (typeof msg.windowId === "number") {
          entry.windowId = msg.windowId;
        }
        flushPendingSelectionToPort(port);
      }
    });

    port.onDisconnect.addListener(() => {
      nativePanels.delete(entry);
    });
    return;
  }

  if (port.name === "sparkecho-sse") {
    handleSsePort(port);
  }
});

async function flushPendingSelectionToPort(port) {
  if (pendingNativeSelection) {
    const payload = pendingNativeSelection;
    clearPendingSelection();
    try {
      port.postMessage({ type: "SELECTION", payload });
      return;
    } catch {
      return;
    }
  }
  try {
    const saved = await chrome.storage.local.get("pendingSelection");
    if (saved?.pendingSelection?.selectedText) {
      await chrome.storage.local.remove("pendingSelection");
      port.postMessage({ type: "SELECTION", payload: saved.pendingSelection });
    }
  } catch {
    // ignore
  }
}

function handleSsePort(port) {
  let controller = null;
  let disconnected = false;

  const safePost = (msg) => {
    if (disconnected) return;
    try {
      port.postMessage(msg);
    } catch {
      disconnected = true;
    }
  };

  port.onDisconnect.addListener(() => {
    disconnected = true;
    controller?.abort();
  });

  port.onMessage.addListener(async (msg) => {
    if (!msg) return;
    if (msg.type === "ABORT") {
      controller?.abort();
      return;
    }
    if (msg.type !== "START") return;

    controller?.abort();
    controller = new AbortController();

    try {
      const res = await fetch(msg.url, {
        method: "POST",
        headers: msg.headers || {},
        body: msg.body,
        signal: controller.signal,
      });

      if (!res.ok) {
        let detail = "";
        try {
          detail = (await res.text()).slice(0, 200);
        } catch {
          // ignore
        }
        safePost({
          type: "ERROR",
          message: `HTTP ${res.status}${detail ? `：${detail}` : "（请确认本地 SparkEcho 后端已启动）"}`,
        });
        return;
      }

      if (!res.body) {
        safePost({ type: "ERROR", message: "后端未返回流式响应体" });
        return;
      }

      const reader = res.body.getReader();
      const decoder = new TextDecoder("utf-8");
      let buffer = "";

      while (!disconnected) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const frames = buffer.split(/\r?\n\r?\n/);
        buffer = frames.pop() || "";
        for (const frame of frames) {
          if (frame.trim()) safePost({ type: "FRAME", frame });
        }
      }

      buffer += decoder.decode();
      if (!disconnected && buffer.trim()) {
        safePost({ type: "FRAME", frame: buffer });
      }
      safePost({ type: "END" });
    } catch (err) {
      if (err?.name === "AbortError") {
        safePost({ type: "ABORTED" });
      } else {
        safePost({
          type: "ERROR",
          message: `无法连接后端（${msg.url}），请确认本地 SparkEcho 服务已启动`,
        });
      }
    }
  });
}
