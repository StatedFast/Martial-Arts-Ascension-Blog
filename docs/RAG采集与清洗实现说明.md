# RAG 第一步：文章采集与清洗实现说明

本文记录博客 RAG 第一步“把文章变成可追溯、可重复处理的规范化文档”的实现。第一步的范围到 `rag_document` 为止，**不含切块、向量化、检索与生成**。实现完成后，后续分块器可以直接消费这里保存的结构化块和标题路径。

> 后续第二步（分块、向量检索、带 [n] 资料约束的问答）已经另行落地并验证，见 [RAG分块检索与问答实现与验证记录](RAG分块检索与问答实现与验证记录.md)。本文中“当前不含…… / 下一步”等表述均指第一步完成时的状态。

> **存储变更（2026-12-30）**：RAG 的六张表（包括 `rag_document`）已从 MySQL 迁到 PostgreSQL + pgvector，代码不再读写 MySQL 旧表；旧表保留但旧 QA 日志未迁移。本文的数据处理语义仍然有效，表创建位置和检索方式以 [PostgreSQL-pgvector-RAG存储实现说明](PostgreSQL-pgvector-RAG存储实现说明.md) 为准。

## 1. 这一层解决了什么

目标不是把数据库某些列拼成一段字符串，而是把一篇文章稳定地转换为：

- 可追溯的源标识：`source_type + source_id`、原文链接、源格式；
- 可检索的元数据：标题、摘要、作者、分类、标签、可见性、创建/更新时间；
- 可继续分块的正文结构：`RagBlock` 列表和标题路径，而不只是裸文本；
- 可判定是否变化的指纹：`content_hash`；
- 可审计的结果：每次同步的扫描、新增、更新、跳过、删除、失败数量；
- 可恢复的增量：失败不推进游标，下一次会重新扫描这一批变化。

当前把规范化结果存放在项目已有的 MySQL 中，表为 `rag_document`。源文章仍以 `blog_article` 为唯一事实来源，RAG 表是派生数据，可以清空后由 `FULL` 重建。

## 2. 代码入口与数据流

```text
blog_article + blog_user
        │ 只读采集投影（显式过滤 deleted/status）
        ▼
RagArticleSourceRepository
        │ ArticleSourceRecord
        ▼
ContentCleaner ──► 格式识别 ──► HTML / Markdown / 纯文本解析器
        │ CleanedContent(sourceFormat, blocks, plainText)
        ▼
RagDocumentNormalizer ──► 元数据补齐、时间转换、内容指纹
        │ RagDocument
        ▼
RagIngestionService ──► 比较指纹 ──► insert / update / skip / delete
        │
        ├──► rag_document（规范化文档）
        ├──► rag_ingestion_run（每次同步审计）
        └──► rag_ingestion_checkpoint（增量游标）
        ▲
        ├── RagAdminController（管理员手动触发、查看）
        └── RagIngestionScheduler（默认关闭，可开启定时）
```

关键文件：

| 职责 | 文件 |
| --- | --- |
| 接口 | `src/main/java/spring/ai/example/spring_ai_demo/controller/RagAdminController.java` |
| 编排 | `src/main/java/spring/ai/example/spring_ai_demo/rag/service/RagIngestionService.java` |
| 源读取 | `src/main/java/spring/ai/example/spring_ai_demo/rag/repository/RagArticleSourceRepository.java` |
| 清洗入口 | `src/main/java/spring/ai/example/spring_ai_demo/rag/clean/ContentCleaner.java` |
| HTML 清洗 | `src/main/java/spring/ai/example/spring_ai_demo/rag/clean/HtmlContentCleaner.java` |
| Markdown 清洗 | `src/main/java/spring/ai/example/spring_ai_demo/rag/clean/MarkdownContentCleaner.java` |
| 规范化与指纹 | `src/main/java/spring/ai/example/spring_ai_demo/rag/normalize/RagDocumentNormalizer.java` |
| 派生文档表访问 | `src/main/java/spring/ai/example/spring_ai_demo/rag/repository/RagDocumentRepository.java` |
| 建表 DDL | `src/main/resources/db/schema.sql` 第 188 行起 |
| 配置项 | `src/main/resources/application.properties` 第 33 行起 |

