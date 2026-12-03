# SparkEcho（星火回声）—— 划词伴学 & 离线自动复盘 Agent 项目设计蓝图

> **文档用途**：沉淀咱们已经拍板确认的产品想法、技术选型、库表架构、接口协议、工具清单与仓库规划，作为 Phase 2~4 编码实现的唯一上下文基准（后续每推进一个阶段，同步回写进度）。
> **当前阶段**：`MVP 1.0 全四阶段（Phase 1 ~ Phase 4）已全部实现并通过端到端联调与 26 项核心单测`（前端伴学工作台 + Chrome/Edge 划词插件 + 后台异步复盘与 `pgvector` RAG 全闭环可用）。

---

## 一、项目定位与解决的真实痛点

### 1. 为什么不做普通“个人知识库”？
普通收藏夹 / 知识库需要人主动整理、分类、打标签，反人性，最终都会沦为“只进不出的吃灰坟场”。

### 2. 这个项目解决什么痛点？
平时查技术文档、读英文资料、学新框架/源码时，遇到不懂的总是要：
1. 切去网页版 AI → 复制粘贴 → 重新交代上下文，**切换摩擦大**；
2. 酣畅淋漓问爽了就关掉网页，**全是临时记忆，过两天又忘**，同一个坑反复问、没人帮你把零散提问沉淀下来。

### 3. 核心产品形态（前台零摩擦伴学 + 后台零负担复盘）
- **前台（随手划词即问，带个人记忆）**：
  - 看文档/代码时，鼠标划选文字出现小圆点（或点击悬浮球），展开桌面/侧边栏，**自动带着选中文本直接流式对话**；
  - 前台伴学 Agent 能检索你历史上沉淀过的知识卡片，如果发现你以前问过类似概念，直接结合你过去的盲区串起来讲。
- **后台（定时自动复盘 + 随时手动复盘，零整理负担）**：
  - 你问完就走，完全不用自己整理笔记；
  - 系统支持**凌晨定时扫描（`@Scheduled`）**与**随时点击「立即复盘」（`POST /api/review/trigger`）**双轨触发，通过 RabbitMQ 异步唤醒复盘流程，把你未复盘的所有零散会话拉出来：
    - 自动去重、聚类、提炼成结构化**知识卡片**；
    - 对比历史卡片，标出你反复遗忘的**顽固盲区**（更新盲区频次 `ask_count`）；
    - 将干净卡片切片向量化写入 `pgvector`（供后续 RAG 混合检索）；
    - 生成**今日复盘总结**与 3 道复习自测题。

> **简历/工程专业定位**：面向研发与深度学习场景的 **「划词伴学与离线自动复盘 Agent 系统（基于 Agentic RAG）」**。

---

## 二、已拍板的技术栈与核心职责（零硬凑）

