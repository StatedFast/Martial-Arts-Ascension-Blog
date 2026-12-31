# RAG 证据引用与权限检索实现说明

> 2027-01-01，本地 `D:\spring`。本次目标：**有证据编号引用、证据不足允许“无法确定”、检索按用户权限和文章当前可见性过滤、`getArticleDetail` 从整篇截断升级为“先检索再取上下文”**。
>
> 按之前的约定，本轮只改本地代码与文档，**没有执行 git commit，也没有 push**。
>
> 前置阶段：[RAG 混合检索与 BGE 重排实现与验证记录](RAG混合检索与BGE重排实现与验证记录.md)；更早的阶段见 [RAG 分块检索与问答实现与验证记录](RAG分块检索与问答实现与验证记录.md) 和 [PostgreSQL-pgvector-RAG存储实现说明](PostgreSQL-pgvector-RAG存储实现说明.md)。

## 1. 结论

这次把“检索到片段以后直接把整段拼进 prompt，模型爱怎么写就怎么写”的链路，改成下面这样：

```text
JWT 中的 userId + role
        │
        ▼
RagAccessScope（匿名 / 普通用户 / 管理员）
        │
        ├─ 向量召回：pgvector，SQL 先按 PUBLIC / 自己 / 管理员范围过滤
        └─ BM25 召回：只读取当前访问范围内的 chunk
        │
        ▼
RRF 融合 → BGE rerank → rerank 分数低于 rag.retrieval.min-score 的片段丢弃
        │
        ▼
MySQL 回查文章当前状态做二次可见性校验（防止下架/删除后旧向量泄漏）
        │
        ▼
RagEvidenceCollector 统一编号：[1]..[n]
        │
        ▼
ChatClient；同时把 userId/role/question/ragEvidenceKey 放进 ToolContext
        │
        ├─ getArticleDetail：先校验文章可见性，再在该文章的 chunk 内检索
        │                 新片段用同一个 collector 追加编号，不再返回整篇正文
        │
        ▼
生成完整回答 → RagCitationGuard 服务端校验 → 通过后才返回；sources 与编号同源
```

最终效果：

- 有资料时，回答必须含至少一个有效的 `[n]`，且不能出现越界编号；无引用、空回答、越界引用会被改写为“无法确定……”。
- 无资料时，`sources` 为空；模型可以如实说没有命中、可以回答“无法确定”，也可以回答“当前未检索到博客资料”的通用问题，但不能伪造引用编号。
- 检索和工具调用都以 JWT 里的身份为准；`userId`/`role` 不作为模型可填的工具参数暴露。
- 向量库里的 `visibility` 只是采集时的快照，最终还要用 MySQL 中文章当前状态校验，避免文章下架、删除后至增量清理前的窗口期引用旧 chunk。
- `getArticleDetail` 不再把正文截到 1500 字，而是先权限校验、再按当前问题检索该文章最相关的片段。

## 2. 本轮没有新增 application 配置

`application.properties` **没有改动**，本轮复用了已有配置：

| 配置/约定 | 当前值 | 本轮的作用 |
|---|---|---|
| `rag.retrieval.min-score` | `0.08` | 之前只用于向量候选的相似度下限；本轮同时作为 rerank 的最终相关性阈值。`rerankScore != null && rerankScore < 0.08` 的片段不送进模型，避免把明显无关片段交给模型再被它乱标引用。没有新增 `evidence-threshold`，避免同一含义配两份。 |
| `rag.retrieval.top-k` / `max-per-document` / `max-context-chars` | `5` / `2` / `6000` | 保持原有限流，证据编号和上下文大小仍受这些参数控制。 |
| `rag.retrieval.mode` | `hybrid`（可通过 `RAG_RETRIEVAL_MODE` 覆盖） | 权限过滤同时作用在向量和 BM25 两路，不再有“绕开向量过滤直接读 PUBLIC”的旁路。 |
| `rag.rerank.enabled` | `true` | reranker 正常时用其分数做最终阈值；加载失败或关闭时 `rerankScore=null`，不应用阈值并回退 RRF 分数。 |

运行时环境也未改配置中心，只是本地启动用：`DB_PORT=3307`（MySQL 测试库）、`JAVA_HOME=D:\jdk17new`、User 级 `DEEPSEEK_API_KEY`。RAG 库仍是 PostgreSQL `localhost:5433/blog_rag`。

## 3. 变更文件及理由

### 3.1 新增的生产代码

