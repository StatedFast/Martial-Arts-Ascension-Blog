# RAG 混合检索与 BGE 重排实现与验证记录

> 2026-12-31，本地 `D:\spring`。本次按“向量召回 + 全文/BM25 召回 → RRF 融合 → reranker → Top-K”的目标补齐混合检索链路。
>
> 沿用本地工作方式：**没有执行 git commit，也没有 push 到远程**。上一阶段 PostgreSQL + pgvector 存储见 [PostgreSQL-pgvector-RAG存储实现说明](PostgreSQL-pgvector-RAG存储实现说明.md)；上一阶段向量检索与问答见 [RAG分块检索与问答实现与验证记录](RAG分块检索与问答实现与验证记录.md)。

## 0. 先说结论

本次把 `RagRetrievalService.retrieve(query, topK)` 从“只做向量 Top-K”升级为：

```text
问题
  ├─ 向量召回：本地/OpenAI embedding -> pgvector HNSW 余弦相似度 -> 候选 top 20，按 min-score 过滤
  └─ 词法召回：读取 PUBLIC chunk -> Java BM25（中文按相邻二字切分）-> 候选 top 20
             ↓
          RRF 融合：Σ weight / (k + rank)，默认 k=60、两路权重均为 1.0
          
             ↓
          取融合前 12 个候选（max(topK, max-candidates)）交给本地 BGE cross-encoder
             ↓
          ONNX 推理得到每对 (问题, 文档) 的相关性分数（logits -> sigmoid）
             ↓
          按最终分数排序 -> 每篇文档最多 2 个 chunk -> 返回 topK=5
             ↓
          RagContextBuilder 拼上下文 -> RagChatService / ChatClient
```

- 新增 `vector` / `lexical` / `hybrid` 三种召回模式，默认 `hybrid`；模式只控制“用哪些召回通道”，reranker 是否启用由 `rag.rerank.enabled` 单独控制。
- reranker 选的是 **Xenova/bge-reranker-base 的量化 ONNX 模型**，本地推理，不需要额外模型 API Key；模型缺失、加载失败或推理异常时自动回退到该模式的融合分数/RRF 分数，不阻断启动和问答。
- 管理端搜索接口额外返回 `retrievalMode`、`reranker` 和每条结果的 `vectorScore`、`lexicalScore`、`rrfScore`、`rerankScore`、`vectorRank`、`lexicalRank`，方便看到每一级到底改了什么。
- **45 个测试全部通过（12 个测试类）**。真实运行中，同一查询在三种模式下的 Top-K 不同：纯向量没有召回词法强相关的文章，纯 BM25 只返回 2 条，混合模式通过 RRF 把两边候选合起来，随后 reranker 又调整了名次（见第 5 节）。

## 1. 依次做了什么，每一步的目的

### 第 1 步：先查清现有链路，避免重复造轮子

先读了 `RagRetrievalService`、`RagChunkRepository`、`RagEmbeddingClient`、`RagContextBuilder` 以及 pgvector 的检索 SQL。

当时的状态是：向量列已经升级为 `vector(384)`、有 HNSW 余弦索引，Java 侧已做 Top-K 截断和每篇最多 2 个 chunk，但**只有向量一条召回通道**，没有 BM25、RRF、reranker，也没有检索阶段的可观测字段。`RagContextBuilder` 和 `RagChatService` 已经能接收 `List<RetrievedChunk>`，因此这次应当扩展检索层，而不是改问答主流程。

### 第 2 步：确定可落地的方案和边界

- BM25 放在 Java 内存里实现：当前只有 78 个 PUBLIC chunk，每次请求先取 PUBLIC chunk，再在内存里建词频、算 BM25 足够简单；后续 chunk 多了再替换成 PostgreSQL 全文索引或 Elasticsearch/OpenSearch，上层 RRF 和 reranker 不用改。
- 中文 BM25 采用**连续汉字的二元组（bigram）**，英文和数字按连续词切分并转小写；这样不需要额外中文分词词典，也不会把中文切成单字导致噪声过高。
- 融合采用 RRF，而不是把余弦相似度和 BM25 原始分数直接相加——两者量纲完全不同；RRF 只用各自的名次，因此不需要分数归一化。
- reranker 使用本地 ONNX 的 BGE cross-encoder：把 `(问题, 标题+标题路径+正文)` 成对送入模型，输出相关性 logits，再转成 0~1 的分数；这是“对少量候选精排”，与前面的“从全库粗召回”分工不同。

