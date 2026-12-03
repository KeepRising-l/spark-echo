# SparkEcho（星火回声）

> 面向研发与深度学习场景的 **划词伴学与离线自动复盘 Agent 系统（基于 Agentic RAG）**  
> **前台随手划词即问（带个人盲区记忆） · 后台异步自动清洗沉淀（零整理负担）**

---

## 一、为什么做 SparkEcho？

普通收藏夹或知识库需要人工整理、分类、打标签，往往最终变成“只进不出的吃灰坟场”；而日常查文档、看源码时直接问网页版 AI，又有两个痛点：

1. **切换摩擦大**：看 GitHub 源码或英文文档时，要切屏、复制粘贴、重新交代上下文；
2. **提问全流失**：问完就忘，同一个坑过两天继续问，零散提问无法自动沉淀为结构化认知。

**SparkEcho** 把流程拆成**前台**与**后台**两段闭环：
- **前台伴学（秒答 + 唤醒记忆）**：在 Chrome / Edge 任意网页或 GitHub 代码页划词，0 延迟滑出伴学抽屉或侧边栏；回答前先查个人历史盲区卡片，把“你之前问过 N 次的坑”串起来一起讲。
- **后台复盘（凌晨定时 + 随时手动，零负担）**：你只需要问完就走。系统通过定时扫描与手动触发把未复盘的草稿会话丢进 RabbitMQ 异步清洗：先规则过滤水词与单词翻译，再由 Agent 聚类、查重、合并顽固盲区（`ask_count + 1`）或新建卡片，最后切片向量化写入 `pgvector`，并生成**今日复盘日报 + 3 道交互自测题**。

---

## 二、核心架构与设计亮点

### 1. 单 Agent 内核 · 双场景工具隔离

自研纯 Java 17 极简 Agent 内核（`spark-echo-agent`，零 Spring / 零 DB 依赖），同一套 `AgentLoop` + `LoopGuard` 复用在前台与后台两个场景，通过工具集物理隔离权限与成本边界：

| 场景 | 工具权限 | 轮次上限 | 挂载工具清单 |
| :--- | :--- | :---: | :--- |
| **前台划词伴学** | 严格只读（`CompanionToolFactory`） | 5 轮 | `search_cards`（混合检索卡片摘要）<br>`read_card`（按需读全文并回传 `cited`）<br>`web_search`（可选联网搜索 + Redis 短缓存）<br>`fetch_url`（Jsoup 网页抓取 + SSRF 校验） |
| **后台异步复盘** | 内部读写 · 禁外网（`ReviewToolFactory`） | 8 轮 | `search_similar_cards`（语义+关键词查重）<br>`create_knowledge_card`（建新卡 + 切片向量化）<br>`merge_knowledge_card`（合并老盲区 `ask_count+1` + 重建向量）<br>`ignore_sessions`（标记无价值闲聊忽略）<br>`save_daily_report`（幂等保存日报与自测题） |

### 2. PostgreSQL + `pgvector` 单库 Agentic RAG

- **单库承载 7 张核心表**：`sys_user`、`chat_session`、`chat_message`（草稿区）、`review_task`（调度区）、`knowledge_card`、`knowledge_chunk`（`VECTOR(1024)` + HNSW 余弦索引）、`daily_review_report`（成品区），彻底消除业务库与独立向量库的双写一致性问题。
- **只索引干净卡片**：不给噪音草稿建向量；只有后台清洗沉淀/合并卡片后，才由 `RagChunkService` 按自然断点滑动窗口切片并写入 `knowledge_chunk`。
- **双路混合检索 + 平滑降级**：`RagSearchService` 结合 `pgvector` 余弦距离（`<=>`）与 PostgreSQL `ILIKE` 关键词匹配并加权排序；未配置 Embedding Key 或接口异常时自动降级为关键词检索，不阻塞主流程。

### 3. 可靠异步链路与高可用保护

- **结构化 SSE 协议**：`POST /api/chat/stream` 依次推送 `meta`、`tool_call`、`delta`、`cited`、`done`、`error` 事件，前端可实时感知工具调用进度与引用盲区。
- **Redis 防刷与高频缓存**：每日 Token 额度校验与原子累加（`sparkecho:token:{userId}:{yyyyMMdd}`）、高频简短划词 SHA-256 缓存秒回（`sparkecho:hotcache:{hash}`）、以及复盘并发锁（`SET NX EX` + Lua 脚本原子解锁）。
- **RabbitMQ 消费兜底**：`review.exchange → review.queue`（手动 ACK，`prefetch=1`），消费失败有限次重试（默认 3 次）后进入死信队列 `review.dlx → review.dlq` 标记任务 `FAILED`，保证不丢任务、不无限空转。

