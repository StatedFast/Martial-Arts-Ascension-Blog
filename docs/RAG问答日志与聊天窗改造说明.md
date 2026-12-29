# RAG 问答日志与聊天窗改造说明

> **存储变更（2026-12-30）**：`rag_qa_log` 和 RAG 其余五张表已迁到 PostgreSQL + pgvector；代码不再读写 MySQL 旧表，旧 QA 日志未迁移。本文的日志字段、加密与接口说明仍然适用，存储位置以 [PostgreSQL-pgvector-RAG存储实现说明](PostgreSQL-pgvector-RAG存储实现说明.md) 为准。

## 1. 这次改了什么

### 1.1 独立的 RAG 问答日志（只留排障需要的关键信息）

新增 `rag_qa_log` 表，由 `RagQaLogService` 在回答成功、失败、流式取消时异步写入。

**明文保存的元数据（便于统计和排障）：**

- `request_id`、`user_id`、`conversation_hash`
- `endpoint`（`CHAT` / `STREAM`）、`status`（`SUCCESS` / `FAILED` / `CANCELLED`）
- `latency_ms`、`first_token_ms`
- `question_chars`、`answer_chars`（完整字符数，不依赖截断后的预览）
- `retrieved_count`、`source_ids`、`top_score`、`retrieval_degraded`
- `created_at`

**加密后保存的内容（AES-256-GCM）：**

- `question_cipher`：问题，最多保留 300 字符
- `answer_cipher`：回答预览，最多保留 600 字符；流式回答只保留上限 + 1 个字符的缓冲区，不保存完整回答
- `error_cipher`：错误信息，最多保留 300 字符

**明确不保存：**

- 完整 prompt、检索上下文、工具调用参数、完整回答（同步回答本身在内存里用于返回，但日志只取预览）
- 会话的原始 `conversationId`；只保存 HMAC-SHA256 摘要 `conversation_hash`
- 问题、回答、错误的明文不会进入 `rag_qa_log`，也不会进入 `RAG_QA_LOG` 文件日志

**节省成本的做法：**

- 只保存元数据和截断预览，不为了“留日志”再调用一次模型做总结
- 在回答结束后异步写文件日志和入库，不阻塞回答
- 流式回答只缓存有上限的预览，不把整段回答额外复制进日志
- 日志入库、文件日志、加密、序列化中的任何异常都被兜底，不能改变原本的问答结果

**加密密钥：**

- 优先使用 `rag.qa-log.encryption-key`（环境变量 `RAG_QA_LOG_KEY`）
- 留空时回退到 `jwt.secret`，通过带用途前缀的 SHA-256 派生 AES 密钥与 HMAC 密钥，和 JWT 签名密钥不直接混用
- 每次加密生成新的 12 字节随机 IV，密文格式为 `v1:base64(iv):base64(ciphertext)`
- 更换密钥后旧密文将无法解密，接口会返回明确提示而不是让整个日志列表报错

### 1.2 管理员查看接口

```
GET /api/admin/rag/qa-logs?page=1&size=20&reveal=false
```

- 仅 `ADMIN` 角色可访问
- 默认 `reveal=false`：不返回问题、回答预览、错误的明文，列表中这些字段为 `null`
- `reveal=true` 时才按字段解密；适合排查时临时查看，不建议长期打开
- `size` 最大 100，分页按 `created_at DESC, id DESC`

### 1.3 通用操作日志不再记录 AI 问答正文

`LogAspect` 仍保留对普通接口的操作日志，但排除以下入口，避免同一份问题/回答明文被 `blog_operation_log` 的“请求参数/返回值”再次保存：

- `AiController` 全量排除
- `RagAdminController.search`
- `RagAdminController.qaLogs`

### 1.4 独立文件与控制台日志

`logger name="RAG_QA_LOG"` 同时挂载 `RAG_QA_FILE` 与 `CONSOLE`：

- 文件：写入 `logs/rag-qa/%d{yyyy-MM-dd}-%i-log.log`，便于按天归档和检索。
- 控制台：输出到应用标准输出，启动服务的终端或 IDEA Console 都能看到 `INFO RAG_QA_LOG - ...`。
- `additivity=false`：不再向根日志重复传播，因此不会因为挂载 `CONSOLE` 而出现两份控制台记录。