### 第 3 步：补齐依赖并准备本地模型

在 `pom.xml` 中新增：

- `com.microsoft.onnxruntime:onnxruntime:1.20.0`：本地 ONNX 推理；
- `ai.djl.huggingface:tokenizers:0.33.0`：加载 Hugging Face `tokenizer.json`。

把 `Xenova/bge-reranker-base` 的 `onnx/model_quantized.onnx`、`tokenizer.json`、配置文件下载到 `models/bge-reranker-base/`（模型约 279 MB），并在 `.gitignore` 中忽略 `models/`，避免把大模型权重提交进仓库。模型只在第一次实际检索时懒加载。

### 第 4 步：实现 BM25、RRF 和 reranker 基础设施

新增的检索组件：

| 文件 | 作用 |
| --- | --- |
| `src/main/java/.../rag/retrieval/RagBm25Tokenizer.java` | NFKC 归一化；中文连续文本切相邻二元组，英文/数字按词切分并小写 |
| `src/main/java/.../rag/retrieval/RagBm25Ranker.java` | 对 PUBLIC chunk 现算 BM25（`k1=1.5`、`b=0.75`），返回命中及分数；按分数排序并截断候选数 |
| `src/main/java/.../rag/retrieval/RagRrfFusion.java` | 两路按名次融合：`vectorWeight/(rrfK+vectorRank) + lexicalWeight/(rrfK+lexicalRank)`；记录两个名次并处理并列 |
| `src/main/java/.../rag/rerank/RagReranker.java` | reranker 接口：`isAvailable()`、`modelId()`、`rerank(query, documents)`，另有禁用实现 |
| `src/main/java/.../rag/rerank/OnnxBgeRagReranker.java` | 懒加载 tokenizer 与 ONNX session；问题与文档拼 pair、截断 maxLength=512、批量推理、logits 经 sigmoid 作为分数；模型缺失返回不可用 |
| `src/main/java/.../rag/config/RagRerankProperties.java` | 绑定 `rag.rerank.*` 配置 |
| `src/main/java/.../rag/config/RagRerankConfiguration.java` | 根据 `rag.rerank.enabled`、`provider=local-onnx/none` 创建 reranker Bean；禁用时返回 disabled 实现 |

### 第 5 步：接入 `RagRetrievalService`

改造后的检索顺序是：

1. 计算候选数 `candidateLimit = max(topK * candidate-multiplier, min-candidate-limit)`；默认 `topK=5` 时是 `max(20,20)=20`。
2. 按 `rag.retrieval.mode` 取候选：
   - `vector`：向量候选（仍然经过 `min-score=0.08` 过滤）；
   - `lexical`：只取 BM25 候选；
   - `hybrid`：两路各取 candidateLimit，再交给 `RagRrfFusion.fuse`。
3. 从融合结果取 `max(topK, rerank.max-candidates=12)` 个候选送 reranker；若模型不可用或异常，则用当前模式的融合/召回分数排序。
4. 最终排序后按 `max-per-document=2` 限制每篇文档的 chunk 数，截断到 `topK`。

另新增 `RagChunkRepository.findAllPublicChunks()`：只查 BM25 需要的 chunk 字段（不取 `blocks` 大字段），且只查 `visibility='PUBLIC'` 的文档。

### 第 6 步：把中间结果暴露出来，便于验证和面试讲解

