# RAG 存储升级：PostgreSQL + pgvector 落地说明

> 本文记录 2026-12-30 在本地 `D:\spring` 项目把 RAG 存储从“MySQL + `vector_json` + Java 余弦”升级为 **PostgreSQL + pgvector + HNSW** 的完整过程、新增/修改文件、配置与验证结果。
>
> 沿用本项目的本地工作方式：**没有执行 git commit，也没有 push 到远程**。

## 0. 先说结论

这次只保留一条向量存储路线：**MySQL 存博客源数据，PostgreSQL 存全部 RAG 派生数据、向量和问答日志**。

- 新增独立连接池、schema 初始化和事务封装，不改动原有的 MySQL 数据源、MyBatis 和文章业务。
- 向量由 `LONGTEXT` 中的 JSON 数组升级为 pgvector 的定长 `vector(384)` 列。
- 新增余弦距离 HNSW 索引：`USING hnsw (embedding vector_cosine_ops)`。
- 检索 SQL 在数据库端做 `PUBLIC`、模型、维度过滤，并计算 `1 - (embedding <=> 查询向量)` 作为相似度。
- 共有 **6 张 RAG 表**迁到 PostgreSQL：`rag_document`、`rag_ingestion_run`、`rag_ingestion_checkpoint`、`rag_chunk`、`rag_chunk_embedding`、`rag_qa_log`。
- 自动化测试 **33/33** 通过；应用启动成功，真实数据完成 **78 篇 → 78 chunk → 78 个向量** 的重建，并完成增量新增/更新/删除与 QA 日志复测。
- 本轮只落地 dense vector 路线；**中文 BM25 / 全文检索没有实现**，也没有同时搭 Elasticsearch/OpenSearch。
- MySQL 里旧的 RAG 表没有被删除，代码已不再读写它们；旧 QA 日志没有迁移，作为历史遗留保留。

## 1. 方案选择

### 1.1 为什么要拆成两个数据源

博客的 `blog_article`、`blog_user`、评论、审批等业务表继续放在 MySQL。RAG 的文档、分块、向量、采集审计、QA 日志是可以用原文重建的派生数据，放在 PostgreSQL，便于使用 pgvector 的向量索引。

“不要同时搭两套”的落实方式是：

- 不再把向量写进 MySQL 的 `vector_json`；
- 不再在 Java 里扫描全量向量做余弦排序；
- 原来的 `RagChunkRepository.findSearchableRows(...)` 被改成 `searchSimilar(...)`，调用方 `RagRetrievalService` 也同步改成消费数据库返回的相似度；
- 旧的 MySQL RAG 表仅保留历史数据，不参与新链路。

### 1.2 为什么使用独立 `RagPostgresStore`，而不是再暴露一个 Spring `DataSource`

如果直接注册第二个 `DataSource` Bean，Spring Boot 默认的 MySQL 数据源、MyBatis 和自动配置会出现多个候选，需要重新指定 `@Primary`，改动面大且容易影响原博客业务。

因此：

- `RagPostgresConfiguration` 在内部创建自己的 HikariCP 连接池；
- `RagPostgresStore` 只提供 `jdbcTemplate()` 和专用 `TransactionTemplate`；
- 不把该连接池暴露成 Spring 的 `DataSource`/`JdbcTemplate` Bean；
- MySQL 继续由 Spring Boot 自动配置和 MyBatis 使用；
- RAG 仓储统一通过 `RagPostgresStore.jdbcTemplate()` 访问 PostgreSQL；
- `RagChunkRepository.replaceChunks(...)` 用 `ragStore.inTransaction(...)` 保证“删旧 chunk、写新 chunk、写新向量”在 PostgreSQL 的同一个事务中完成，不能直接加普通 `@Transactional`（那会绑定到默认的 MySQL 事务管理器）。

## 2. 依次做了什么、每一步的目的

1. **确认现状和边界**
   - 原有 RAG 表在 MySQL，`rag_chunk_embedding.vector_json` 是 `LONGTEXT`，检索是全量加载后在 Java 里算余弦。
   - 本机没有可直接用的 PostgreSQL 客户端/服务端，需要先搭建一个可运行的本地 pgvector 环境。