| 文件 | 为什么需要 / 作用 |
|---|---|
| `src/main/java/spring/ai/example/spring_ai_demo/rag/model/RagAccessScope.java` | 新增访问范围值对象，只包含 `userId`、`role`；构造时统一 role 大小写，`anonymous()` 表示匿名。放在 model 中是让 repository / service / policy / tool 共用同一个权限上下文，避免到处传裸字符串。 |
| `src/main/java/spring/ai/example/spring_ai_demo/rag/service/RagArticleAccessPolicy.java` | 新增“以 MySQL 当前文章状态为准”的可见性判定：管理员可看全部；公开（status=1）所有人可看；草稿仅作者/管理员可看；不存在或逻辑删除不可看。提供 `canView` 与批量 `visibleArticleIds`，给 `getArticleDetail` 和检索二次过滤复用。 |
| `src/main/java/spring/ai/example/spring_ai_demo/rag/service/RagCitationGuard.java` | 新增服务端引用守卫，不能只靠提示词。检查空回答、无证据却带引用、引用越界、有证据却无引用；允许证据不足时回答“无法确定”。引用编号范围以 `evidenceCount` 为准。 |
| `src/main/java/spring/ai/example/spring_ai_demo/rag/service/RagEvidenceCollector.java` | 新增单次请求的证据编号表。初始检索片段先占 `[1]..[n]`，`getArticleDetail` 再查到的片段通过 `register` 追加为 `[n+1]..`，按 `chunkId` 去重；保证模型看到的编号、最终 `sources` 序号、服务端守卫的证据数量三者一致。 |
| `src/main/java/spring/ai/example/spring_ai_demo/rag/service/RagEvidenceRegistry.java` | 新增请求级 collector 注册表。MCP 工具在 HTTP 调用线程中执行，不能只靠 ThreadLocal；ChatClient 把随机 `ragEvidenceKey` 放进 ToolContext → MCP `_meta`，工具层取出 key 找回本次请求的编号表。`open` 生成不可猜的 UUID，`close` 在成功/失败/取消时释放，防止泄漏。 |

### 3.2 修改的生产代码

| 文件 | 改了什么 / 为什么 |
|---|---|
| `controller/AiController.java` | `/api/ai/chat`、`/chat/stream` 从请求属性读取 `role` 并传给 `RagChatService` 的新重载；否则服务层只有 userId，无法区分管理员与普通用户，也拿不到请求属性里的身份。旧的两参入口仍保留给已有内部调用/测试。 |
| `controller/RagAdminController.java` | 管理员调试检索 `/api/admin/rag/search` 原来调用两参 `retrieve(query, topK)`（匿名范围）。现在读取 `userId` 并传 `RagAccessScope.of(userId, role)`，使管理员调试结果与管理员问答的可见范围一致；非管理员仍在入口被 `isAdmin` 拒绝。 |
| `prompt/AiPrompts.java` | 修改 RAG 系统提示词：有资料时要求“每个依赖资料的结论必须带对应 [n]，不得引用不存在的编号”；资料不足必须直接写“无法确定”并说明缺什么；说明 `getArticleDetail` 返回的 `[n]` 与主检索共用编号表。提示词负责让模型尽量合规，`RagCitationGuard` 负责最终硬兜底。 |
| `rag/repository/RagChunkRepository.java` | 新增带 `RagAccessScope` 和可选 `articleId` 的 `searchSimilar` / `findAccessibleChunks`：SQL 的 WHERE 先按范围过滤，避免先全局召回再在 Java 里删导致候选被吞、甚至越权内容进入内存；原有 `searchSimilar(model, vector, limit)` 与 `findAllPublicChunks()` 保留并转调匿名范围，兼容已有调用和测试。管理员不按 visibility/author_id 预过滤；非管理员是 `visibility='PUBLIC' OR author_id=?`；文章 ID 过滤限定 `source_type='BLOG_ARTICLE'`。 |
| `rag/service/RagRetrievalService.java` | 新增 `retrieve(query, scope)`、`retrieve(query, topK, scope)`、`retrieveForArticle(query, articleId, scope)`；向量/BM25 两路都带 scope 与可选 articleId。增加 `visibleOnly` 回查 MySQL 当前状态作为第二道门。增加 rerank 后的 `min-score` 过滤，阻止低于阈值的无关片段成为“证据”。旧的两参调用继续走匿名范围。 |
| `rag/service/RagChatService.java` | 增加带 `role` 的重载；每次问答创建 collector 并注入 ToolContext；同步与 SSE 都在完整回答上调用 `RagCitationGuard.enforce`。SSE 为了保证“不合规回答不先展示给用户”，改为聚合完整回答后一次输出；取消/失败也会记录 QA 日志并在 finally 释放 evidenceKey。`recordQaLog` 使用合并后的证据统计。 |
| `tool/BlogTools.java` | `getArticleDetail` 不再按 1500 字截断整篇正文：先 `articleAccessPolicy.canView` 校验，再用 `question` 调用 `retrieveForArticle`，把返回片段注册到本次请求的 collector 并用全局编号输出。没有权限、没有片段、检索故障均返回明确的“无法确定”。构造函数新增检索/权限/证据注册表依赖。 |
| `tool/BlogMcpTools.java` | MCP 适配层从 `McpSyncRequestContext` 的 `_meta` 中读取 `userId`、`role`、`question`、`ragEvidenceKey` 并传给 `BlogTools.getArticleDetail`；保持 MCP 入口与 HTTP ChatClient 入口使用同一套身份与证据编号。 |