| 技术组件 | 在本项目里的真实职责（为什么非它不可） |
| :--- | :--- |
| **Spring Boot 3** | 后端主服务（`spark-echo-server`）：划词对话（结构化 SSE 流式推送）、手动/定时复盘调度、知识卡片与复盘报告接口 |
| **PostgreSQL + `pgvector`** | **单库统一承载业务数据与向量检索**（消除业务库与独立向量库的双写不一致）：持久化 7 张核心表（会话、任务、卡片、日报），并通过原生 `vector` 列 + `HNSW` 向量索引实现毫秒级余弦召回 |
| **Redis** | ① 每日 Token 限流计数；<br>② 分布式锁 `lock:review:{userId}:{bizDate}`（防止同一用户同一时段并发重复复盘）；<br>③ 高频划词翻译/概念缓存 + 联网搜索短缓存 |
| **RabbitMQ** | ① 异步队列 `review.exchange → review.queue`（手动 ACK）承载耗时的大模型复盘，彻底解耦前台秒答与后台清洗；<br>② 消费失败有限次重试 + 死信队列 `review.dlx → review.dlq` 兜底，异常落库 `FAILED`，绝不丢复盘任务 |
| **自研极简 Agent 内核**<br>（`spark-echo-agent` 独立模块） | **不整包搬运 `pi-java`（1.5 万行太重且易失控）**，而是借鉴 Pi 核心精华，抽成零 Spring/DB 依赖的独立纯 Java 模块（**400~500 行可控代码**）：<br>① `LlmClient`（OpenAI 兼容 HTTP/SSE + 拼装 `ToolCall` + 429/5xx 指数退避重试）；<br>② `AgentLoop`（单层清晰 `while` 循环 + 工具报错 `isError=true` 回灌自纠）；<br>③ `LoopGuard`（最大轮次限制 + 重复调用拦截，防无人值守烧干 Token）；<br>④ **单内核 · 双场景工具集隔离**：同一套 `AgentLoop`，前台只挂载 4 个只读工具，后台挂载 5 个读写复盘工具，彻底隔离权限 |
| **轻量 Agentic RAG**<br>（PG 混合检索 + 按需读全文） | 仅对清洗后的干净卡片切片（Chunk）+ 调 Embedding API 写入 `knowledge_chunk.embedding`；前台工具先做 **`pgvector` 余弦距离 `<=>` + PG 关键词混合检索** 返回摘要，需要时再调 `read_card` 读完整卡片，解决同义词查不到和硬切片断章取义问题 |
| **前端薄壳策略** | MVP 1.0 阶段优先用**极薄的 Chrome 划词插件（划词弹点 + Side Panel 侧边栏）**或极简 Web/浮窗，避免被 Windows 全局底层钩子拖慢主线；后端接口完全与端解耦，后续可随时升级全桌面端 |

---

## 三、MVP 1.0 工期节奏（预计 10 ~ 14 天，每天 3 ~ 4 小时）

| 阶段 | 预计时间 | 核心交付物 | 状态 |
| :--- | :---: | :--- | :---: |
| **Phase 1：设计定稿** | 第 1 ~ 2 天 | 业务流程、**PostgreSQL + pgvector 7 表结构**、draw.io 四页架构/时序/ER 图、接口与 9 工具规格、双模块目录规划 | ✅ 已定稿 |
| **Phase 2：内核与前台划词伴学** | 第 3 ~ 6 天 | 双模块骨架 + Docker Compose（PG/Redis）+ `schema.sql`、自研极简 `AgentLoop` 内核、前台划词结构化 SSE + Redis 限流缓存 + 前台 4 个只读工具（含 `web_search`/`fetch_url`） | ✅ 已完成 |
| **Phase 3：后台异步复盘与 RAG 闭环** | 第 7 ~ 10 天 | 凌晨 `@Scheduled` + 手动触发双轨、RabbitMQ 主队列与 DLQ 死信兜底、Redis 分布式锁、规则快筛 + `AgentLoop` 后台 5 个读写工具 + `pgvector` 切片向量化与日报生成 + 卡片/日报看板 UI | ✅ 已完成 |
| **Phase 4：划词薄壳联调与封板** | 第 11 ~ 14 天 | Chrome & Edge 兼容 MV3 划词插件（`spark-echo-extension`，零 iframe Shadow DOM 抽屉 + 原生 Side Panel + Service Worker SSE 代理）、真实数据闭环跑通、26 项核心单测全绿 | ✅ 已完成 |

---

## 四、协作规矩（防止重演“AI 写完我全忘了”）

1. **你当主设计师，AI 当架构搭子**：库表、状态机、架构取舍由你先出思路/拍板，AI 负责挑刺、查漏补缺、画图和评审，绝不直接包办倾倒。
2. **小而精、严守边界**：核心 PostgreSQL 表控制在 **7 张**，核心 Agent 内核模块控制在 **400~500 行以内**，确保每一张表、每一条主链路都在你 100% 掌控之内。
3. **每完成一步设计，及时回写本文档**，保证跨对话上下文永不丢失。
4. **画图规范**：后续所有架构图、时序图、ER 图统一输出为可编辑的 **`.drawio`** 文件，存放在 `docs/diagrams/` 下。

---