2. **准备本地 PostgreSQL 与 pgvector 运行环境**
   - 在 `D:\spring\pgtools` 解压 Python pgserver 包与 pgvector 0.6.2 二进制；
   - 初始化 PostgreSQL 16.2 数据目录，实例端口 `5433`，只监听 `localhost`；
   - 创建数据库 `blog_rag`，启用 `vector` 扩展；
   - 将时区目录补齐到 PostgreSQL 安装目录的 `share/postgresql/timezone`，解决 `invalid value for parameter "TimeZone"`；
   - 目的：让开发机可以立刻做真实 SQL 验证。`pgtools/` 仅是本地运行目录，已加入 `.gitignore`，不提交。
3. **建立 PostgreSQL RAG schema**
   - 新建 `db/rag-postgres-schema.sql`，包含六张表、外键、唯一约束、普通索引和 HNSW 索引；
   - `rag_chunk_embedding.embedding` 使用 `vector({{embedding_dimension}})`，启动时由 `rag.embedding.dimension` 渲染（当前 384）；
   - 目的：数据库层直接约束向量维度，且 HNSW 建索引时必须有明确维度。
4. **增加 RAG 数据源配置**
   - 新增 `RagPostgresProperties`、`RagPostgresConfiguration`、`RagPostgresStore`；
   - 配置 URL、账号、密码、连接池大小、schema 初始化开关和 `hnsw.ef_search`；
   - 每个 RAG 连接通过 Hikari 的 `connectionInitSql` 执行 `SET hnsw.ef_search = 100`，只影响 PostgreSQL 连接；
   - 启动时执行 `CREATE EXTENSION IF NOT EXISTS vector`、检查已有 `embedding` 列维度是否与配置一致，再执行 schema 脚本；
   - 目的：自动初始化、维度不匹配时快速失败、连接池和事务边界清晰。
5. **把 RAG 仓储迁到 PostgreSQL**
   - `RagDocumentRepository`、`RagChunkRepository`、`RagIngestionRunRepository`、`RagQaLogRepository` 从默认 `JdbcTemplate` 改为 `RagPostgresStore.jdbcTemplate()`；
   - `RagIngestionRunRepository` 的增量游标 upsert 从 `ON DUPLICATE KEY UPDATE` 改成 PostgreSQL 的 `ON CONFLICT (...) DO UPDATE`；
   - chunk 整文档替换写入 `embedding` 时使用 `CAST(? AS vector)`；
   - 目的：CRUD 与审计、问答日志全部走同一条 PostgreSQL 路线，不保留 MySQL 双写。
6. **把向量检索下推到数据库**
   - `RagChunkRepository.searchSimilar(model, queryVector, limit)` 执行带过滤的近似检索，返回 `RagChunkSearchRow(chunkId, ..., score)`；
   - `RagRetrievalService` 先调用 embedding，再向 pgvector 取候选；Java 只做阈值、每篇文章上限和最终 topK；
   - 候选池 = `max(topK × candidateMultiplier, minCandidateLimit)`，默认 topK=5 时为 20；
   - 目的：数据库只把相近候选返回，避免把所有 chunk 向量拉进 JVM。
7. **处理 MySQL 本地 schema**
   - 从 `db/schema.sql` 删除六张 RAG 表的建表语句（包括原 `rag_qa_log`）；MySQL 旧库中的既有表不执行 `DROP`，保留历史数据，但新代码不再读写；在干净环境中 MySQL 不再创建 RAG 表；
   - 目的：新部署只走 PostgreSQL；已有本地库不执行破坏性 `DROP`。
8. **适配测试与回归**
   - 把检索单测改为验证候选上限、MySQL 不再读取 embedding；新增候选倍率配置；
   - 修复 `McpClientInitializer` 在 MOCK 测试环境自连不到 8081 时导致 `contextLoads` 失败的问题（只在测试/启动初期 WARN，不影响生产请求）；
   - 目的：单测与 Spring 上下文都能跑通。
9. **构建、启动与端到端验证**
   - `mvnw test`、`mvnw package`，启动 jar；
   - 通过管理员接口执行 FULL、reindex、增量新增/更新/删除、搜索、问答日志查询；
   - 用 psql 检查表数据、HNSW 索引和查询计划；
   - 目的：不只证明“能编译”，还证明 PostgreSQL 真的接入了原有采集、检索和问答链路。

## 3. 新增代码与配置文件

