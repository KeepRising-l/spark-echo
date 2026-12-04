// SparkEcho 侧边伴学前端（同时运行于 Chrome/Edge 原生 Side Panel 与页内抽屉 iframe）
// 所有网络请求与 SSE 流均通过 background.js 代理，彻底规避 HTTPS 网页内嵌抽屉的 CORS / Mixed Content / PNA 限制。
const isDrawerMode = new URLSearchParams(window.location.search).get("mode") === "drawer";

const state = {
  apiBase: "http://localhost:8080",
  userId: "1",
  sessionId: null,
  selectedText: "",
  sourceUrl: "",
  streaming: false,
  ssePort: null,
};

const $ = (id) => document.getElementById(id);
const panelRoot = $("panelRoot");
const chatList = $("chatList");
const emptyHint = $("emptyHint");
const selectionCard = $("selectionCard");
const selectionPreview = $("selectionPreview");
const questionInput = $("questionInput");
const sendBtn = $("sendBtn");
const stopBtn = $("stopBtn");
const sessionHint = $("sessionHint");
const settingsBar = $("settingsBar");
const apiBaseInput = $("apiBaseInput");
const uidInput = $("uidInput");
const toastBar = $("toastBar");
const statusDot = $("statusDot");

if (isDrawerMode) {
  panelRoot.classList.add("drawer-mode");
}