## 五、Phase 1 完整设计定稿（已全部评审通过）

### 5.1 PostgreSQL + pgvector 库表设计（✅ 已定稿）

> **核心设计原则**：
> - **单库统一业务与向量**：采用 `PostgreSQL 16 + pgvector`，业务表与向量切片同库同事务，无需引入 Milvus/Qdrant，彻底避免双写不一致。
> - **草稿区与成品区物理隔离**：划词原始对话只写 `chat_session` + `chat_message`，不直接建向量；只有后台复盘清洗审核后，有沉淀价值的知识点才写入 `knowledge_card` 并切片向量化写入 `knowledge_chunk`。
> - **触发方式双轨并存**：支持凌晨定时扫描（`SCHEDULED`）+ **用户随时主动点击「立即复盘」手动触发（`MANUAL`，上线保留）**，均通过 `chat_session.review_status = 0` 保证已复盘会话绝不重复处理。
> - **单内核、无重型多 Agent 编排**：外层用确定性 Java 代码（查未复盘会话 → 规则快筛 → 调 `AgentLoop` → 写任务状态），内层复用唯一 `AgentLoop` 内核并挂载 **5 个后台复盘工具**（`search_similar_cards` / `create_knowledge_card` / `merge_knowledge_card` / `ignore_sessions` / `save_daily_report`）完成语义研判、查重合并与日报落库。

#### 7 张核心表 ER 关联图

```mermaid
erDiagram
    sys_user {
        bigint id PK "用户ID"
        varchar username UK "用户名(唯一)"
        int daily_token_limit "每日Token限流额度"
        smallint status "状态"
    }

    chat_session {
        bigint id PK "会话ID"
        bigint user_id FK "所属用户"
        varchar title "会话简标题"
        text selected_text "划选原文"
        varchar source_url "来源网页或文档"
        smallint review_status "0待复盘 1已沉淀 2已忽略"
        timestamptz created_at "创建时间"
    }

    chat_message {
        bigint id PK "消息ID"
        bigint session_id FK "所属会话"
        varchar role "USER/ASSISTANT/TOOL"
        text content "消息内容"
        varchar tool_name "调用的工具名"
        jsonb cited_card_ids "引用的历史卡片ID列表"
        int token_usage "消耗Token"
        timestamptz created_at "发送时间"
    }

    review_task {
        bigint id PK "任务ID"
        bigint user_id FK "所属用户"
        date biz_date "复盘归属日期"
        varchar trigger_type "SCHEDULED定时/MANUAL手动"
        varchar idempotent_key UK "幂等防重键(唯一)"
        varchar status "PENDING/RUNNING/SUCCESS/FAILED"
        int retry_count "重试次数"
        text error_msg "失败原因"
    }

    knowledge_card {
        bigint id PK "卡片ID"
        bigint user_id FK "所属用户"
        varchar title "知识点标题"
        text summary "干净总结Markdown"
        jsonb tags "标签JSON数组"
        int ask_count "反复问到的盲区频次"
        jsonb source_session_ids "溯源会话ID列表"
        timestamptz last_asked_at "最近踩坑时间"
    }

    knowledge_chunk {
        bigint id PK "切片ID"
        bigint user_id FK "所属用户"
        bigint card_id FK "所属卡片"
        int chunk_index "切片序号"
        text chunk_text "切片正文"
        vector embedding "pgvector原生向量列(如1024/1536维)"
    }

    daily_review_report {
        bigint id PK "日报ID"
        bigint user_id FK "所属用户"
        date report_date "日报日期(与user_id联合唯一)"
        int total_sessions "当日提问会话数"
        int new_card_count "新沉淀卡片数"
        int blind_spot_hit_count "命中老盲区次数"
        text summary_md "今日复盘总览"
        jsonb quiz_json "3道今日自测题"
    }

    sys_user ||--o{ chat_session : "1对多: 发起划词会话"
    chat_session ||--o{ chat_message : "1对多: 包含多轮消息"
    sys_user ||--o{ review_task : "1对多: 触发异步复盘"
    sys_user ||--o{ knowledge_card : "1对多: 沉淀知识卡片"
    knowledge_card ||--o{ knowledge_chunk : "1对多: 卡片切片向量化"
    sys_user ||--o{ daily_review_report : "1对多: 每天生成一份日报"
    review_task }o..o| daily_review_report : "执行产出或增量更新"
```