| 文件 | 作用 |
|---|---|
| `src/main/java/spring/ai/example/spring_ai_demo/rag/config/RagPostgresProperties.java` | 绑定 `rag.postgres.*`：URL、用户名、密码、连接池参数、schema 初始化开关、`hnsw-ef-search`。 |
| `src/main/java/spring/ai/example/spring_ai_demo/rag/config/RagPostgresConfiguration.java` | 创建 RAG 专用 HikariCP（不注册为 Spring DataSource Bean），设置 `connectionInitSql` 的 `hnsw.ef_search`，读取 schema、替换向量维度、初始化并返回 `RagPostgresStore`。 |
| `src/main/java/spring/ai/example/spring_ai_demo/rag/repository/RagPostgresStore.java` | 封装 RAG 的 `JdbcTemplate`、`DataSourceTransactionManager`、`TransactionTemplate`；提供专用事务方法 `inTransaction`；`initializeSchema` 创建 pgvector 扩展、校验向量列维度、执行建表脚本。 |
| `src/main/resources/db/rag-postgres-schema.sql` | 六张 RAG 表的 PostgreSQL DDL、外键、唯一约束、普通索引、余弦距离 HNSW 索引；预留 `{{embedding_dimension}}` 占位符。 |
| `.gitignore`（新增忽略项） | 忽略本地 `pgtools/`（PostgreSQL/pgvector 二进制、数据目录和下载缓存）和控制台日志，避免把 100 MB 级本机运行环境误提交。 |

## 4. 修改的已有文件

| 文件 | 改动 |
|---|---|
| `pom.xml` | 增加 `org.postgresql:postgresql`（runtime）驱动依赖，版本由 Spring Boot 管理。 |
| `src/main/resources/application.properties` | 增加 `rag.postgres.*` 配置；增加检索候选池 `candidate-multiplier=4`、`min-candidate-limit=20`。 |
| `src/main/resources/db/schema.sql` | 删除六张 RAG 表的 MySQL 建表语句，末尾注明已迁移到 PostgreSQL；保留博客业务表。 |
| `rag/repository/RagDocumentRepository.java` | 改为通过 `RagPostgresStore.jdbcTemplate()` 读写文档、分页、清理。 |
| `rag/repository/RagChunkRepository.java` | chunk/embedding 写入走 PostgreSQL 事务；向量写入 `vector` 列；新增 `searchSimilar(...)` 用 `<=>` 的余弦距离排序并返回 score。 |
| `rag/repository/RagIngestionRunRepository.java` | 连接切换到 PostgreSQL；增量 checkpoint 的 upsert 语法改成 `ON CONFLICT`。 |
| `rag/repository/RagQaLogRepository.java` | QA 日志的读写切换到 PostgreSQL。 |
| `rag/repository/RagPostgresStore.java`（新增） | 见上表。 |
| `rag/model/RagChunkSearchRow.java` | 从 `float[] embedding` 改为 `double score`（数据库已计算余弦相似度）。 |
| `rag/config/RagRetrievalProperties.java` | 新增 `candidateMultiplier`、`minCandidateLimit`。 |
| `rag/service/RagRetrievalService.java` | 先取候选再过滤；相似度直接取数据库结果；保留阈值、每篇最多片段数、最终 topK。 |
| `src/test/java/.../rag/service/RagRetrievalServiceTest.java` | mock 改为 `searchSimilar(model, vector, 20)`，断言排序、阈值、每篇限流和候选数量。 |
| `config/McpClientInitializer.java` | 捕获 MCP 自连接初始化失败并 WARN，修复测试环境 contextLoads，同时让启动初期不致命；连接地址与服务一致时仍正常初始化。 |

## 5. 数据模型与向量检索细节

### 5.1 六张表

- `rag_document`：采集清洗后的规范化文档（正文 blocks、plain_text、hash、来源元数据）。
- `rag_ingestion_run`：每次全量/增量/重索引的任务审计。
- `rag_ingestion_checkpoint`：增量采集游标（源库本地时间）。
- `rag_chunk`：分块结果，属于文档的派生数据，`ON DELETE CASCADE`。
- `rag_chunk_embedding`：`chunk_id`、`model`、`dimension`、`embedding vector(384)`，对 chunk 级联删除。
- `rag_qa_log`：问答元数据 + AES-GCM 密文（问题/回答预览/错误），不存完整 prompt 或完整上下文。

### 5.2 向量类型与索引

```sql
embedding vector(384) NOT NULL
CREATE INDEX idx_rag_chunk_embedding_hnsw
  ON rag_chunk_embedding USING hnsw (embedding vector_cosine_ops);
```

- 距离运算符 `<=>` 是 cosine distance；
- 相似度统一为 `1 - (embedding <=> query_vector)`；
- `vector(384)` 的维度由 `rag.embedding.dimension` 唯一决定；如果已有列的维度和当前配置不同，`RagPostgresStore.initializeSchema` 会直接报错，避免把不同维度写进同一个 HNSW 索引。
- 换 embedding 模型/维度时，需要重建向量表（至少清空 `rag_chunk_embedding`）并重新调用 `/api/admin/rag/reindex`。