function escapeHtml(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function renderMarkdown(raw) {
  if (!raw) return "";
  const blocks = [];
  let text = raw.replace(/```(\w*)\n?([\s\S]*?)```/g, (_, _lang, code) => {
    const idx = blocks.length;
    blocks.push(`<pre><code>${escapeHtml(code.trimEnd())}</code></pre>`);
    return `@@CB_${idx}@@`;
  });
  text = escapeHtml(text)
    .replace(/`([^`\n]+)`/g, "<code>$1</code>")
    .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");

  const out = [];
  let inUl = false;
  let inOl = false;
  const close = () => {
    if (inUl) { out.push("</ul>"); inUl = false; }
    if (inOl) { out.push("</ol>"); inOl = false; }
  };
  for (const line of text.split("\n")) {
    const t = line.trim();
    if (!t) { close(); continue; }
    if (/^@@CB_\d+@@$/.test(t)) { close(); out.push(t); continue; }
    if (t.startsWith("### ")) { close(); out.push(`<h3>${t.slice(4)}</h3>`); continue; }
    if (t.startsWith("## "))  { close(); out.push(`<h2>${t.slice(3)}</h2>`); continue; }
    if (t.startsWith("# "))   { close(); out.push(`<h1>${t.slice(2)}</h1>`); continue; }
    if (/^[-*]\s+/.test(t)) {
      if (inOl) { out.push("</ol>"); inOl = false; }
      if (!inUl) { out.push("<ul>"); inUl = true; }
      out.push(`<li>${t.replace(/^[-*]\s+/, "")}</li>`);
      continue;
    }
    if (/^\d+\.\s+/.test(t)) {
      if (inUl) { out.push("</ul>"); inUl = false; }
      if (!inOl) { out.push("<ol>"); inOl = true; }
      out.push(`<li>${t.replace(/^\d+\.\s+/, "")}</li>`);
      continue;
    }
    close();
    out.push(`<p>${t}</p>`);
  }
  close();
  let html = out.join("");
  // 用回调函数替换，避免代码块里的 $$ / $& 被 String.replace 错误解析
  blocks.forEach((b, i) => {
    html = html.replace(`@@CB_${i}@@`, () => b);
  });
  return html;
}

let toastTimer = null;
function showToast(msg, durationMs = 3500) {
  toastBar.textContent = msg;
  toastBar.classList.add("visible");
  if (toastTimer) clearTimeout(toastTimer);
  if (durationMs > 0) {
    toastTimer = setTimeout(() => toastBar.classList.remove("visible"), durationMs);
  }
}

function sendBgMessage(payload) {
  return new Promise((resolve) => {
    try {
      chrome.runtime.sendMessage(payload, (resp) => {
        if (chrome.runtime.lastError) {
          resolve({ ok: false, error: chrome.runtime.lastError.message });
          return;
        }
        resolve(resp || { ok: false, error: "无响应" });
      });
    } catch (err) {
      resolve({ ok: false, error: err?.message || "插件通道不可用" });
    }
  });
}

async function checkBackendHealth(showFeedback = false) {
  statusDot.className = "status-dot";
  statusDot.title = "正在检测后端状态...";
  const resp = await sendBgMessage({
    type: "API_REQUEST",
    url: `${state.apiBase}/api/health`,
    method: "GET",
    timeoutMs: 4000,
  });
  if (resp?.ok) {
    statusDot.className = "status-dot ok";
    statusDot.title = `后端已连接：${state.apiBase}（点击重新检测）`;
    if (showFeedback) showToast(`后端连接正常 ✓（${state.apiBase}）`, 2200);
  } else {
    statusDot.className = "status-dot err";
    statusDot.title = `后端未连接：${state.apiBase}（点击重试）`;
    if (showFeedback) showToast(resp?.error || `无法连接 ${state.apiBase}`, 4000);
  }
}

function abortCurrentStream() {
  if (state.ssePort) {
    try {
      state.ssePort.postMessage({ type: "ABORT" });
      state.ssePort.disconnect();
    } catch {
      // ignore
    }
    state.ssePort = null;
  }
  state.streaming = false;
  sendBtn.disabled = false;
  stopBtn.classList.remove("visible");
}

function applySelection(data) {
  if (!data || !data.selectedText) return;
  if (state.streaming) {
    abortCurrentStream();
  }
  // 捕获到新的划词时自动开启新会话，避免把不相关概念混进上一条会话
  state.sessionId = null;
  state.selectedText = data.selectedText;
  state.sourceUrl = data.sourceUrl || "";
  selectionPreview.textContent = state.selectedText;
  selectionCard.classList.add("visible");
  sessionHint.textContent = "新划词会话";
  questionInput.focus();
}

function clearSelection() {
  state.selectedText = "";
  state.sourceUrl = "";
  selectionPreview.textContent = "";
  selectionCard.classList.remove("visible");
}

function resetSession() {
  if (state.streaming) abortCurrentStream();
  state.sessionId = null;
  clearSelection();
  chatList.innerHTML = "";
  chatList.appendChild(emptyHint);
  sessionHint.textContent = "新会话";
  questionInput.focus();
}

function appendUserBubble(question, selected) {
  if (emptyHint.parentNode === chatList) chatList.removeChild(emptyHint);
  const wrap = document.createElement("div");
  wrap.className = "msg-user-wrap";
  const quote = selected ? `<div class="quote-box">${escapeHtml(selected)}</div>` : "";
  wrap.innerHTML = `<div class="msg-user">${quote}${escapeHtml(question)}</div>`;
  chatList.appendChild(wrap);
  chatList.scrollTop = chatList.scrollHeight;
}

function appendAssistantBlock() {
  const wrap = document.createElement("div");
  wrap.className = "msg-ai";
  wrap.innerHTML = `
    <div class="tool-stack"></div>
    <div class="md-content"></div>
    <div class="cited-bar"></div>
    <div class="err-box" style="display:none;"></div>
    <div class="meta-footer"></div>
  `;
  chatList.appendChild(wrap);
  const toolStack = wrap.querySelector(".tool-stack");
  const mdEl = wrap.querySelector(".md-content");
  const citedEl = wrap.querySelector(".cited-bar");
  const errEl = wrap.querySelector(".err-box");
  const footerEl = wrap.querySelector(".meta-footer");
  const toolMap = new Map();
  let fullText = "";

  return {
    appendDelta(piece) {
      fullText += piece;
      mdEl.innerHTML = renderMarkdown(fullText);
      chatList.scrollTop = chatList.scrollHeight;
    },
    upsertTool(tool, status, message) {
      let pill = toolMap.get(tool);
      if (!pill) {
        pill = document.createElement("div");
        pill.className = "tool-pill";
        toolStack.appendChild(pill);
        toolMap.set(tool, pill);
      }
      const label = message || (status === "done" ? "完成" : status === "error" ? "报错自纠" : "执行中");
      pill.innerHTML = `<span class="tool-dot ${escapeHtml(status)}"></span><code>${escapeHtml(tool)}</code><span>${escapeHtml(label)}</span>`;
      chatList.scrollTop = chatList.scrollHeight;
    },
    showCited(cards) {
      if (!cards?.length) return;
      citedEl.innerHTML = cards
        .map((c) => `<button type="button" class="cited-chip" data-title="${escapeHtml(c.title)}" title="点击结合此老盲区深讲">📌 ${escapeHtml(c.title)} · 已问 ${c.askCount} 次</button>`)
        .join("");
      citedEl.querySelectorAll(".cited-chip").forEach((chip) => {
        chip.addEventListener("click", () => {
          sendChat(`结合我的历史知识卡片《${chip.dataset.title}》，帮我把这次的问题和老盲区串起来讲透`);
        });
      });
      chatList.scrollTop = chatList.scrollHeight;
    },
    showError(msg) {
      errEl.style.display = "block";
      errEl.textContent = msg;
      chatList.scrollTop = chatList.scrollHeight;
    },
    setFooter(text) {
      footerEl.textContent = text;
    },
    hasText() {
      return fullText.length > 0;
    },
  };
}

function sendChat(overrideQuestion) {
  if (state.streaming) return;
  const question = (overrideQuestion ?? questionInput.value).trim();
  if (!question) return;

  const isFirst = state.sessionId === null;
  const attached = isFirst ? state.selectedText : "";
  const url = isFirst ? state.sourceUrl : "";

  appendUserBubble(question, attached);
  questionInput.value = "";
  if (isFirst) clearSelection();

  const view = appendAssistantBlock();
  state.streaming = true;
  sendBtn.disabled = true;
  stopBtn.classList.add("visible");

  let gotDone = false;
  let gotError = false;
  let finalized = false;

  const finish = () => {
    if (finalized) return;
    finalized = true;
    state.streaming = false;
    state.ssePort = null;
    sendBtn.disabled = false;
    stopBtn.classList.remove("visible");
  };

  let port;
  try {
    port = chrome.runtime.connect({ name: "sparkecho-sse" });
  } catch (err) {
    view.showError(err?.message || "插件通道断开，请刷新页面后重试");
    finish();
    return;
  }

  state.ssePort = port;

  port.onMessage.addListener((msg) => {
    if (!msg) return;
    if (msg.type === "FRAME") {
      const ev = handleFrame(msg.frame, view);
      if (ev === "done") gotDone = true;
      if (ev === "error") gotError = true;
    } else if (msg.type === "END") {
      if (!gotDone && !gotError && !view.hasText()) {
        view.showError("后端连接已结束但未返回内容，请检查后端日志");
      }
      try { port.disconnect(); } catch {}
      finish();
    } else if (msg.type === "ABORTED") {
      view.setFooter("已停止生成");
      try { port.disconnect(); } catch {}
      finish();
    } else if (msg.type === "ERROR") {
      gotError = true;
      view.showError(msg.message || "连接后端失败");
      statusDot.className = "status-dot err";
      try { port.disconnect(); } catch {}
      finish();
    }
  });

  port.onDisconnect.addListener(() => {
    if (!finalized && !gotDone && !gotError) {
      view.setFooter("连接已断开");
    }
    finish();
  });

  port.postMessage({
    type: "START",
    url: `${state.apiBase}/api/chat/stream`,
    headers: {
      "Content-Type": "application/json",
      "X-User-Id": state.userId,
    },
    body: JSON.stringify({
      sessionId: state.sessionId,
      selectedText: attached || null,
      sourceUrl: url || null,
      question,
    }),
  });
}

function handleFrame(frame, view) {
  let eventName = "message";
  const dataLines = [];
  for (const line of frame.split(/\r?\n/)) {
    if (line.startsWith("event:")) eventName = line.slice(6).trim();
    else if (line.startsWith("data:")) dataLines.push(line.slice(5).trim());
  }
  if (!dataLines.length) return null;
  let payload;
  try {
    payload = JSON.parse(dataLines.join("\n"));
  } catch {
    return null;
  }

  switch (eventName) {
    case "meta":
      if (payload.sessionId) {
        state.sessionId = payload.sessionId;
        sessionHint.textContent = `续聊 #${payload.sessionId}`;
      }
      statusDot.className = "status-dot ok";
      return "meta";
    case "tool_call":
      view.upsertTool(payload.tool || "tool", payload.status || "running", payload.message);
      return "tool_call";
    case "delta":
      if (payload.content) view.appendDelta(payload.content);
      return "delta";
    case "cited":
      view.showCited(payload.cards);
      return "cited";
    case "done": {
      const parts = [];
      if (payload.messageId) parts.push(`#${payload.messageId}`);
      parts.push(payload.cached ? "高频缓存" : `${payload.tokenUsage ?? 0} tokens`);
      if (payload.rounds) parts.push(`${payload.rounds} 轮`);
      if (payload.translationOnly) parts.push("纯翻译 · 不记入卡片");
      view.setFooter(parts.join(" · "));
      return "done";
    }
    case "error":
      view.showError(`[${payload.code || "ERROR"}] ${payload.message || "请求出错"}`);
      return "error";
    default:
      return eventName;
  }
}