#### 关键索引清单与用途说明

| 所属表 | 索引名 | 索引列 / 类型 | 为什么建它（对应真实查询/防重） |
| :--- | :--- | :--- | :--- |
| `sys_user` | `uk_username` | `UNIQUE (username)` | 唯一索引：登录查用户 + 防止重名 |
| `chat_session` | `idx_user_review_time` | `(user_id, review_status, created_at)` | 联合索引：查“某用户所有 `review_status=0` 待复盘会话”，走索引不扫全表 |
| `chat_message` | `idx_session_time` | `(session_id, created_at)` | 联合索引：点开某次侧边栏会话时，按发送时间有序拉出全部聊天记录，避免额外排序 |
| `review_task` | `uk_idempotent_key` | `UNIQUE (idempotent_key)` | 唯一索引：数据库级防重，彻底杜绝 MQ 重复投递导致同一任务跑两遍 |
| `review_task` | `idx_user_date` | `(user_id, biz_date)` | 普通索引：按日期查看某用户的历史复盘任务状态 |
| `knowledge_card` | `idx_user_ask_count` | `(user_id, ask_count DESC)` | 联合索引：秒查用户反复忘的 Top 顽固盲区排行榜 |
| `knowledge_card` | `idx_user_updated` | `(user_id, updated_at DESC)` | 联合索引：按最近更新时间展示个人知识卡片列表 |
| `knowledge_chunk` | `idx_user_card` | `(user_id, card_id)` | 联合索引：老盲区卡片合并更新时，快速删掉该卡片旧切片并写入新切片 |
| `knowledge_chunk` | `idx_chunk_embedding_hnsw` | `USING hnsw (embedding vector_cosine_ops)` | **pgvector 向量索引**：一条 SQL 用 `<=>` 余弦距离直出 Top-K 相似切片，无需全量拉入 JVM 内存 |
| `daily_review_report` | `uk_user_report_date` | `UNIQUE (user_id, report_date)` | 联合唯一索引：配合 PG `ON CONFLICT (user_id, report_date) DO UPDATE`，同日多次复盘幂等覆盖更新 |

- [x] 第一版 7 张核心表与关联关系定稿（已升级 PostgreSQL + pgvector）
- [x] 关键业务索引、唯一防重键与 HNSW 向量索引定稿
- [x] Phase 2 建工程时生成标准 `schema.sql`（含 `CREATE EXTENSION IF NOT EXISTS vector;`）

### 5.2 系统架构图与核心时序图（✅ 已同步更新 draw.io 四页总图）

- **draw.io 源文件**：[`docs/diagrams/划词伴学与空闲复盘Agent-设计总图.drawio`](./diagrams/划词伴学与空闲复盘Agent-设计总图.drawio)（可用 VS Code Draw.io 插件、draw.io 桌面端或 app.diagrams.net 直接打开编辑，底部含 4 个分页标签）：
  1. **Tab 1：`1-系统总体架构图`**（客户端薄壳 → Spring Boot 接口与调度 → `spark-echo-server` 业务服务 & `spark-echo-agent` 400~500 行独立内核 → Redis / RabbitMQ 含死信 / PostgreSQL + pgvector 7 表 → 外部 Chat / Embedding / 联网搜索与网页抓取）
  2. **Tab 2：`2-前台划词伴学时序图`**（划词提问 → Redis 限流缓存 → 草稿落库 → 结构化 SSE 启动 `AgentLoop` → 挂载只读 4 工具：pgvector 混合检索 + `read_card` + 按需 `web_search`/`fetch_url` → 回灌流式推送 → 落库结束）
  3. **Tab 3：`3-后台异步复盘时序图`**（凌晨定时 / 手动「立即复盘」→ 幂等写 `review_task` → RabbitMQ 异步投递 → Redis 分布式锁防重 → 规则快筛 → `AgentLoop` 挂载 5 个读写工具完成查重/建卡/合并/忽略/`save_daily_report` → 手动 ACK；异常耗尽重试路由 `review.dlq` 死信队列落库 `FAILED`）
  4. **Tab 4：`4-数据库ER关联图(7张核心表)`**（PostgreSQL + pgvector 物理隔离草稿区 / 调度区 / 成品与 RAG 区，标明 PK / FK / UK / IDX / HNSW）