## 3. 采集：从源表读取什么、如何分页

这里的“采集”是从项目自己的 MySQL 博客源表构造一个稳定投影，不是爬虫。以后要接外部站点时，可在这一层前增加适配器，只要最终产出 `ArticleSourceRecord`，后面的清洗与落库可以复用。

### 3.1 字段映射

| 规范化字段 | 来源与规则 |
| --- | --- |
| `source_type / source_id` | 固定 `BLOG_ARTICLE` + `blog_article.id`，唯一键保证幂等 |
| `title` | `blog_article.title` 去空白与零宽字符，空标题回退“未命名文章”，截断到 255 |
| `summary` | 优先文章自身 `summary`；先剥 HTML 标签并折叠空白，再截断到 500；为空时从正文第一条非标题、非代码块摘录 200 字 |
| `author_id / author_name` | 左连接 `blog_user`，作者展示名 `COALESCE(NULLIF(TRIM(u.nickname), ''), u.username)`；空值回退“未知作者” |
| `category` | 去空白；空值回退“未分类”，截断到 64 |
| `tags` | 按逗号、顿号、分号或换行拆分，去 `#` 前缀，按小写去重且保留首次出现的写法，最多 30 个，每个最多 64 字符 |
| `visibility` | 当前公开博客只把已发布文章纳入，派生文档标记 `PUBLIC` |
| `source_format` | 清洗时识别出的 `HTML / MARKDOWN / PLAIN_TEXT` |
| `canonical_url` | 与项目文章页路由一致的 `/article/{id}` |
| `source_created_at / source_updated_at` | 源库本地时间按 `Asia/Shanghai` 解释为 `Instant`，再以 UTC 写入 `DATETIME(6)`；缺失时相互回退，再缺失用本次 `indexedAt` |
| `blocks_json / plain_text` | 清洗结果；`blocks_json` 是结构化块数组，`plain_text` 是便于后续展示或简单检索的文本 |
| `content_hash / schema_version` | 规范化内容指纹和清洗规则版本，当前为 `rag-clean-v1` |
| `indexed_at` | 本次处理的 UTC 时间，不参与内容指纹 |

采集 SQL 用 `JdbcTemplate` 显式写出字段与过滤条件，没有使用 MyBatis-Plus 的自动逻辑删除拦截。原因是增量同步**必须看见草稿和已逻辑删除的文章**，才能删除它们曾经进入知识库的派生文档；如果拦截器自动加上 `deleted=0`，下架动作就会变成“看不见”。

全量查询条件：`deleted = 0 AND status = 1`，按 `id` 递增，`id > 上次游标`，每批 100 条。这样不会一次把所有正文读入内存。

增量查询条件：`update_time >= 起点`，并按 `(update_time, id)` 做稳定游标分页。增量查询**不过滤**状态和逻辑删除，后续由服务层判断：已发布则新增/更新/跳过，非发布则尝试删除对应派生文档。

### 3.2 为什么把时间分成两种

- 增量游标保存源库本地时间，和 `blog_article.update_time` 使用同一套时钟语义，避免应用与数据库时区不一致造成错位。
- 供展示、检索的 `Instant` 才做时区换算，并统一以 UTC 落库。
- 增量起点会先往前重叠 2 分钟（`rag.ingest.incremental-overlap-minutes`），防止晚提交事务或边界值漏读；重叠的代价只是重复扫描，指纹比较会将其跳过。

增量模式依赖源表在修改时刷新 `update_time`。如果某条写入路径改了状态却没有刷新时间，增量可能漏掉；每日 `FULL` 对账用于兜底这类问题和硬删除。若源库本身保证不了这个约定，应先修写入路径，而不是在消费端猜。

## 4. 清洗：先把内容变成结构，再谈分块

### 4.1 第一步是识别格式

`ContentFormatDetector` 先剥 BOM，再按以下顺序判断：