### 5.3 检索 SQL

```sql
SELECT c.id AS chunk_id, c.document_id, c.source_type, c.source_id,
       c.title, c.heading_path, c.chunk_text, d.canonical_url,
       1 - (e.embedding <=> CAST(? AS vector)) AS score
FROM rag_chunk c
JOIN rag_document d ON d.id = c.document_id
JOIN rag_chunk_embedding e ON e.chunk_id = c.id
WHERE d.visibility = 'PUBLIC'
  AND e.model = ?
  AND e.dimension = ?
ORDER BY e.embedding <=> CAST(? AS vector)
LIMIT ?;
```

- `WHERE` 过滤掉非 PUBLIC、非当前模型、维度不匹配的向量；
- HNSW 只负责产生候选，Java 再执行 `min-score`（默认 0.08）、每篇最多 2 个片段、最终 topK（默认 5）；
- 候选池放大到 20 是为了降低过滤后候选不够的风险；
- `hnsw.ef_search` 在 RAG 连接初始化时设置为 100（pgvector 0.6.x 默认 40），通过 `rag.postgres.hnsw-ef-search` 可调。

> 边界：HNSW 是近似检索，过滤条件是在取候选之后并在 SQL 中 JOIN/WHERE 完成；在过滤非常严格的数据集上，可能需要在更大的候选池 / partial index / pgvector 0.8 的 iterative scan 之间做取舍。本轮是百级文档和简单 `PUBLIC` 过滤，不引入这些额外复杂度。

## 6. 配置与本地运行

### 6.1 关键配置

```properties
rag.postgres.url=${RAG_DB_URL:jdbc:postgresql://localhost:5433/blog_rag}
rag.postgres.username=${RAG_DB_USERNAME:postgres}
rag.postgres.password=${RAG_DB_PASSWORD:}
rag.postgres.maximum-pool-size=10
rag.postgres.minimum-idle=1
rag.postgres.connection-timeout-ms=10000
rag.postgres.pool-name=rag-postgres
rag.postgres.initialize-schema=${RAG_PG_INIT_SCHEMA:true}
rag.postgres.schema-location=classpath:db/rag-postgres-schema.sql
rag.postgres.hnsw-ef-search=${RAG_PG_HNSW_EF_SEARCH:100}

rag.retrieval.candidate-multiplier=4
rag.retrieval.min-candidate-limit=20
```

MySQL 原配置不变，只是本地经 `DB_PORT=3307` 指向已有的 MySQL 8 实例。

### 6.2 本地 PostgreSQL 路径（仅本机）