### 4. Chrome & Edge 双兼容划词插件（`v1.2.0`）

- 零打包构建（原生 Manifest V3），同时支持 **Google Chrome** 与 **Microsoft Edge**。
- **兼容复杂网页选区**：专门适配 GitHub React 代码视图的只读 `<textarea aria-readonly="true">` 与 Shadow DOM；浮标默认定位在选区右下方，避开 Edge 自带顶部划词菜单。
- **零 `iframe` Shadow DOM 抽屉**：点击 `✦ SparkEcho` 浮标 0ms 滑出右侧伴学抽屉，彻底绕开 GitHub 等站点的 CSP `frame-src` 拦截；所有 API 与 SSE 流统一通过 `background.js` Service Worker 代理，彻底规避 HTTPS 网页访问本地 `http://localhost:8080` 的跨域与 Mixed Content 拦截。
- 支持原生 **Side Panel**（工具栏图标 / `Alt+Shift+S` / 网页右键菜单）与网页右上角后端连通性绿/红状态灯。

---

## 三、技术栈

- **语言与框架**：Java 17 · Spring Boot 3.3.2 · MyBatis 3.0.4
- **数据库与向量检索**：PostgreSQL 16 + `pgvector`（HNSW 余弦索引）
- **缓存与消息队列**：Redis 7 · RabbitMQ 3
- **大模型与工具**：OpenAI 兼容 Chat Completion 流式 API · OpenAI 兼容 Embeddings · Jsoup 1.18.3 · Tavily（可选）
- **前端与浏览器扩展**：原生 HTML/CSS/JS（Claude 暖纸风工作台 `index.html` + MV3 Chrome/Edge 扩展 `spark-echo-extension`）

---

## 四、仓库结构

```text
spark-echo/
├── pom.xml                                  # Maven 父工程
├── spark-echo-agent/                        # 纯 Java 17 Agent 内核模块
│   └── src/main/java/com/ray/sparkecho/agent/
│       ├── core/                            # AgentLoop, LoopGuard, AgentContext
│       ├── llm/                             # OpenAiLlmClient (SSE 流式与 429/5xx 退避重试)
│       ├── model/                           # AgentMessage, ToolCall, ToolResult, AgentEvent
│       └── tool/                            # AgentTool, ToolRegistry
├── spark-echo-server/                       # Spring Boot 3 业务后端与工作台前端
│   └── src/main/
│       ├── java/com/ray/sparkecho/server/
│       │   ├── chat/                        # 前台伴学 SSE、会话历史、Redis 限流/缓存
│       │   ├── review/                      # 定时任务、MQ 消费/DLQ、分布式锁、规则快筛
│       │   ├── card/                        # 知识卡片排行与每日复盘日报接口
│       │   ├── rag/                         # pgvector 切片写入与混合检索
│       │   └── tool/                        # 前台 4 只读工具 + 后台 5 读写工具
│       └── resources/
│           ├── db/schema.sql                # PostgreSQL + pgvector 7 表 DDL 与默认用户
│           ├── application.yml              # 默认配置骨架（环境变量注入）
│           ├── application-local.yml.example# 本地开发配置模板
│           └── static/index.html            # Web 伴学、顽固盲区榜与复盘日报看板
├── spark-echo-extension/                    # Chrome / Edge MV3 划词插件（v1.2.0）
│   ├── manifest.json
│   ├── background.js                        # Service Worker（Native SidePanel + SSE 代理）
│   ├── content.js                           # 划词浮标 + 零 iframe Shadow DOM 抽屉
│   ├── sidepanel.html / sidepanel.js        # 浏览器原生侧边栏界面
│   └── icons/                               # 16 / 48 / 128 PNG 图标
├── docker/
│   └── docker-compose.yml                   # PostgreSQL(pgvector) + Redis + RabbitMQ 一键编排
└── docs/
    ├── 划词伴学与空闲复盘Agent-项目设计蓝图.md
    └── diagrams/划词伴学与空闲复盘Agent-设计总图.drawio
```

---

## 五、快速开始

### 1. 环境准备

- **JDK 17+**、**Maven 3.9+**
- **PostgreSQL 16（含 `pgvector` 扩展）**、**Redis 7**、**RabbitMQ 3**（可直接用 Docker 一键拉起）
- **Chrome 或 Microsoft Edge** 浏览器

### 2. 启动基础设施

```bash
docker compose -f docker/docker-compose.yml up -d
```