- [x] 总体分层架构图（draw.io）
- [x] 前台划词伴学时序图（draw.io）
- [x] 后台定时/手动异步复盘 + 死信兜底时序图（draw.io）
- [x] 7 张核心表 ER 关联图（draw.io）

### 5.3 核心接口、单内核双场景工具集与双模块目录规划（✅ 已定稿）

#### 5.3.1 MVP 鉴权约定（极简模式）
- MVP 阶段不引入复杂注册/找回密码流程，系统初始化内置默认演示用户（`id = 1`，`username = "ray"`）；
- 请求支持通过 HTTP Header `X-User-Id` 指定用户（缺省时回落到默认用户 `1`），由轻量 `UserContextInterceptor` 写入 `ThreadLocal`（请求结束后强制 `remove()` 防内存泄漏）；
- 接口层与 Service 层统一只从 `UserContext.getUserId()` 取当前用户，后续如需升级 JWT 登录，只替换拦截器一行解析逻辑，业务代码零改动。

#### 5.3.2 REST / SSE 核心接口清单（8 个接口，克制够用）

| 模块 | 方法与路径 | 说明 | 核心入参 / 出参 |
| :--- | :--- | :--- | :--- |
| **前台伴学** | `POST /api/chat/stream` | 划词首问或同一会话追问（`text/event-stream`） | 入参：`{ sessionId?, selectedText, sourceUrl?, question }`<br>出参：结构化 SSE 事件流（见 5.3.3） |
| **前台伴学** | `GET /api/chat/sessions` | 分页查看历史划词会话列表 | 入参：`page`, `size`, `reviewStatus?`<br>出参：会话列表（`id`, `title`, `selectedText`, `sourceUrl`, `reviewStatus`, `createdAt`） |
| **前台伴学** | `GET /api/chat/sessions/{id}/messages` | 点开会话恢复历史聊天记录 | 出参：按 `created_at ASC` 排序的消息列表（含 `role`, `content`, `toolName`, `citedCardIds`） |
| **后台复盘** | `POST /api/review/trigger` | 手动点击「立即复盘」（上线保留） | 入参：`{ bizDate? }`（默认今天）<br>出参：`{ taskId, status: "PENDING" }`（幂等落库并投递 MQ，秒返回） |
| **后台复盘** | `GET /api/review/tasks/{id}` | 轮询查看复盘任务进度与结果 | 出参：`{ taskId, bizDate, triggerType, status, retryCount, errorMsg }` |
| **知识卡片** | `GET /api/cards` | 卡片列表 / 顽固盲区排行榜 | 入参：`sort=ask_count\|updated_at`, `keyword?`, `page`, `size`<br>出参：卡片摘要列表（含 `askCount`, `tags`, `lastAskedAt`） |
| **知识卡片** | `GET /api/cards/{id}` | 查看单张知识卡片完整详情 | 出参：完整 `summary` Markdown + 溯源会话简要信息 |
| **复盘日报** | `GET /api/reports/daily` | 查看某日复盘日报与 3 道自测题 | 入参：`date?`（默认当天，格式 `YYYY-MM-DD`）<br>出参：`totalSessions`, `newCardCount`, `blindSpotHitCount`, `summaryMd`, `quizList` |

#### 5.3.3 前台 SSE 结构化事件协议（`POST /api/chat/stream`）