### 3.3 测试文件

| 文件 | 为什么需要 / 覆盖内容 |
|---|---|
| `src/test/.../rag/service/RagCitationGuardTest.java` | 新增 5 个用例：有效引用放行、无证据带引用拦截、越界引用拦截、有证据但无引用时“无法确定”可放行/其他回答拦截、空回答改写。 |
| `src/test/.../rag/service/RagArticleAccessPolicyTest.java` | 新增 5 个用例：公开文章、草稿的作者/管理员/陌生人、文章不存在、批量过滤、空输入不查库。 |
| `src/test/.../tool/BlogToolsTest.java` | 新增 2 个用例：无权用户不能触发文章检索；有权用户得到的详情是检索片段而非整段正文，并且与主检索共用全局 `[1]`、追加 `[2]` 编号，而不是工具自成一派。 |
| `src/test/.../rag/service/RagRetrievalServiceTest.java` | 适配带 scope 的 repository 调用，增加可见性回查的 mock；新增 rerank 低于 `min-score` 被丢弃的用例 `hybridShouldDropRerankResultsBelowEvidenceThreshold`。 |
| `src/test/.../rag/service/RagChatServiceTest.java` | 适配 3 参 chat/stream 与新增依赖；测试角色传递、scope、引用守卫、证据合并、流式聚合、QA 日志等旧期望。 |
| `src/test/.../rag/service/RagContextBuilderTest.java` | 适配新提示词/上下文中的“证据编号”文案，确保 prompt 与 collector 编号口径一致。 |

## 4. 验证记录

本地环境：`JAVA_HOME=D:\jdk17new`，`DB_PORT=3307`；MySQL 3307、PostgreSQL 5433、应用 8081 都在运行。

### 4.1 自动化测试

```powershell
cd D:\spring
$env:JAVA_HOME='D:\jdk17new'
$env:DB_PORT='3307'
.\mvnw.cmd -q test
```

最后结果：**61 tests，0 failures，0 errors，0 skipped**（15 个 surefire 报告）。

### 4.2 运行验证

1. 后台 `mvnw -q -DskipTests package` 打出可执行 jar，停掉占用 jar 的旧 app 后，用 `java -jar` 启动新进程；`8081` 监听正常，admin 登录成功。
2. 为验证重分块/向量更新：`POST /api/admin/rag/ingest?mode=INCREMENTAL` 扫描 2、创建 1（文章 1206），文档从 78 升到 79；`POST /api/admin/rag/reindex` 得到 `scannedDocuments=79, indexed=79, failed=0, chunks=83`；状态查询 `chunkCount=83, embeddedChunkCount=83`。
3. 有证据问题：“炼丹的核心是什么？” → `code=200`，`sources=2`，回答里出现 `[1]`、`[2]`；同时明确说火候控制/丹方细节“无法确定”，没有把不确定内容硬编。
4. 无证据问题：“博客里有没有文章介绍量子计算的最新突破？” → `code=200`，`sources=0`，回答只说明站内搜索没有命中，并主动区分“不是来自博客知识库”的通用介绍。
5. 管理员 `/api/admin/rag/search` 返回 `retrievalMode=hybrid`、`reranker=Xenova/bge-reranker-base/onnx/model_quantized.onnx`，可通过 `rerankScore` 观察最终证据阈值。
6. 未授权调用 `/api/admin/rag/status` 返回 401，说明权限链在控制器层仍然生效。

原始响应保存在 `target/chat-result-final.json`、`target/chat-noevidence-result-final.json`；之前的中间验证在 `target/chat-result-2.json`、`target/chat-noevidence-result-2.json`。新启动日志在 `logs/app-console-guard-final.log`。

## 5. 已知边界与后续可补

- `RagCitationGuard` 是**结构校验**（是否带引用、编号是否越界），不是语义蕴含判定；模型即使引用了存在的编号但张冠李戴，单靠正则无法识别。后续可加“逐条 claim ↔ evidence”的 LLM 校验或小型 NLI，但当前已把“无引用/假编号答案直接展示”的行为堵住。
- 当前采集任务只入库已发布文章；草稿/私密文章的权限过滤是防采集快照过期、下架或逻辑删除后残留向量造成越权，不表示系统会把草稿汇总成可检索知识。若以后要索引草稿，可直接复用 `RagAccessScope` 与 `RagArticleAccessPolicy`。
- SSE 为在展示前拦截不合规答案，已改成先聚合再一次性发出，不再逐 token 实时显示；若将来需要真正流式，需接受“先展示后校验”的权衡或改成结构化协议。
- 绑定编号的 `ragEvidenceKey` 只在服务端生成并随 ToolContext/MCP `_meta` 传递，模型无法自行指定；本次只验证了普通用户和管理员检索链路，没有做人工删除/下架文章后立即查询的端到端攻击测试（逻辑由 `RagArticleAccessPolicy` 及其单元测试覆盖）。