容器首次启动会自动执行 `spark-echo-server/src/main/resources/db/schema.sql`，初始化 `vector` 扩展、7 张核心表与默认演示用户（`id = 1`, `username = 'ray'`）。

> 若使用外部或云服务器上的 PG / Redis / RabbitMQ，确保已执行 `schema.sql` 建表即可。

### 3. 配置本地密钥

复制配置模板为本地配置（已在 `.gitignore` 中忽略，不会误提交）：

```bash
cp spark-echo-server/src/main/resources/application-local.yml.example \
   spark-echo-server/src/main/resources/application-local.yml
```

编辑 `application-local.yml`，填入你的数据库地址、OpenAI 兼容 LLM Key 与 Embedding Key（如 DeepSeek + 硅基流动 `BAAI/bge-m3` 1024 维；不填 `web-search.api-key` 也可正常启动，会自动跳过注册联网搜索工具）。

### 4. 启动后端服务与 Web 看板

```bash
mvn -pl spark-echo-server spring-boot:run
```

启动成功后打开浏览器访问 **`http://localhost:8080`**，即可使用完整工作台：
- **伴学对话**：支持自由提问、折叠划词原文与多轮续聊
- **知识卡片**：顽固盲区榜（按 `ask_count` / 更新时间排序、关键词搜索、原文弹窗阅读）
- **复盘日报**：查看今日复盘汇总与 3 道可折叠自测题；点击顶栏 **⚡ 立即复盘** 随时触发后台任务

### 5. 安装浏览器划词插件（Chrome & Edge 通用）

- **Google Chrome**：打开 `chrome://extensions/` → 开启右上角「开发者模式」→ 点击「加载已解压的扩展程序」→ 选择项目内的 `spark-echo-extension` 目录。
- **Microsoft Edge**：打开 `edge://extensions/` → 开启左侧「开发人员模式」→ 点击「加载解压缩的扩展」→ 选择同一个 `spark-echo-extension` 目录。

使用方式：
1. 在任意技术文档或 GitHub 代码页面用鼠标划选一段内容，选区右下方弹出 **`✦ SparkEcho`** 浮标，点击即可在页面右侧滑出伴学抽屉并携带原文提问；
2. 点击浏览器工具栏插件图标、按快捷键 **`Alt+Shift+S`**、或右键选中文本点 **「用 SparkEcho 划词伴学解答」**，可呼出浏览器原生侧边栏。

---

## 六、核心 API 速览

> MVP 阶段默认使用内置用户 `id = 1`，可通过请求头 `X-User-Id` 切换用户。

| 模块 | 方法与路径 | 说明 |
| :--- | :--- | :--- |
| 健康检查 | `GET /api/health` | 服务存活与当前上下文用户检查 |
| 伴学对话 | `POST /api/chat/stream` | 前台划词 SSE 流式问答（`meta`/`tool_call`/`delta`/`cited`/`done`/`error`） |
| 会话历史 | `GET /api/chat/sessions` | 分页查询待复盘/已沉淀会话 |
| 消息明细 | `GET /api/chat/sessions/{id}/messages` | 查询单次会话完整对话与引用卡片 |
| 手动复盘 | `POST /api/review/trigger` | 手动触发后台复盘（幂等防抖入队） |
| 任务状态 | `GET /api/review/tasks/{id}` / `GET /api/review/tasks` | 查询异步复盘任务执行状态 |
| 知识卡片 | `GET /api/cards` / `GET /api/cards/{id}` | 盲区榜排序、关键词检索与卡片详情 |
| 复盘日报 | `GET /api/reports/daily` / `GET /api/reports/recent` | 获取指定日期或近期复盘日报与自测题 |

---

## 七、运行单元测试

```bash
mvn -f pom.xml test
```

当前包含 **26 项核心单元测试**（`spark-echo-agent` 8 项 + `spark-echo-server` 18 项），覆盖 `AgentLoop` 熔断/自纠、`OpenAiLlmClient` 流式解析与重试、`ChatService` SSE/限流/缓存、`RagSearchService`/`RagChunkService`、`ReviewRuleFilter`、`ReviewService` 与 `ReviewMqConsumer` DLQ 兜底等核心链路，全部使用 Mock 离线运行不消耗真实 API Token。

---

## 八、相关设计文档

- [项目设计蓝图](docs/划词伴学与空闲复盘Agent-项目设计蓝图.md)
- [四页架构 / 时序 / ER 总图 (draw.io)](docs/diagrams/划词伴学与空闲复盘Agent-设计总图.drawio)