- PostgreSQL 16.2：`D:\spring\pgtools\pgserver-pkg\pgserver\pginstall\bin\`
- 数据目录：`D:\spring\pgtools\pgdata`
- 端口：`5433`，数据库：`blog_rag`，用户：`postgres`（本地 trust 认证，无密码）
- pgvector：0.6.2
- 启动/停止：

```powershell
$pgbin = 'D:\spring\pgtools\pgserver-pkg\pgserver\pginstall\bin'
& "$pgbin\pg_ctl.exe" -D 'D:\spring\pgtools\pgdata' -l 'D:\spring\pgtools\pg.log' start
& "$pgbin\pg_ctl.exe" -D 'D:\spring\pgtools\pgdata' stop
```

> 这组二进制和数据目录是我为本地验证安装的，`pgtools/` 不会进入仓库。生产/云端需要单独安装 PostgreSQL + pgvector，并用环境变量配置 `RAG_DB_URL`、`RAG_DB_USERNAME`、`RAG_DB_PASSWORD`；不要在生产使用 trust 认证。

### 6.3 应用启动

```powershell
$env:JAVA_HOME = 'D:\jdk17new'
$env:DB_PORT = '3307'
# 按需设置 RAG_DB_URL / RAG_DB_USERNAME / RAG_DB_PASSWORD
.\mvnw.cmd spring-boot:run
# 或运行已打包的 jar
```

`RAG_PG_INIT_SCHEMA=true` 时应用启动会自动创建 `vector` 扩展并执行 schema；如果生产由 DBA 预先建表，可设为 `false`，但必须提前存在 pgvector 扩展、表和 HNSW 索引。

## 7. 实际验证记录

### 7.1 自动化测试

- `.\mvnw.cmd test`（`JAVA_HOME=D:\jdk17new`、`DB_PORT=3307`、MCP 测试环境缺省 8081）：
  - **Tests run: 33, Failures: 0, Errors: 0, Skipped: 0**
  - 两套连接池都成功启动：HikariPool-1（MySQL）和 rag-postgres（PostgreSQL）。
- `.\mvnw.cmd -q -DskipTests package` 成功，产出 `target\Martial-Arts-Ascension-Blog-0.0.1-SNAPSHOT.jar`（约 79.5 MB）。
- 应用 PID 25244 在 8081 启动；PostgreSQL 5433 正常监听。

### 7.2 全量采集与向量重建

管理员 `POST /api/admin/rag/ingest?mode=FULL`：

- `status=SUCCESS`，`scanned=78`，`created=78`，`failed=0`；
- `/status`：`documentCount=78`、`chunkCount=78`、`embeddedChunkCount=78`、`embeddingCount=78`、`embeddingModel=local-hash-v4-384`、`publishedArticleCount=78`；
- psql 复核：`rag_document=78`、`rag_chunk=78`、`rag_chunk_embedding=78`。
- `POST /api/admin/rag/reindex`：`scannedDocuments=78`、`indexedDocuments=78`、`failedDocuments=0`、`chunks=78`、`errors=[]`。

### 7.3 真实 SQL 检索

管理员 `POST /api/admin/rag/search`，请求体：

```json
{"query": "pgvector 临时验证-002345", "topK": 3}
```

- 返回 HTTP/业务 code 200，`count=3`；
- 临时文章 `articleId=1205` 的 chunk 排第一，score 约 0.8339；更新正文后同一 query 的 top1 仍为 `articleId=1205`，score 约 0.7794（标题已更新），证明 chunk 和向量被整体替换。
- 另一次查询 `Linux 常用命令` 返回的是修仙文章片段，因为本地 embedding 是 `local-hash-v4-384`，语义能力有限；这是检索质量问题，不是 pgvector 存取问题。

### 7.4 增量同步全生命周期

通过真实文章接口创建临时文章 `id=1205`，逐步验证：

| 步骤 | 源文章操作 | 增量采集结果 | 状态 |
|---|---|---|---|
| 新增 | `POST /api/articles`，status=1 发布 | `created=1` | /status：docs=79，chunks=79，embedded=79 |
| 更新 | `PUT /api/articles/1205` 修改正文和标题 | `updated=1` | 检索 top1 仍是 1205，标题/摘要已替换 |
| 删除 | `DELETE /api/articles/1205` | `removed=1` | /status 回到 docs=78，chunks=78，embedded=78；psql 查 `rag_document` 中 source_id=1205 为 0 |

临时文章只用于验证，验证后已删除。该过程同时证明：源库（MySQL）文章变化 → 采集 → PostgreSQL chunk/embedding 的增删改保持同步。

### 7.5 QA 日志

- 调用一次 `/api/ai/chat` 成功（业务 code=200，返回 5 个检索来源）。
- `/api/admin/rag/qa-logs?page=1&size=3`：`total=1`，`id=1`、`status=SUCCESS`、`questionChars=11`、`answerChars=76`、`retrievedCount=5`、`latencyMs=2134`。
- 说明 `RagQaLogRepository` 已经成功写入 PostgreSQL 的 `rag_qa_log`；旧的 MySQL `rag_qa_log` 不再被该接口读取（未迁移旧日志）。

### 7.6 HNSW 索引验证

78 行属于很小的数据集，默认执行计划选择顺序扫描 + 排序，这是 PostgreSQL 基于成本的正常行为，**不代表索引没建**。在事务中关闭顺序扫描和排序作验证：

```sql
BEGIN;
SET LOCAL enable_seqscan = off;
SET LOCAL enable_sort = off;
EXPLAIN (COSTS OFF)
SELECT c.id,
       1 - (e.embedding <=> (SELECT embedding FROM rag_chunk_embedding LIMIT 1)) AS score
FROM rag_chunk c
JOIN rag_document d ON d.id = c.document_id
JOIN rag_chunk_embedding e ON e.chunk_id = c.id
WHERE d.visibility = 'PUBLIC' AND e.model = 'local-hash-v4-384'
ORDER BY e.embedding <=> (SELECT embedding FROM rag_chunk_embedding LIMIT 1)
LIMIT 5;
ROLLBACK;
```

执行计划中可以看到：

```text
Index Scan using idx_rag_chunk_embedding_hnsw on rag_chunk_embedding e
  Order By: (embedding <=> $1)