1. 出现 Markdown 信号（围栏代码、ATX 标题、列表、引用、GFM 表格、链接/图片、粗体）→ `MARKDOWN`；
2. 出现块级 HTML 标签（`article/section/div/p/h1-h6/ul/ol/pre/table/blockquote/figure`）→ `HTML`；
3. 其余 → `PLAIN_TEXT`。

这里刻意不按“正文里有一个 `<`”判定 HTML，以免数学公式、比较符号把纯文本误送进 HTML 解析器。真实博客里有 79 篇纯文本和 2 篇 Markdown；该识别是启发式规则，新增编辑器格式时应补样例测试。

### 4.2 三种正文解析器

**HTML（Jsoup DOM 遍历）**

- 解析 body fragment，并移除 `script/style/noscript/template/nav/footer/header/aside/form/button/input/select/textarea/iframe/svg/canvas/object/embed`、`hidden`、`aria-hidden=true` 等非正文噪声；
- 不直接对整个 HTML 调 `text()`，因为那样会丢失标题层级、列表边界和代码缩进；
- 输出块类型：`HEADING / PARAGRAPH / LIST_ITEM / CODE / TABLE / QUOTE`；
- `<pre>` 用 `wholeText()` 保留缩进；表格转成 Markdown 表格文本，单元格里的 `|` 转义；
- 图片若带 alt，转成 `[图片: alt]`；没有 alt 不留空噪声；
- 维护标题栈生成 `headingPath`，让后续块知道自己在哪个章节下。

**Markdown（CommonMark AST + GFM 表格扩展）**

- 用 CommonMark 解析而不是按行正则切分，因此围栏代码块里的 `#`、`-` 不会被误认成标题或列表；
- 输出同一套块模型；列表项前缀保留 `- ` / `n. `，表格同样转成规范文本；
- 内联代码、图片 alt、软换行/硬换行有单独处理。

**纯文本**

- 保留段落空行，统一 `CRLF → LF`，去行尾空白和多余空行，压缩连续空行为一个段落分隔；
- 按空行切成 `PARAGRAPH` 块，保存进同样的 `blocks`；
- 不把纯文本直接当 HTML 处理，避免正文里出现 `<` 时被吃掉。

### 4.3 空白与标题路径

- 行内文本（标题、段落、列表项、表格单元格）把所有空白（含不换行空格、全角空格）压成一个空格，并移除零宽字符；
- 代码文本单独归一化：保留缩进和内部空行，只去行尾空白、首尾空行与 BOM；
- 标题用栈维护层级：遇到同级或更高级标题时弹出旧章节。非标题块继承当前标题路径，便于后续按章节组织上下文。

### 4.4 清洗结果的数据形态

`RagBlock` 的字段是：`ordinal / type / text / headingPath / headingLevel`。它是“可继续处理的语义块”，不是最终向量 chunk。这样设计将两个决定解耦：

- 现在可以验证解析是否正确、是否保留结构和标题；
- 后续可独立调整 chunk 大小、重叠、按标题合并、代码/表格不拆等策略，而不必重新从原始文章解析。

## 5. 规范化与幂等

### 5.1 内容指纹

`content_hash` 不是对原始文章字节做哈希，而是对规范化后的可检索内容做 SHA-256。参与字段包括：

- 规则版本、来源类型与 id、标题、摘要、作者、分类、标签；
- 可见性、源格式、canonical URL；
- 每个块的顺序、类型、标题层级、标题路径、文本。

**不参与**的字段包括源更新时间、本次 `indexedAt`。因此阅读量变化或超时重扫不会被误判为正文变化。反过来，清洗规则本身变化不一定改变源文章：这时应提升 `schema_version`，然后手动跑一次 `FULL` 重建。仅改变代码不跑全量，旧文档不会自动重算。

### 5.2 写入策略

对每篇已发布文章依次执行：

1. 清洗并规范化，算指纹；
2. 查已有 `content_hash`；
3. 不存在则 `INSERT`，计数 `created`；
4. 相同则 `SKIP`，计数 `skipped`；
5. 不同则 `UPDATE`，计数 `updated`。

唯一键 `(source_type, source_id)` 保证同一篇文章只会有一条规范文档。单篇文章失败会记入失败数，继续处理其他文章；有失败时增量游标**不推进**，宁可下轮重复扫描，也不跳过失败文章。