async function triggerReview() {
  showToast("正在提交后台复盘任务...", 0);
  const resp = await sendBgMessage({
    type: "API_REQUEST",
    url: `${state.apiBase}/api/review/trigger`,
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-User-Id": state.userId,
    },
    body: JSON.stringify({}),
    timeoutMs: 12000,
  });
  if (!resp?.ok || resp?.data?.code !== "OK") {
    showToast("触发复盘失败：" + (resp?.data?.message || resp?.error || `HTTP ${resp?.status}`), 4500);
    return;
  }
  showToast(`复盘任务 #${resp.data.data.id} 已入队，稍后可在「看板」查看卡片与日报 ✓`, 4500);
}

async function loadSettings() {
  const saved = await chrome.storage.local.get(["apiBase", "userId"]);
  if (saved.apiBase) state.apiBase = saved.apiBase.replace(/\/$/, "");
  if (saved.userId) state.userId = String(saved.userId);
  apiBaseInput.value = state.apiBase;
  uidInput.value = state.userId;
}

// 原生侧边栏模式：向 background 注册在线连接；页内抽屉模式：与宿主 content.js 做 postMessage 握手
async function initChannel() {
  if (isDrawerMode) {
    window.addEventListener("message", (e) => {
      const data = e.data;
      if (data?.type === "SPARK_ECHO_SELECTION" && data.payload) {
        applySelection(data.payload);
      }
    });
    window.parent.postMessage({ type: "SPARK_ECHO_DRAWER_READY" }, "*");
    return;
  }

  let windowId = null;
  try {
    const win = await chrome.windows.getCurrent();
    if (typeof win?.id === "number") windowId = win.id;
  } catch {
    // 忽略不支持 windows.getCurrent 的情况
  }

  const nativePort = chrome.runtime.connect({ name: "sparkecho-native-panel" });
  nativePort.onMessage.addListener((msg) => {
    if (msg?.type === "SELECTION" && msg.payload) {
      applySelection(msg.payload);
    }
  });
  nativePort.postMessage({ type: "HELLO", windowId });
}