- `RetrievedChunk` 保留原来的 8 参数构造器（兼容旧调用），新增 `vectorScore`、`lexicalScore`、`rrfScore`、`rerankScore`、`vectorRank`、`lexicalRank`、`retrievalMode`，外部仍可用 `score` 读最终分数。
- `RagRetrievalProperties` 新增 `mode`、`rrfK`、`vectorWeight`、`lexicalWeight`。
- `/api/admin/rag/search` 的响应新增 `retrievalMode`、`reranker`（模型标识或 `unavailable-rrf-fallback`），每条 item 则带上各阶段分数和名次。
- `application.properties` 增加 `rag.retrieval.mode=${RAG_RETRIEVAL_MODE:hybrid}`、RRF 参数，以及 `rag.rerank.*` 全部配置。

### 第 7 步：补测试，并修正测试暴露的问题

新增或更新的测试：

| 测试 | 覆盖点 |
| --- | --- |
| `rag/retrieval/RagBm25RankerTest.java` | 中文 bigram 与英文分词；相关文档 BM25 排名；空查询/无命中返回空 |
| `rag/retrieval/RagRrfFusionTest.java` | 两路按名次融合；某一路权重为 0；空通道 |
| `rag/rerank/OnnxBgeRagRerankerTest.java` | 模型缺失时不可用且返回空；真实模型下相关中文文档得分高于无关文档 |
| `rag/service/RagRetrievalServiceTest.java` | 混合模式先 RRF 再 rerank；reranker 抛异常回退 RRF；lexical 模式只走 BM25；非法 mode 快速失败；原有向量/阈值/每篇限流/空查询测试保持通过 |

全量测试在本地 PostgreSQL（5433）与 MySQL（3307）启动后运行，**12 个测试类共 45 个测试全部通过**。测试日志中的 MCP 自检、数据库降级等 WARN 属于已有启动容错逻辑，不影响本次检索测试结果。

## 2. 配置一览

`src/main/resources/application.properties` 本次新增：

```properties
rag.retrieval.mode=${RAG_RETRIEVAL_MODE:hybrid}
rag.retrieval.rrf-k=60
rag.retrieval.vector-weight=1.0
rag.retrieval.lexical-weight=1.0

rag.rerank.enabled=${RAG_RERANK_ENABLED:true}
rag.rerank.provider=${RAG_RERANK_PROVIDER:local-onnx}
rag.rerank.model-path=${RAG_RERANK_MODEL_PATH:models/bge-reranker-base}
rag.rerank.model-file=onnx/model_quantized.onnx
rag.rerank.tokenizer-file=tokenizer.json
rag.rerank.max-candidates=12
rag.rerank.max-length=512
rag.rerank.intra-op-threads=4
```