### 5.3 三种表

| 表 | 用途 |
| --- | --- |
| `rag_document` | 规范化文档；核心内容字段为 `blocks_json`、`plain_text`、`content_hash`，源标识唯一 |
| `rag_ingestion_run` | 每次运行的审计：模式、状态、起止时间、七类计数、截断后的错误信息 |
| `rag_ingestion_checkpoint` | `blog_article:incremental` 的源库本地时间游标 |

`blocks_json` 用 `LONGTEXT` 存 JSON 文本而不是另建块表。当前查询主要按文档粒度进行，块模型还必须保留标题路径等嵌套信息；存 JSON 可减少过早的关系建模。若以后需要按块检索、跨文档统计或局部更新，再拆出 `rag_document_block` 表也不迟。

## 6. 全量、增量、失败与并发

### 6.1 全量 `FULL`

- 按 id 分页扫描所有当前已发布且未删除的文章；
- 每篇走同一套幂等写入；
- 扫描结束后，把库中已有的派生 `source_id` 集合与本次见到的已发布集合比较，差集就是已下架/草稿/硬删除造成的陈旧文档，批量删除；
- 全量不负责推进增量游标。

全量是与并发发布存在竞态的：如果一篇文章在扫描到它的 id 之后、删除陈旧文档之前才被发布，本次可能不会保留它。这是当前实现“百级文章、每日低峰全量兜底”的已知边界；后续可加运行快照、版本号或删除前复核来收紧。

### 6.2 增量 `INCREMENTAL`

- 起点 = 上次 checkpoint（没有则从 1970 年）减去 2 分钟回看窗口；
- 按 `(update_time, id)` 顺序读取变化，包括草稿/逻辑删除；
- 已发布文章按指纹决定新增、更新或跳过；非发布文章删除对应的派生文档；
- 全部成功且存在变化时，将 checkpoint 推进到本次见过的最大源更新时间；
- 有文章失败则不推进 checkpoint；如果源时间戳为 `NULL`，停止游标推进并记录错误，等待人工修复。

由于增量不是 CDC，它不会捕获“硬删除且无时间戳可读”的记录；这类数据由 `FULL` 的集合对账清理。

### 6.3 运行状态

- 全部成功：`SUCCESS`；
- 有单篇失败，但本次已有新增/更新/删除效果：`PARTIAL`，已成功的部分保留；
- 有失败且没有任何有效效果：`FAILED`；
- 任务级异常：捕获后写入运行记录并返回 `FAILED`，已记录 run 时尝试落最终状态；
- 手动触发与定时任务都在本进程内争用 `ReentrantLock`，抢不到锁的请求返回业务码 409，提示稍后重试。

多实例部署时，本地锁无法防止不同实例同时运行。当前依靠唯一键、指纹写入和删除幂等降低重复执行的影响，但不应把这当作严格的分布式调度；规模变大后应改成数据库锁、Redis 锁或独立单实例任务。

## 7. 接口

均为管理员接口，沿用项目的 JWT 拦截器和 `role` 约定（`ADMIN` 才允许）：

| 方法与路径 | 说明 |
| --- | --- |
| `POST /api/admin/rag/ingest?mode=FULL` | 同步执行全量采集，返回 `IngestionReport`；`mode` 默认 `INCREMENTAL`，非法值返回业务码 400 |
| `GET /api/admin/rag/status` | 是否运行中、文档数、已发布文章数、最近 10 次运行 |
| `GET /api/admin/rag/documents?page=1&size=20` | 文档元数据分页，不返回正文/块；size 上限 100 |
| `GET /api/admin/rag/runs?limit=20` | 最近运行审计 |

采集是同步 HTTP 请求。以当前 81 篇文章的数据量，一次全量在本地是秒级；以后文章数或嵌入成本变大，应拆成异步任务，通过 `/status` 或 `/runs` 轮询。

## 8. 本地运行与验证命令

环境：Java 17、MySQL。项目默认数据库为 `localhost:3306/blog`，但本机实际 MySQL 是 3307，所以启动时显式覆盖端口。默认账号 `blog / Blog@2026` 是仓库原有开发配置，生产必须由环境变量注入真实凭据。