| `event` 名称 | `data` JSON 示例 | 前端侧边栏用途 |
| :--- | :--- | :--- |
| `meta` | `{"sessionId": 101}` | 首包下发，前端保存 `sessionId` 用于后续追问 |
| `tool_call` | `{"tool": "search_cards", "status": "running", "message": "正在检索你的历史盲区..."}` | 实时展示工具思考状态（查卡片 / 联网搜索 / 抓页面） |
| `delta` | `{"content": "你上周也问过三级缓存..."}` | 实时打字机增量渲染回答正文 |
| `cited` | `{"cards": [{"id": 12, "title": "Spring 三级缓存", "askCount": 3}]}` | 在回答底部渲染“关联历史盲区卡片”跳转标签 |
| `done` | `{"messageId": 502, "tokenUsage": 680}` | 正常结束信号，前端关闭加载态 |
| `error` | `{"code": "DAILY_TOKEN_LIMIT", "message": "今日额度已用完"}` | 统一错误提示并优雅关闭流 |

#### 5.3.4 单内核 · 双场景工具集清单（共 9 个工具）

> **架构铁律**：底层只有 **1 套 `AgentLoop`**，不同场景通过传入不同的 `ToolRegistry` 实现**严格读写权限隔离**，不是多 Agent 编排。

**① 前台伴学工具集（4 个，全部只读；`LoopGuard` 限制最大 5 轮）**

| 分组 | 工具名 | 作用说明 | 关键入参 → 后端动作与护栏 |
| :--- | :--- | :--- | :--- |
| **内查记忆** | `search_cards` | 混合检索个人历史卡片摘要（看是不是老盲区） | `query`, `topK(默认5)` → `pgvector` `<=>` 向量召回 + PG 关键词检索合并去重，返回 `cardId/title/tags/askCount/摘要` |
| **内查记忆** | `read_card` | 按需精读完整卡片（防硬切片断章取义） | `cardId` → 按 `(user_id, id)` 查完整 `summary`，同时记入本轮 `cited_card_ids` |
| **外查资料** | `web_search` | 联网搜索最新技术文档、版本特性或报错（可配置开关） | `query`, `maxResults(默认4)` → 调 Tavily / 博查 API + Redis 短缓存；未配置 API Key 时自动跳过注册不阻塞启动 |
| **外查资料** | `fetch_url` | 抓取 `source_url` 或搜索链接正文，补全划词上下文 | `url` → `HttpClient + Jsoup` 抽纯文本；强制 **3 道护栏**：① SSRF 拦截（禁非 http/https、禁 localhost/内网网段）；② 5~8s 超时；③ 正文截断（<= 5000 字） |

> 前台 System Prompt 路由约束：基础概念先查 `search_cards` 直接回答，不乱联网；仅当涉及新版本/实时信息/报错排查或划词过短缺上下文时，才按需触发 `web_search` 或 `fetch_url`。

**② 后台复盘工具集（5 个，读写闭环；不挂联网工具，`LoopGuard` 限制最大 8 轮）**

| 序号 | 工具名 | 作用说明 | 关键入参 → 后端动作 |
| :---: | :--- | :--- | :--- |
| 1 | `search_similar_cards` | 建卡前的语义查重（底层复用 `RagSearchService`） | `query`, `topK(默认5)` → `pgvector` 召回并返回相似度分数，帮模型决定新建还是合并 |
| 2 | `create_knowledge_card` | 全新知识点建卡 + 切片向量化 | `title`, `summary`, `tags`, `sourceSessionIds` → 写 `knowledge_card(ask_count=1)` + 切片调 Embedding 写 `knowledge_chunk` + 对应会话置 `review_status=1` |
| 3 | `merge_knowledge_card` | 合并老盲区卡片 + 计数 +1 + 重建向量 | `cardId`, `mergedSummary`, `tags`, `sourceSessionIds` → 更新卡片（`ask_count+1`、`last_asked_at`、追加溯源 ID）+ 删旧切片重写新向量 + 对应会话置 `review_status=1` |
| 4 | `ignore_sessions` | 丢弃规则快筛漏掉的噪音会话 | `sessionIds`, `reason` → 批量置 `chat_session.review_status = 2`（已忽略） |
| 5 | `save_daily_report` | 结构化保存今日复盘总览与 3 道自测题 | `summaryMd`, `quizList` → 走 Tool Calling JSON Schema 强校验，对 `daily_review_report` 执行 `ON CONFLICT (user_id, report_date) DO UPDATE` |