```

说明 HNSW 索引确实可用。上线数据量变大后，优化器会自行选择该索引。

## 8. 已知边界与注意事项

1. **旧数据没有做表级迁移**：MySQL 旧 `rag_*` 六张表仍在原库里，但新代码不读不写，也没有写旧的 QA 日志迁移脚本。`rag_document`、chunk、embedding 属于可重建派生数据，本次通过 FULL 重建；如果旧 QA 日志要保留，需要单独导出/导入。
2. **不残留双写路线**：新代码只有 PostgreSQL 一套 RAG 访问路径，没有 `vector_json` 的 fallback；`RagVectors.cosine` 仍可能作为通用工具/旧测试使用，但检索链路不再调用它。
3. **维度变更需要重建**：`vector(384)` 是 DDL 固定列类型，修改 `rag.embedding.dimension` 时启动会检测到不一致并报错，需要先清空/重建向量表再 reindex。
4. **HNSW 过滤取舍**：过滤越严格，单个 HNSW 候选集里有效结果可能越少；候选池倍率/下限与 `ef_search` 可调。数据规模明显增大、过滤更复杂后再考虑 partial index、分区或 pgvector 新版本的迭代扫描。
5. **本地 embedding 的质量边界**：当前默认 `local-hash-v4-384` 是离线可跑的词面/哈希向量，不是强语义模型。接真实 embedding 时只需改 `RAG_EMBEDDING_*` 配置并重建向量。
6. **BM25 未落地**：本轮没有中文分词和 BM25 混合检索；按用户的“第一版选一条路线”要求，只把 dense vector 路线跑通。未来可以在同一 PostgreSQL 上用 `pg_trgm` / 中文分词扩展做全文检索，再接 RRF 混合排序，或另选 OpenSearch。
7. **本地 PostgreSQL 安全**：当前 `pg_hba` 是本机 trust，且无密码，适合本机学习；不要照搬到公网或生产。部署时设密码、限制网络、备份 `pgdata`。

## 9. 面试口径（约 60–90 秒）

> 我把 RAG 的存储做成 MySQL 源库 + PostgreSQL 派生的双存储：博客文章仍以 MySQL 为准，`rag_document`、chunk、向量、采集审计和问答日志迁到 PostgreSQL + pgvector。用独立 Hikari 连接池和 `RagPostgresStore` 封装第二个数据源，避免影响原来的 MySQL/MyBatis 自动配置；chunk 的整体替换通过 PostgreSQL 专用 `TransactionTemplate` 保证原子性。
>
> 向量列是定长 `vector(384)`，按 `embedding <=> query_vector` 的余弦距离排序，并建了 `vector_cosine_ops` 的 HNSW 索引。SQL 先过滤 `visibility=PUBLIC`、当前模型和维度，再取候选；Java 只做最低相似度、每篇限流和 topK。HNSW 的 `ef_search` 通过连接池 init SQL 设置。
>
> 验证上：33 个自动化测试通过；真实数据 78 篇重建成功；临时文章做了新增、修改、删除的增量同步；postgres 表格计数和 psql 查询一致；关闭顺序扫描后执行计划确认用到了 HNSW 索引；QA 日志也实际写入了 PostgreSQL。文档里也记录了取舍：没有做 BM25，旧 MySQL RAG 表不删但不使用，HNSW 过滤和本地哈希向量的质量要如实说明。

## 10. 关键文件速查

- 数据库 schema：`src/main/resources/db/rag-postgres-schema.sql`
- RAG 数据源：`.../rag/config/RagPostgresProperties.java`、`.../rag/config/RagPostgresConfiguration.java`、`.../rag/repository/RagPostgresStore.java`
- 向量读写和检索：`.../rag/repository/RagChunkRepository.java`、`.../rag/repository/RagDocumentRepository.java`、`.../rag/repository/RagIngestionRunRepository.java`
- QA 日志：`.../rag/repository/RagQaLogRepository.java`
- 检索业务：`.../rag/service/RagRetrievalService.java`、`.../rag/config/RagRetrievalProperties.java`
- 单元测试：`src/test/java/.../rag/service/RagRetrievalServiceTest.java`
- 配置：`src/main/resources/application.properties`（`rag.postgres.*`、`rag.retrieval.candidate-*`）
- 旧文档入口：[RAG采集与清洗实现说明](RAG采集与清洗实现说明.md)、[RAG分块检索与问答实现与验证记录](RAG分块检索与问答实现与验证记录.md)