```powershell
$env:JAVA_HOME = 'D:\jdk17new'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:DB_PORT = '3307'
mvn -q -DskipTests package
java -jar target/Martial-Arts-Ascension-Blog-0.0.1-SNAPSHOT.jar
```

管理员登录并触发：

```powershell
$login = Invoke-RestMethod -Uri 'http://127.0.0.1:8081/api/user/login' -Method Post `
  -ContentType 'application/json' -Body (@{username='admin';password='123456'} | ConvertTo-Json)
$headers = @{ Authorization = "Bearer $($login.data.accessToken)" }

$full = Invoke-RestMethod -Uri 'http://127.0.0.1:8081/api/admin/rag/ingest?mode=FULL' `
  -Method Post -Headers $headers
$full.data | Format-List mode, status, scanned, created, updated, skipped, removed, failed

Invoke-RestMethod -Uri 'http://127.0.0.1:8081/api/admin/rag/status' -Headers $headers
Invoke-RestMethod -Uri 'http://127.0.0.1:8081/api/admin/rag/documents?page=1&size=5' -Headers $headers
```

定时任务默认关闭。需要验证时可设置 `RAG_INGEST_SCHEDULE_ENABLED=true`，然后默认每 5 分钟跑增量、每天 03:20 跑全量（配置项可在 `application.properties` 覆盖）。本地做集成时建议先用一次手动触发确认，再开调度。

本次实机验证结果：

| 场景 | 结果 |
| --- | --- |
| 首次 `FULL` | SUCCESS；scanned 81，created 81，其余 0 |
| 立即重复 `FULL` | SUCCESS；scanned 81，skipped 81，其余 0 |
| 首次 `INCREMENTAL` | SUCCESS；scanned 82（含 1 条草稿），skipped 81；建立游标 |
| 改 1 篇正文 + 另 1 篇改为草稿 | SUCCESS；updated 1、removed 1；回看窗口带来 scanned 4、skipped 1 |
| 恢复这两篇后增量 | SUCCESS；updated 1、created 1；scanned 2 |
| 最终一致性 | 81 条派生文档，81 个唯一哈希，全部块数大于 0；无已发布文章缺失，无草稿或逻辑删除文章被索引 |
| 权限/参数 | 普通用户访问管理接口业务码 403；非法 `mode` 业务码 400 |
| 自动化测试 | `mvn -q test` 共 14 个测试通过（新增 13 个：清洗 5、规范化 4、服务 4；原有 1 个） |

## 9. 已知边界与下一步

1. **第一步结束时不含 chunk 与 embedding**。`RagBlock` 和 `plain_text` 是下一步切块的输入；这一步保留的标题路径和块类型已被第二步的切块器使用，详见 [RAG分块检索与问答实现与验证记录](RAG分块检索与问答实现与验证记录.md)。
2. **无分布式调度**。本地锁只防同一 JVM 内重叠，多实例需要数据库锁/独立调度器。
3. **清洗规则启发式**。HTML 和 Markdown 的格式识别、复杂嵌套表格、脚注等仍需用真实文章扩充样例；这套清洗是给检索用，不是给用户渲染用，不能替代前端 XSS 过滤。
4. **变更检测依赖源表约定**。读者量变化不应刷新 `update_time`；状态与逻辑删除必须刷新 `update_time`。硬删除仅靠每天的全量集合对账。
5. **规则升级需重建**。改清洗/规范化规则时提升 `schema_version` 并跑 `FULL`；只改代码不会自动使旧文档失效。
6. **同步接口的扩展性**。文章变多或 embedding 纳入同步流程后，应转为异步任务、带进度和重试，HTTP 只负责提交任务。
7. **审计错误有截断**。普通单篇失败最多保留前 10 条错误文本，整体汇总再截断到 1000 字符；失败计数仍准确，完整堆栈在应用日志中。

这一层的验收重点不是“能生成一段文本”，而是：字段有明确来源与默认值，结构可继续切块，重复运行不重复写，源内容改变能更新、下架能删除、失败不丢并留有审计。