#### 5.3.5 正式命名与双模块仓库目录规划

- **正式项目名**：`SparkEcho`（星火回声）
- **Maven 坐标**：`groupId = com.ray.sparkecho`，父工程 `spark-echo`，拆为 **2 个轻量模块**（编译期强制隔离纯 Agent 内核与 Spring 业务代码）：

```text
spark-echo/
├── pom.xml                                  # 父 POM（统一 Java 21 / Spring Boot 3 / 依赖版本）
├── docker/
│   └── docker-compose.yml                   # 一键启动 pgvector(pg16) + redis:7 + rabbitmq:3-management
├── docs/
│   ├── 划词伴学与空闲复盘Agent-项目设计蓝图.md
│   └── diagrams/
│       └── 划词伴学与空闲复盘Agent-设计总图.drawio
├── spark-echo-agent/                        # 【模块1】纯 Java 极简 Agent 内核（400~500行，零 Spring/DB 依赖）
│   └── src/main/java/com/ray/sparkecho/agent/
│       ├── core/
│       │   ├── AgentLoop.java               # 核心单层 while 循环 + 流式事件回调 + 错误回灌自纠
│       │   ├── LoopGuard.java               # 最大轮次熔断 + 重复 ToolCall 拦截
│       │   └── AgentContext.java            # 会话历史、System Prompt、工具注册表与配置
│       ├── llm/
│       │   ├── LlmClient.java               # OpenAI 兼容 HTTP/SSE + ToolCall 增量拼装 + 429/5xx 退避重试
│       │   └── LlmConfig.java               # baseUrl / apiKey / model / timeout
│       ├── model/                           # AgentMessage / ToolCall / ToolResult / AgentEvent
│       └── tool/
│           ├── AgentTool.java               # 工具接口（name / description / jsonSchema / execute）
│           └── ToolRegistry.java            # 工具注册与派发
├── spark-echo-server/                       # 【模块2】Spring Boot 3 主业务服务（依赖 spark-echo-agent）
│   └── src/main/
│       ├── java/com/ray/sparkecho/server/
│       │   ├── SparkEchoApplication.java
│       │   ├── common/                      # 统一响应、异常码、UserContext 拦截器、Redis Key 常量
│       │   ├── config/                      # AgentConfig / RabbitMqConfig / RedisConfig / WebConfig
│       │   ├── chat/                        # ChatController(SSE)、ChatService、Session/Message Mapper
│       │   ├── review/                      # ReviewController、DailyReviewScheduler、ReviewService、ReviewMqConsumer、ReviewDlqConsumer
│       │   ├── card/                        # CardController、ReportController、KnowledgeCard/Report Mapper
│       │   ├── rag/                         # EmbeddingClient、RagChunkService、RagSearchService(pgvector 混合检索)
│       │   └── tool/
│       │       ├── companion/               # 前台只读 4 工具：SearchCards / ReadCard / WebSearch / FetchUrl
│       │       └── review/                  # 后台读写 5 工具：SearchSimilar / CreateCard / MergeCard / IgnoreSessions / SaveDailyReport
│       └── resources/
│           ├── application.yml
│           └── db/schema.sql                # PostgreSQL + pgvector 建表与 HNSW 索引脚本
└── spark-echo-extension/                    # 【Phase 4】极薄 Chrome 划词弹点 + Side Panel 侧边栏
```

- [x] REST / SSE 接口清单与结构化 SSE 协议定稿
- [x] 单内核双场景 9 个工具规格定稿（前台只读 4 + 后台读写 5）
- [x] 正式命名 `SparkEcho`（`com.ray.sparkecho`）与双模块目录规划定稿