- 想临时关闭 rerank：设置环境变量 `RAG_RERANK_ENABLED=false`（或 `rag.rerank.enabled=false`）。
- 想切换召回通道：设置 `RAG_RETRIEVAL_MODE=vector|lexical|hybrid`。
- `model-path` 默认相对应用工作目录 `D:\spring`；打包后运行时需确保 `D:\spring\models\bge-reranker-base\` 存在，或者通过 `RAG_RERANK_MODEL_PATH` 指向实际目录。

> 注意：`mode` 只控制召回；只要 rerank 启用，三种模式都会对候选做重排。如果希望纯向量/纯 BM25 不重排，需要同时设置 `RAG_RERANK_ENABLED=false`。

## 3. 新增和修改的文件

**新增主代码（7 个）**

- `rag/retrieval/RagBm25Tokenizer.java`
- `rag/retrieval/RagBm25Ranker.java`
- `rag/retrieval/RagRrfFusion.java`
- `rag/rerank/RagReranker.java`
- `rag/rerank/OnnxBgeRagReranker.java`
- `rag/config/RagRerankProperties.java`
- `rag/config/RagRerankConfiguration.java`

**新增测试（3 个）**

- `src/test/java/.../rag/retrieval/RagBm25RankerTest.java`
- `src/test/java/.../rag/retrieval/RagRrfFusionTest.java`
- `src/test/java/.../rag/rerank/OnnxBgeRagRerankerTest.java`

**修改（9 个）**

- `pom.xml`：ONNX Runtime、DJL HuggingFace tokenizers 依赖
- `.gitignore`：忽略 `models/`
- `src/main/resources/application.properties`：混合检索和 rerank 配置
- `rag/config/RagRetrievalProperties.java`：mode、rrfK、vectorWeight、lexicalWeight
- `rag/model/RetrievedChunk.java`：各阶段分数、名次、模式字段
- `rag/repository/RagChunkRepository.java`：`findAllPublicChunks()`
- `rag/service/RagRetrievalService.java`：混合召回、RRF、rerank、回退、结果组装
- `controller/RagAdminController.java`：响应增加 `retrievalMode`、`reranker`
- `src/test/java/.../rag/service/RagRetrievalServiceTest.java`：混合链路与回退测试

> 本地模型目录 `models/bge-reranker-base/` 只用于运行，不在 Git 跟踪范围内；`SpringAiDemoApplication.java` 中与本次检索无关的既有改动不是本次修改。

## 4. 如何实际运行

1. 启动 PostgreSQL（5433）和 MySQL（3307），确保 RAG 数据已按上一阶段完成采集/分块/embedding。
2. 在 `D:\spring`：

```powershell
$env:JAVA_HOME='D:\jdk17new'
$env:DB_PORT='3307'
$env:DEEPSEEK_API_KEY=[Environment]::GetEnvironmentVariable('DEEPSEEK_API_KEY','User')
.\mvnw.cmd -q test
.\mvnw.cmd -q -DskipTests package
D:\jdk17new\bin\java.exe -jar .\target\Martial-Arts-Ascension-Blog-0.0.1-SNAPSHOT.jar
```

3. 登录管理员后调用搜索接口：

```powershell
$base='http://localhost:8081'
$login=Invoke-RestMethod -Method Post -Uri "$base/api/user/login" -ContentType 'application/json' -Body '{"username":"admin","password":"123456"}'
$h=@{Authorization="Bearer $($login.data.accessToken)"}
$body=@{query='Redis 缓存穿透';topK=5} | ConvertTo-Json -Compress
$body | Set-Content -Encoding utf8 .\logs\query.json
curl.exe -s -X POST "$base/api/admin/rag/search" -H "Authorization: Bearer $($login.data.accessToken)" -H 'Content-Type: application/json' --data-binary '@.\logs\query.json'
```

真实响应中的 `retrievalMode=hybrid`、`reranker=Xenova/bge-reranker-base/onnx/model_quantized.onnx`，items 会带各阶段分数和名次。

## 5. 实测结果

### 5.1 测试与构建

| 项目 | 结果 |
| --- | --- |
| `.\mvnw.cmd -q test`（JAVA_HOME 指向 `D:\jdk17new`，DB_PORT=3307） | **EXIT 0，45/45 通过，12 个测试类** |
| `.\mvnw.cmd -q -DskipTests package` | 成功，生成 `target/Martial-Arts-Ascension-Blog-0.0.1-SNAPSHOT.jar` |
| 应用启动 | 8081 监听成功，`/api/admin/rag/status` 返回 documents=78、chunks=78、embedded=78、publishedArticleCount=79 |
| 模型加载 | reranker 模型可用，日志显示 ONNX inputs=`input_ids, attention_mask`、outputs=`logits` |

### 5.2 同一查询在三种召回模式下的 Top-K（topK=5）

查询：`Redis 缓存穿透`；当时 `/api/admin/rag/status` 返回 documents=78、chunks=78、embedded=78，所以 lexical 模式只返回了有词法命中的 2 条；分数为实测值。

| 排名 | hybrid（默认，RRF→rerank） | vector-only | lexical-only |
| --- | --- | --- | --- |
| 1 | id81《Redis缓存策略：从入门到精通》rerank 0.996403，RRF 0.032787 | id81 | id81（BM25 26.386696） |
| 2 | id83《构建高并发博客系统架构设计》rerank 0.036291，RRF 0.016129（仅 BM25 召回） | id150 | id83（BM25 9.429033） |
| 3 | id138《净火禅定…》rerank 0.000313，RRF 0.014925（仅向量召回） | id138 | 无 |
| 4 | id153《昆吾山四翅…》rerank 0.000207，RRF 0.014706（仅向量召回） | id153 | 无 |
| 5 | id103《凡人替仙师看着一具炼尸…》rerank 0.000159，RRF 0.015873（仅向量召回） | id103 | 无 |

能直接看出的三件事：

- 纯向量结果里没有 id83（它不在向量前 20），纯 BM25 只命中 2 篇；hybrid 的 RRF 把两边各自的强项合并，id83 以 BM25 rank=2 进入最终 Top5。
- hybrid 的 `rrfScore` 中 id81、id83、id103 排前三，但 BGE rerank 后 id138、id153 升到 id103 前，说明 reranker 确实在根据问题-文档对重新排序，而不是复述 RRF 名次。
- `vector`/`lexical` 模式返回的 `score` 仍是 reranker 启用后的分数；它们只改变召回通道（本次对比时 rerank 都保持启用）。

### 5.3 回退与边界验证

- `OnnxBgeRagRerankerTest.missingModelShouldBeUnavailableAndReturnEmpty` 已验证模型文件缺失时 `isAvailable()=false`，不会让服务启动失败。
- `RagRetrievalServiceTest.hybridShouldFallbackToRrfWhenRerankerFails` 验证 reranker 抛错时仍返回结果。
- `lexicalModeShouldOnlyUseBm25` 验证 lexical 模式不走向量库；`invalidModeShouldFailFast` 验证无效 mode 会快速失败并提示只允许 vector/lexical/hybrid。
- 本次没有接入远程 rerank 服务（如 BGE API / 商用 rerank），默认走本地 ONNX；将来可以按 `RagReranker` 接口新增实现并在 `RagRerankConfiguration` 中切换。

## 6. 已知限制和下一步

1. **BM25 是请求内内存计算**：每次请求重新读取 PUBLIC chunk 并构建词频。当前只有几十到几百 chunk 可以接受；数据量上来后应把词法召回迁到 PostgreSQL 全文索引（中文需分词扩展）或 Elasticsearch/OpenSearch，RRF、reranker、上层接口保持不变。
2. **Embedding 仍是本地 hash 向量**：`local-hash-v4-384` 不是语义 embedding，适合开发验证；这也正是需要 BM25 + reranker 补偿的原因。要真正提升语义召回，接下来应配置 `rag.embedding.provider=openai` 兼容接口，并对全量 chunk 重新生成 embedding 后再比较效果。
3. **本地 BGE 模型文件不随仓库分发**：运行前需确保 `models/bge-reranker-base/onnx/model_quantized.onnx` 和 `tokenizer.json` 存在；缺失时自动降级但检索效果会下降。
4. **尚无人工标注检索评测集**：当前只有单元测试和一条真实查询的对照，不能给出 Recall@K/MRR/nDCG 等指标；下一步可用真实问题和相关文章 id 建评测集，分别比较 vector、BM25、hybrid、hybrid+rerank 的质量和耗时。
5. **首次请求有模型懒加载延迟**：ONNX session 初始化在第一次 rerank，之后复用；若对首包延迟敏感，可改为启动预热或增加健康检查。
6. reranker 的分数是 logits 经 sigmoid 的相对分数，不是经过校准的概率；当前只用于排序，不用于硬阈值过滤。

## 7. 面试/答辩时的一句话版本

> 我没有把向量分数和 BM25 分数硬相加，而是让两路各自召回后用 RRF 按名次融合，再用本地 BGE cross-encoder 对前 12 个候选做问题-文档成对重排。这样既能利用关键词精确命中，也能利用向量召回，还能让 reranker 修正粗排名次。reranker 不可用时会回退到 RRF，保证问答链路不被模型文件阻断。实现上保留了每条结果的向量分、BM25 分、RRF 分、重排分和两路名次，方便逐级定位问题。
