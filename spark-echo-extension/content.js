// SparkEcho 划词浮标 + 零 iframe 原生 Shadow DOM 伴学抽屉（兼容 Chrome / Microsoft Edge）
// 设计要点：
// 1. 不使用 iframe：彻底规避 GitHub 等站点的 CSP frame-src 拦截、空白加载与跨帧握手竞态。
// 2. 点击 ✦ SparkEcho 浮标时同步 0ms 滑出右侧伴学抽屉，并通过 background.js 代理 SSE 流。
// 3. 兼容普通网页选区、GitHub 代码浏览页只读 textarea（aria-readonly / read-only-cursor-text-area）与 Shadow DOM。
(() => {
  if (window.__sparkEchoInjected) return;
  window.__sparkEchoInjected = true;

  const host = document.createElement("div");
  host.id = "spark-echo-floating-host";
  host.style.cssText = "position:fixed;top:0;left:0;z-index:2147483647;";
  const shadow = host.attachShadow({ mode: "open" });

  const style = document.createElement("style");
  style.textContent = `
    :host {
      all: initial;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
    }
    * { box-sizing: border-box; margin: 0; padding: 0; }

    /* 划词浮标 */
    .spark-btn {
      position: fixed;
      display: none;
      align-items: center;
      gap: 5px;
      padding: 6px 12px;
      border-radius: 999px;
      border: 1px solid rgba(217, 119, 87, 0.45);
      background: #FAF9F5;
      color: #1E1D1A;
      font-family: inherit;
      font-size: 12.5px;
      font-weight: 600;
      line-height: 1;
      cursor: pointer;
      user-select: none;
      box-shadow: 0 6px 18px rgba(30, 29, 26, 0.2), 0 1px 3px rgba(30, 29, 26, 0.08);
      transition: transform 0.12s ease, background 0.12s ease, border-color 0.12s ease;
    }
    .spark-btn:hover {
      background: #D97757;
      border-color: #D97757;
      color: #FFFFFF;
      transform: translateY(-1px);
    }
    .spark-dot { color: #D97757; font-size: 13px; }
    .spark-btn:hover .spark-dot { color: #FFFFFF; }

    /* 右侧伴学抽屉（零 iframe，纯 Shadow DOM） */
    .drawer {
      position: fixed;
      top: 12px;
      right: 12px;
      bottom: 12px;
      width: 420px;
      max-width: calc(100vw - 24px);
      background: #FAF9F5;
      color: #1E1D1A;
      border: 1px solid #D6D1C4;
      border-radius: 14px;
      box-shadow: 0 18px 50px rgba(30, 29, 26, 0.26);
      display: none;
      flex-direction: column;
      overflow: hidden;
      font-size: 13.5px;
      line-height: 1.62;
      text-align: left;
    }
    .drawer.open { display: flex; }

    .topbar {
      padding: 9px 10px;
      border-bottom: 1px solid #E5E1D6;
      background: #F4F2EA;
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 6px;
      flex-shrink: 0;
    }
    .brand {
      display: flex;
      align-items: center;
      gap: 6px;
      font-weight: 600;
      font-size: 13px;
      white-space: nowrap;
    }
    .brand-mark {
      width: 21px;
      height: 21px;
      border-radius: 6px;
      background: #D97757;
      color: #FFFFFF;
      display: grid;
      place-items: center;
      font-size: 11.5px;
    }
    .status-dot {
      width: 7px;
      height: 7px;
      border-radius: 50%;
      background: #8E8A7E;
      cursor: pointer;
    }
    .status-dot.ok { background: #2E7D52; }
    .status-dot.err { background: #C44536; }

    .top-actions {
      display: flex;
      align-items: center;
      gap: 4px;
      flex-shrink: 0;
    }
    .btn-mini {
      height: 25px;
      padding: 0 7px;
      border-radius: 7px;
      border: 1px solid #D6D1C4;
      background: #FFFFFF;
      color: #5E5B52;
      font-family: inherit;
      font-size: 11.5px;
      cursor: pointer;
      white-space: nowrap;
    }
    .btn-mini:hover { border-color: #D97757; color: #1E1D1A; }
    .btn-mini.accent {
      background: rgba(217, 119, 87, 0.11);
      border-color: rgba(217, 119, 87, 0.30);
      color: #9C4326;
    }

    .settings-bar {
      display: none;
      padding: 8px 10px;
      border-bottom: 1px solid #E5E1D6;
      background: #F7F5EE;
      gap: 6px;
      align-items: center;
      font-size: 11.5px;
      flex-shrink: 0;
    }
    .settings-bar.open { display: flex; }
    .settings-bar input {
      border: 1px solid #D6D1C4;
      border-radius: 6px;
      padding: 3px 6px;
      background: #FFFFFF;
      color: #1E1D1A;
      font-family: "JetBrains Mono", Consolas, monospace;
      font-size: 11.5px;
      outline: none;
    }
    .settings-bar input.url { flex: 1; min-width: 110px; }
    .settings-bar input.uid { width: 44px; text-align: center; }

    .toast-bar {
      display: none;
      padding: 6px 10px;
      font-size: 12px;
      background: rgba(217, 119, 87, 0.12);
      color: #9C4326;
      border-bottom: 1px solid rgba(217, 119, 87, 0.3);
      flex-shrink: 0;
    }
    .toast-bar.visible { display: block; }

    .chat-list {
      flex: 1;
      overflow-y: auto;
      padding: 14px 12px;
      display: flex;
      flex-direction: column;
      gap: 14px;
    }
    .empty-hint {
      margin-top: 8vh;
      text-align: center;
      color: #5E5B52;
      padding: 0 10px;
    }
    .empty-hint h2 {
      font-family: Georgia, "Noto Serif SC", serif;
      font-size: 17px;
      font-weight: 500;
      color: #1E1D1A;
      margin-bottom: 6px;
    }
    .empty-hint p { font-size: 12.5px; color: #8E8A7E; }

    .msg-user-wrap { display: flex; justify-content: flex-end; }
    .msg-user {
      max-width: 90%;
      background: #EFECE3;
      border: 1px solid #E5E1D6;
      border-radius: 14px 14px 4px 14px;
      padding: 9px 12px;
      font-size: 13px;
      white-space: pre-wrap;
      word-break: break-word;
    }
    .quote-box {
      border-left: 2px solid #D97757;
      background: rgba(255, 255, 255, 0.75);
      padding: 4px 8px;
      margin-bottom: 6px;
      border-radius: 0 6px 6px 0;
      font-size: 11.8px;
      color: #5E5B52;
      max-height: 84px;
      overflow-y: auto;
    }

    .msg-ai { display: flex; flex-direction: column; gap: 7px; }
    .tool-stack { display: flex; flex-direction: column; gap: 4px; }
    .tool-pill {
      display: inline-flex;
      align-items: center;
      gap: 6px;
      padding: 4px 8px;
      border-radius: 7px;
      background: #FFFFFF;
      border: 1px solid #E5E1D6;
      font-size: 11.5px;
      color: #5E5B52;
      width: fit-content;
    }
    .tool-dot { width: 7px; height: 7px; border-radius: 50%; }
    .tool-dot.running { background: #D97757; animation: se-pulse 1.1s infinite; }
    .tool-dot.done { background: #2E7D52; }
    .tool-dot.error, .tool-dot.stopped { background: #C44536; }
    @keyframes se-pulse { 0%,100% { opacity: 0.35; } 50% { opacity: 1; } }

    .md-content { font-size: 13.5px; line-height: 1.66; word-break: break-word; }
    .md-content p { margin-bottom: 8px; }
    .md-content p:last-child { margin-bottom: 0; }
    .md-content h1, .md-content h2, .md-content h3 {
      font-family: Georgia, "Noto Serif SC", serif;
      font-weight: 600;
      margin: 10px 0 4px;
    }
    .md-content h1 { font-size: 16px; }
    .md-content h2 { font-size: 15px; }
    .md-content h3 { font-size: 14px; }
    .md-content ul, .md-content ol { padding-left: 18px; margin: 4px 0 8px; }
    .md-content code {
      font-family: "JetBrains Mono", Consolas, monospace;
      font-size: 12px;
      background: #F3F0E7;
      padding: 1px 4px;
      border-radius: 4px;
    }
    .md-content pre {
      background: #1E1D1B;
      color: #F2EFE7;
      padding: 9px 11px;
      border-radius: 8px;
      overflow-x: auto;
      margin: 8px 0;
      font-size: 11.8px;
    }
    .md-content pre code { background: transparent; padding: 0; color: inherit; }

    .cited-bar { display: flex; flex-wrap: wrap; gap: 5px; }
    .cited-chip {
      font-size: 11.5px;
      padding: 2px 8px;
      border-radius: 999px;
      background: rgba(217, 119, 87, 0.11);
      border: 1px solid rgba(217, 119, 87, 0.30);
      color: #9C4326;
      cursor: pointer;
    }
    .cited-chip:hover { background: rgba(217, 119, 87, 0.22); }
    .err-box {
      padding: 7px 10px;
      border-radius: 8px;
      background: rgba(196, 69, 54, 0.1);
      color: #C44536;
      font-size: 12px;
    }
    .meta-footer { font-family: "JetBrains Mono", Consolas, monospace; font-size: 11px; color: #8E8A7E; }

    .composer-wrap {
      padding: 8px 10px 10px;
      border-top: 1px solid #E5E1D6;
      background: #FAF9F5;
      flex-shrink: 0;
    }
    .selection-card {
      display: none;
      margin-bottom: 8px;
      padding: 7px 9px;
      border-radius: 9px;
      background: #F4F1E8;
      border: 1px solid rgba(217, 119, 87, 0.30);
      font-size: 12px;
    }
    .selection-card.visible { display: block; }
    .selection-head {
      display: flex;
      justify-content: space-between;
      align-items: center;
      margin-bottom: 4px;
      color: #D97757;
      font-weight: 600;
      font-size: 11px;
    }
    .selection-clear {
      border: none;
      background: none;
      color: #8E8A7E;
      cursor: pointer;
      font-size: 11px;
    }
    .selection-text {
      color: #5E5B52;
      max-height: 70px;
      overflow-y: auto;
      white-space: pre-wrap;
      word-break: break-word;
    }
    .quick-chips {
      display: flex;
      flex-wrap: wrap;
      gap: 5px;
      margin-top: 6px;
    }
    .quick-chip {
      border: 1px solid #D6D1C4;
      background: #FFFFFF;
      color: #5E5B52;
      font-family: inherit;
      font-size: 11.5px;
      padding: 2px 8px;
      border-radius: 999px;
      cursor: pointer;
    }
    .quick-chip:hover { border-color: #D97757; color: #D97757; }

    .composer {
      background: #FFFFFF;
      border: 1px solid #D6D1C4;
      border-radius: 12px;
      padding: 8px 10px;
    }
    .composer:focus-within { border-color: #D97757; }
    .composer textarea {
      width: 100%;
      border: none;
      outline: none;
      resize: none;
      font-family: inherit;
      font-size: 13.5px;
      line-height: 1.5;
      max-height: 120px;
      background: transparent;
      color: #1E1D1A;
    }
    .composer-bar {
      margin-top: 6px;
      display: flex;
      justify-content: space-between;
      align-items: center;
    }
    .hint { font-size: 11px; color: #8E8A7E; }
    .send-btn {
      height: 28px;
      padding: 0 11px;
      border: none;
      border-radius: 7px;
      background: #D97757;
      color: #FFFFFF;
      font-family: inherit;
      font-size: 12.5px;
      font-weight: 500;
      cursor: pointer;
    }
    .send-btn:hover { background: #C46344; }
    .send-btn:disabled { opacity: 0.5; cursor: not-allowed; }
    .stop-btn {
      display: none;
      height: 28px;
      padding: 0 9px;
      border-radius: 7px;
      border: 1px solid #D6D1C4;
      background: #FFFFFF;
      color: #1E1D1A;
      font-family: inherit;
      font-size: 12px;
      cursor: pointer;
    }
    .stop-btn.visible { display: inline-block; }
  `;

  const btn = document.createElement("button");
  btn.type = "button";
  btn.className = "spark-btn";
  btn.innerHTML = `<span class="spark-dot">✦</span><span>SparkEcho</span>`;

  const drawer = document.createElement("aside");
  drawer.className = "drawer";
  drawer.innerHTML = `
    <header class="topbar">
      <div class="brand">
        <span class="brand-mark">✦</span>
        <span>SparkEcho</span>
        <span class="status-dot" data-id="statusDot" title="点击检测后端连通性"></span>
      </div>
      <div class="top-actions">
        <button type="button" class="btn-mini" data-id="newBtn" title="开启新会话">+ 新会话</button>
        <button type="button" class="btn-mini accent" data-id="reviewBtn" title="触发后台异步复盘">⚡ 复盘</button>
        <button type="button" class="btn-mini" data-id="dashboardBtn" title="打开完整卡片与日报看板">↗ 看板</button>
        <button type="button" class="btn-mini" data-id="settingsBtn" title="后端地址与 UID 设置">⚙</button>
        <button type="button" class="btn-mini" data-id="closeBtn" title="关闭抽屉 (Esc)">✕</button>
      </div>
    </header>
    <div class="settings-bar" data-id="settingsBar">
      <span>API</span>
      <input class="url" data-id="apiBaseInput" value="http://localhost:8080" />
      <span>UID</span>
      <input class="uid" data-id="uidInput" type="number" min="1" value="1" />
      <button type="button" class="btn-mini" data-id="saveSettingsBtn">保存</button>
    </div>
    <div class="toast-bar" data-id="toastBar"></div>
    <main class="chat-list" data-id="chatList">
      <div class="empty-hint" data-id="emptyHint">
        <h2>划词即问 · 自动复盘</h2>
        <p>已捕获的网页原文会显示在下方，点击快捷芯片或输入问题即可流式解答并串联个人历史盲区卡片。</p>
      </div>
    </main>
    <footer class="composer-wrap">
      <div class="selection-card" data-id="selectionCard">
        <div class="selection-head">
          <span>已捕获划选原文</span>
          <button type="button" class="selection-clear" data-id="clearSelectionBtn">✕ 清除</button>
        </div>
        <div class="selection-text" data-id="selectionPreview"></div>
        <div class="quick-chips">
          <button type="button" class="quick-chip" data-q="翻译成中文">翻译成中文</button>
          <button type="button" class="quick-chip" data-q="用大白话讲透这段内容的核心原理和易错点">讲透原理</button>
          <button type="button" class="quick-chip" data-q="结合实际 Java/后端工程场景举个例子说明">举个实战例子</button>
          <button type="button" class="quick-chip" data-q="查一下我历史知识卡片里有没有相关老盲区，帮我串起来讲">串讲历史盲区</button>
        </div>
      </div>
      <div class="composer">
        <textarea data-id="questionInput" rows="2" placeholder="输入问题直接提问或追问（Enter 发送）..."></textarea>
        <div class="composer-bar">
          <span class="hint" data-id="sessionHint">新会话</span>
          <div style="display:flex;gap:6px;">
            <button type="button" class="stop-btn" data-id="stopBtn">停止</button>
            <button type="button" class="send-btn" data-id="sendBtn">发送 ↑</button>
          </div>
        </div>
      </div>
    </footer>
  `;

  shadow.appendChild(style);
  shadow.appendChild(btn);
  shadow.appendChild(drawer);

  function ensureHostMounted() {
    if (!host.isConnected && document.documentElement) {
      document.documentElement.appendChild(host);
    }
  }
  ensureHostMounted();

  const q = (id) => drawer.querySelector(`[data-id="${id}"]`);
  const statusDot = q("statusDot");
  const settingsBar = q("settingsBar");
  const apiBaseInput = q("apiBaseInput");
  const uidInput = q("uidInput");
  const toastBar = q("toastBar");
  const chatList = q("chatList");
  const emptyHint = q("emptyHint");
  const selectionCard = q("selectionCard");
  const selectionPreview = q("selectionPreview");
  const questionInput = q("questionInput");
  const sessionHint = q("sessionHint");
  const sendBtn = q("sendBtn");
  const stopBtn = q("stopBtn");

  const state = {
    apiBase: "http://localhost:8080",
    userId: "1",
    sessionId: null,
    selectedText: "",
    sourceUrl: "",
    streaming: false,
    ssePort: null,
    settingsLoaded: false,
  };

  let currentSelection = "";
  let mouseDownPos = null;
  let selectionTimer = null;
  let toastTimer = null;

  function isRuntimeAlive() {
    return typeof chrome !== "undefined" && Boolean(chrome.runtime && chrome.runtime.id);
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
    blocks.forEach((b, i) => {
      html = html.replace(`@@CB_${i}@@`, () => b);
    });
    return html;
  }

  function showToast(msg, durationMs = 3800) {
    toastBar.textContent = msg;
    toastBar.classList.add("visible");
    if (toastTimer) clearTimeout(toastTimer);
    if (durationMs > 0) {
      toastTimer = setTimeout(() => toastBar.classList.remove("visible"), durationMs);
    }
  }

  function sendBgMessage(payload) {
    return new Promise((resolve) => {
      if (!isRuntimeAlive()) {
        resolve({ ok: false, error: "插件刚刚已更新，请按 F5 刷新当前网页后再试" });
        return;
      }
      try {
        chrome.runtime.sendMessage(payload, (resp) => {
          if (chrome.runtime.lastError) {
            resolve({ ok: false, error: chrome.runtime.lastError.message });
            return;
          }
          resolve(resp || { ok: false, error: "后台无响应" });
        });
      } catch (err) {
        resolve({ ok: false, error: err?.message || "插件通道不可用，请按 F5 刷新页面" });
      }
    });
  }

  async function loadSettingsOnce() {
    if (state.settingsLoaded || !isRuntimeAlive()) return;
    state.settingsLoaded = true;
    try {
      const saved = await chrome.storage.local.get(["apiBase", "userId"]);
      if (saved?.apiBase) state.apiBase = String(saved.apiBase).replace(/\/$/, "");
      if (saved?.userId) state.userId = String(saved.userId);
      apiBaseInput.value = state.apiBase;
      uidInput.value = state.userId;
    } catch {
      // ignore
    }
  }

  async function checkBackendHealth(showFeedback = false) {
    if (!isRuntimeAlive()) {
      statusDot.className = "status-dot err";
      showToast("插件刚刚已重载，请按 F5 刷新当前网页即可恢复连接。", 0);
      return;
    }
    statusDot.className = "status-dot";
    const resp = await sendBgMessage({
      type: "API_REQUEST",
      url: `${state.apiBase}/api/health`,
      method: "GET",
      timeoutMs: 4000,
    });
    if (resp?.ok) {
      statusDot.className = "status-dot ok";
      statusDot.title = `后端已连接：${state.apiBase}`;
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

  function clearSelection() {
    state.selectedText = "";
    state.sourceUrl = "";
    selectionPreview.textContent = "";
    selectionCard.classList.remove("visible");
  }

  function applySelection(payload) {
    if (!payload || !payload.selectedText) return;
    if (state.streaming) abortCurrentStream();
    state.sessionId = null;
    state.selectedText = payload.selectedText;
    state.sourceUrl = payload.sourceUrl || window.location.href;
    selectionPreview.textContent = state.selectedText;
    selectionCard.classList.add("visible");
    sessionHint.textContent = "新划词会话";
  }

  function openDrawer(payload) {
    ensureHostMounted();
    if (payload && payload.selectedText) {
      applySelection(payload);
    }
    drawer.classList.add("open");
    loadSettingsOnce().then(() => checkBackendHealth(false));
    setTimeout(() => questionInput.focus(), 20);
  }

  function closeDrawer() {
    drawer.classList.remove("open");
  }

  function hideBtn() {
    btn.style.display = "none";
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
    if (!isRuntimeAlive()) {
      view.showError("插件刚刚已重载，请按 F5 刷新当前网页后再提问。");
      return;
    }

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
      view.showError(err?.message || "插件通道已断开，请按 F5 刷新网页后重试");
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

  // 防止在抽屉内打字时触发 GitHub / B 站 / Notion 的网页快捷键
  for (const evt of ["keydown", "keypress", "keyup"]) {
    drawer.addEventListener(evt, (e) => {
      if (e.key !== "Escape") e.stopPropagation();
    });
  }

  // 抽屉按钮事件绑定
  q("closeBtn").addEventListener("click", closeDrawer);
  q("newBtn").addEventListener("click", () => {
    if (state.streaming) abortCurrentStream();
    state.sessionId = null;
    clearSelection();
    chatList.innerHTML = "";
    chatList.appendChild(emptyHint);
    sessionHint.textContent = "新会话";
    questionInput.focus();
  });
  q("reviewBtn").addEventListener("click", async () => {
    showToast("正在提交后台复盘任务...", 0);
    const resp = await sendBgMessage({
      type: "API_REQUEST",
      url: `${state.apiBase}/api/review/trigger`,
      method: "POST",
      headers: { "Content-Type": "application/json", "X-User-Id": state.userId },
      body: JSON.stringify({}),
      timeoutMs: 12000,
    });
    if (!resp?.ok || resp?.data?.code !== "OK") {
      showToast("触发复盘失败：" + (resp?.data?.message || resp?.error || `HTTP ${resp?.status}`), 4500);
      return;
    }
    showToast(`复盘任务 #${resp.data.data.id} 已入队，稍后可在「看板」查看 ✓`, 4500);
  });
  q("dashboardBtn").addEventListener("click", async () => {
    const resp = await sendBgMessage({ type: "OPEN_TAB", url: state.apiBase });
    if (!resp?.ok) window.open(state.apiBase, "_blank");
  });
  q("settingsBtn").addEventListener("click", () => settingsBar.classList.toggle("open"));
  q("saveSettingsBtn").addEventListener("click", async () => {
    const nextBase = (apiBaseInput.value.trim() || "http://localhost:8080").replace(/\/$/, "");
    const nextUid = String(Math.max(1, parseInt(uidInput.value, 10) || 1));
    state.apiBase = nextBase;
    state.userId = nextUid;
    if (isRuntimeAlive()) {
      await chrome.storage.local.set({ apiBase: state.apiBase, userId: state.userId }).catch(() => {});
    }
    settingsBar.classList.remove("open");
    showToast(`已保存：${state.apiBase} (UID ${state.userId})`, 2500);
    checkBackendHealth(false);
  });
  statusDot.addEventListener("click", () => checkBackendHealth(true));
  q("clearSelectionBtn").addEventListener("click", clearSelection);
  sendBtn.addEventListener("click", () => sendChat());
  stopBtn.addEventListener("click", abortCurrentStream);
  questionInput.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && !e.shiftKey && !e.isComposing && e.keyCode !== 229) {
      e.preventDefault();
      sendChat();
    }
  });
  drawer.querySelectorAll(".quick-chip").forEach((chip) => {
    chip.addEventListener("click", () => sendChat(chip.dataset.q));
  });

  // ===== 选区识别逻辑（兼容普通网页、GitHub 只读代码视图、Shadow DOM） =====
  function asElement(node) {
    if (!node) return null;
    return node.nodeType === 1 ? node : node.parentElement || null;
  }

  function isReadOnlyTextControl(el) {
    if (!el || (el.tagName !== "TEXTAREA" && el.tagName !== "INPUT")) return false;
    if (el.readOnly || el.disabled) return true;
    if (el.getAttribute("aria-readonly") === "true") return true;
    if (el.id === "read-only-cursor-text-area") return true;
    if (el.dataset?.testid === "read-only-cursor-text-area") return true;
    return false;
  }

  function isEditableTarget(node) {
    const el = asElement(node);
    if (!el) return false;
    if (el.tagName === "INPUT" || el.tagName === "TEXTAREA") {
      return !isReadOnlyTextControl(el);
    }
    if (el.isContentEditable) return true;
    return Boolean(el.closest?.('[contenteditable="true"], [contenteditable=""]'));
  }

  function readFromReadOnlyControl(el) {
    if (!isReadOnlyTextControl(el)) return "";
    const start = el.selectionStart;
    const end = el.selectionEnd;
    if (typeof start === "number" && typeof end === "number" && end > start) {
      return String(el.value || "").slice(start, end).trim();
    }
    return "";
  }

  function readSelectedText(eventTarget) {
    const sel = window.getSelection?.();
    const winText = sel ? sel.toString().trim() : "";
    if (winText.length >= 2) return winText;

    const targetEl = asElement(eventTarget);
    const fromTarget = readFromReadOnlyControl(targetEl);
    if (fromTarget.length >= 2) return fromTarget;

    const fromActive = readFromReadOnlyControl(document.activeElement);
    if (fromActive.length >= 2) return fromActive;

    if (
      targetEl &&
      targetEl.closest?.(
        ".react-code-lines, .react-code-file-contents, .react-blob-print-hide, #read-only-cursor-text-area, [data-testid='read-only-cursor-text-area']"
      )
    ) {
      const ghArea =
        document.getElementById("read-only-cursor-text-area") ||
        document.querySelector('[data-testid="read-only-cursor-text-area"]');
      const fromGh = readFromReadOnlyControl(ghArea);
      if (fromGh.length >= 2) return fromGh;
    }

    if (targetEl?.shadowRoot && typeof targetEl.shadowRoot.getSelection === "function") {
      const shadowText = targetEl.shadowRoot.getSelection()?.toString().trim() || "";
      if (shadowText.length >= 2) return shadowText;
    }

    return "";
  }

  function computePillPosition(fallbackX, fallbackY) {
    let anchorX = fallbackX + 12;
    let anchorY = fallbackY + 14;
    let topFallback = fallbackY - 42;

    const sel = window.getSelection?.();
    if (sel && sel.rangeCount > 0 && sel.toString().trim().length >= 2) {
      const rect = sel.getRangeAt(0).getBoundingClientRect();
      if (rect && (rect.width > 0 || rect.height > 0)) {
        anchorX = Math.min(rect.right + 6, fallbackX + 16);
        anchorY = rect.bottom + 10;
        topFallback = rect.top - 42;
      }
    }

    // 优先放在选区右下方，避开 Edge 自带顶部划词菜单
    let y = anchorY;
    if (y > window.innerHeight - 48) y = topFallback;
    const x = Math.min(window.innerWidth - 136, Math.max(12, anchorX));
    y = Math.min(window.innerHeight - 44, Math.max(12, y));
    return { x, y };
  }

  function scheduleSelectionCheck(target, clientX, clientY) {
    if (selectionTimer) clearTimeout(selectionTimer);
    selectionTimer = setTimeout(() => {
      const text = readSelectedText(target);
      if (text.length < 2) {
        hideBtn();
        return;
      }
      currentSelection = text.slice(0, 2000);
      ensureHostMounted();
      const { x, y } = computePillPosition(clientX, clientY);
      btn.style.left = `${x}px`;
      btn.style.top = `${y}px`;
      btn.style.display = "inline-flex";
    }, 45);
  }

  window.addEventListener(
    "mousedown",
    (e) => {
      if (e.composedPath().includes(host)) return;
      hideBtn();
      if (e.button === 0) {
        mouseDownPos = { x: e.clientX, y: e.clientY };
      } else {
        mouseDownPos = null;
      }
    },
    true
  );

  window.addEventListener(
    "mouseup",
    (e) => {
      if (e.button !== 0) return;
      if (e.composedPath().includes(host)) return;
      if (isEditableTarget(e.target)) return;

      const dragDist = mouseDownPos
        ? Math.hypot(e.clientX - mouseDownPos.x, e.clientY - mouseDownPos.y)
        : 999;
      mouseDownPos = null;
      if (dragDist < 4 && e.detail < 2 && !e.shiftKey) return;
      scheduleSelectionCheck(e.target, e.clientX, e.clientY);
    },
    true
  );

  window.addEventListener(
    "keydown",
    (e) => {
      if (e.key === "Escape") {
        hideBtn();
        closeDrawer();
      }
    },
    true
  );

  // 点击浮标：同步 0ms 直接拉出右侧原生 Shadow DOM 抽屉（无 iframe / 无消息竞态）
  btn.addEventListener("mousedown", (e) => {
    e.preventDefault();
    e.stopPropagation();
  });

  btn.addEventListener("click", (e) => {
    e.preventDefault();
    e.stopPropagation();
    const textToSend = currentSelection || readSelectedText(document.activeElement);
    hideBtn();
    if (!textToSend) return;
    openDrawer({
      selectedText: textToSend,
      sourceUrl: window.location.href,
      pageTitle: document.title || "",
    });
  });

  // 响应后台兜底指令（右键菜单或工具栏在无法打开原生侧边栏时自动切到本抽屉）
  if (isRuntimeAlive()) {
    chrome.runtime.onMessage.addListener((msg) => {
      if (!msg || typeof msg !== "object") return;
      if (msg.type === "OPEN_DRAWER_WITH_SELECTION") {
        openDrawer(msg.payload || null);
      } else if (msg.type === "TOGGLE_DRAWER") {
        if (drawer.classList.contains("open")) closeDrawer();
        else openDrawer(null);
      }
    });
  }
})();