// 事件绑定（MV3 禁止内联 onclick）
$("newBtn").addEventListener("click", resetSession);
$("reviewBtn").addEventListener("click", triggerReview);
$("dashboardBtn").addEventListener("click", async () => {
  const resp = await sendBgMessage({ type: "OPEN_TAB", url: state.apiBase });
  if (!resp?.ok) window.open(state.apiBase, "_blank");
});
$("settingsBtn").addEventListener("click", () => settingsBar.classList.toggle("open"));
$("closeDrawerBtn").addEventListener("click", () => {
  window.parent.postMessage({ type: "SPARK_ECHO_CLOSE_DRAWER" }, "*");
});
statusDot.addEventListener("click", () => checkBackendHealth(true));

$("saveSettingsBtn").addEventListener("click", async () => {
  const nextBase = (apiBaseInput.value.trim() || "http://localhost:8080").replace(/\/$/, "");
  const nextUid = String(Math.max(1, parseInt(uidInput.value, 10) || 1));

  // 若配置了非 localhost 的远程后端地址，按需向浏览器申请对应域名访问权限
  try {
    const parsed = new URL(nextBase);
    const isLocal = parsed.hostname === "localhost" || parsed.hostname === "127.0.0.1";
    if (!isLocal && chrome.permissions?.request) {
      const granted = await chrome.permissions.request({ origins: [`${parsed.origin}/*`] });
      if (!granted) {
        showToast("未授予该域名访问权限，请允许后重试", 3500);
        return;
      }
    }
  } catch {
    showToast("API 地址格式不正确，例如 http://localhost:8080", 3500);
    return;
  }

  state.apiBase = nextBase;
  state.userId = nextUid;
  await chrome.storage.local.set({ apiBase: state.apiBase, userId: state.userId });
  settingsBar.classList.remove("open");
  showToast(`已保存：${state.apiBase} (UID ${state.userId})`, 2500);
  checkBackendHealth(false);
});

$("clearSelectionBtn").addEventListener("click", clearSelection);
sendBtn.addEventListener("click", () => sendChat());
stopBtn.addEventListener("click", abortCurrentStream);

questionInput.addEventListener("keydown", (e) => {
  // 中文拼音输入法选词回车（isComposing / keyCode 229）不误提交
  if (e.key === "Enter" && !e.shiftKey && !e.isComposing && e.keyCode !== 229) {
    e.preventDefault();
    sendChat();
  }
});

document.querySelectorAll(".quick-chip").forEach((chip) => {
  chip.addEventListener("click", () => sendChat(chip.dataset.q));
});

(async () => {
  await loadSettings();
  await initChannel();
  checkBackendHealth(false);
})();