两种位置都只有元数据：状态、耗时、首 token 时间、检索条数、字符数、来源文章 ID 等；不写问题、回答、错误正文。

### 1.5 聊天窗拖动与视觉优化

- 标题栏新增拖动手柄，按住标题栏即可拖动（鼠标/触控板/触屏统一使用 Pointer Events）
- 拖动范围会夹在当前视口内，避免拖出屏幕找不回来
- 拖动结果保存到 `localStorage`（`aiAssistantPanelPosition`），刷新后仍在原位置；双击标题栏复位
- 宽度 ≤480px 时保持全屏，不启用拖动，避免与移动端全屏布局冲突
- 关闭按钮等交互控件不触发拖动；拖动时暂停入场动画，手势中不会抖动
- 视觉上重新调整了渐变头部、圆角面板、气泡阴影、欢迎卡片、快捷问题和输入区；支持 `prefers-reduced-motion`

## 2. 新增/修改文件

**新增**

- `src/main/java/spring/ai/example/spring_ai_demo/rag/config/RagQaLogProperties.java`
- `src/main/java/spring/ai/example/spring_ai_demo/rag/model/RagQaLog.java`
- `src/main/java/spring/ai/example/spring_ai_demo/rag/model/RagQaLogEvent.java`
- `src/main/java/spring/ai/example/spring_ai_demo/rag/model/RagQaLogView.java`
- `src/main/java/spring/ai/example/spring_ai_demo/rag/repository/RagQaLogRepository.java`
- `src/main/java/spring/ai/example/spring_ai_demo/rag/service/RagQaLogCrypto.java`
- `src/main/java/spring/ai/example/spring_ai_demo/rag/service/RagQaLogService.java`
- `docs/RAG问答日志与聊天窗改造说明.md`（本文件）

**修改**

- `src/main/java/spring/ai/example/spring_ai_demo/rag/service/RagChatService.java`
- `src/main/java/spring/ai/example/spring_ai_demo/controller/RagAdminController.java`
- `src/main/java/spring/ai/example/spring_ai_demo/interceptor/LogAspect.java`
- `src/main/resources/db/schema.sql`
- `src/main/resources/application.properties`
- `src/main/resources/logback-spring.xml`
- `src/main/resources/static/js/app.js`
- `src/main/resources/static/css/style.css`
- `src/test/java/spring/ai/example/spring_ai_demo/rag/service/RagChatServiceTest.java`（构造器参数同步，未新增断言）

## 3. 配置项

```properties
rag.qa-log.enabled=${RAG_QA_LOG_ENABLED:true}
rag.qa-log.encryption-key=${RAG_QA_LOG_KEY:}
rag.qa-log.max-question-chars=300
rag.qa-log.max-answer-preview-chars=600
rag.qa-log.max-error-chars=300
```

生产环境建议单独设置固定的 `RAG_QA_LOG_KEY`；留空虽然能回退到 `jwt.secret` 正常工作，但日志密钥会随 JWT 密钥一起变化。

## 4. 生效方式与验证

- 2026-12-27 已修复“问答记录只写文件日志、控制台看不到”的问题：`RAG_QA_LOG` 额外挂载 `CONSOLE`，保留独立文件。
- 已在本地执行 `mvnw.cmd -q test`：33 个测试，0 失败、0 错误；`mvnw.cmd -q -DskipTests package` 打包成功；随后重启本地服务（8081）。
- 已实际调用 `POST /api/ai/chat/stream` 验证：返回 HTTP 200 SSE；随后控制台出现 `INFO RAG_QA_LOG - endpoint=STREAM status=SUCCESS ...`，数据库 `rag_qa_log` 新增一条 `contentEncrypted=true` 的记录。
- 管理员日志接口默认查询不返回问答正文；`reveal=true` 时才解密返回。
- `rag_qa_log` 由现有 `spring.sql.init` + `db/schema.sql` 的 `CREATE TABLE IF NOT EXISTS` 在启动时创建。
- 旧的 `blog_operation_log` 中可能已经有改造前的 AI 问答明文，本次没有自动删除或回填加密；如需要应单独做历史数据脱敏/清理。
- RAG 对话历史（ChatMemory）仍按原有会话记忆机制保存，不在本次问答日志的加密范围内。
- 重启服务时仍要带上数据库端口（本地为 `DB_PORT=3307`）和模型密钥；密钥未配置时问答会失败，但不会在日志中打印密钥。
