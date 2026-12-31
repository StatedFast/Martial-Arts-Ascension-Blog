package spring.ai.example.spring_ai_demo.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import spring.ai.example.spring_ai_demo.common.Result;
import spring.ai.example.spring_ai_demo.rag.config.RagRetrievalProperties;
import spring.ai.example.spring_ai_demo.rag.embedding.RagEmbeddingClient;
import spring.ai.example.spring_ai_demo.rag.model.IngestionMode;
import spring.ai.example.spring_ai_demo.rag.model.IngestionReport;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;
import spring.ai.example.spring_ai_demo.rag.model.RagDocumentSummary;
import spring.ai.example.spring_ai_demo.rag.model.RagSearchRequest;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;
import spring.ai.example.spring_ai_demo.rag.repository.RagChunkRepository;
import spring.ai.example.spring_ai_demo.rag.rerank.RagReranker;
import spring.ai.example.spring_ai_demo.rag.service.RagIngestionService;
import spring.ai.example.spring_ai_demo.rag.service.RagQaLogService;
import spring.ai.example.spring_ai_demo.rag.service.RagRetrievalService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * RAG 知识库采集的管理员接口。认证/角色约定与 {@link SysConfigController} 一致。
 */
@RestController
@RequestMapping("/api/admin/rag")
@RequiredArgsConstructor
public class RagAdminController {

    private static final String ADMIN_ROLE = "ADMIN";

    private final RagIngestionService ingestionService;
    private final RagChunkRepository chunkRepository;
    private final RagRetrievalService retrievalService;
    private final RagRetrievalProperties retrievalProperties;
    private final RagEmbeddingClient embeddingClient;
    private final RagQaLogService qaLogService;
    private final RagReranker reranker;

    /**
     * 同步执行一次采集并返回审计报告；mode 默认 INCREMENTAL。
     * 生产环境若数据量变大，应改为异步任务 + 轮询 /runs，当前百级文章同步执行足够。
     */
    @PostMapping("/ingest")
    public Result<?> ingest(@RequestAttribute("role") String role,
                            @RequestParam(defaultValue = "INCREMENTAL") String mode) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可触发知识库采集");
        }
        IngestionMode ingestionMode;
        try {
            ingestionMode = IngestionMode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            return Result.error(400, "mode 只能是 FULL 或 INCREMENTAL");
        }
        try {
            IngestionReport report = ingestionService.ingest(ingestionMode);
            String message = switch (report.getStatus()) {
                case "SUCCESS" -> "采集完成";
                case "PARTIAL" -> "采集部分完成，请查看失败明细";
                default -> "采集失败，请查看错误信息";
            };
            return Result.success(message, report);
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        }
    }

    /**
     * 知识库列表（只返回元数据，不返回 blocks/plain_text）。用于确认同步结果和排查下架删除。
     */
    @GetMapping("/documents")
    public Result<?> documents(@RequestAttribute("role") String role,
                               @RequestParam(defaultValue = "1") int page,
                               @RequestParam(defaultValue = "20") int size) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可查看知识库");
        }
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 100));
        List<RagDocumentSummary> items = ingestionService.listDocuments(safePage, safeSize);
        long total = ingestionService.countDocuments();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", items);
        data.put("page", safePage);
        data.put("size", safeSize);
        data.put("total", total);
        data.put("totalPages", (total + safeSize - 1) / safeSize);
        return Result.success(data);
    }

    /**
     * 最近采集审计记录。RUNNING 表示执行中；PARTIAL 说明至少一篇文章失败，已成功部分仍保留。
     */
    @GetMapping("/runs")
    public Result<?> runs(@RequestAttribute("role") String role,
                          @RequestParam(defaultValue = "20") int limit) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可查看采集记录");
        }
        return Result.success(ingestionService.recentRuns(limit));
    }

    /**
     * 给运维/前端轮询的轻量状态；不包含任何文章正文。
     */
    @GetMapping("/status")
    public Result<?> status(@RequestAttribute("role") String role) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可查看知识库状态");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("running", ingestionService.isRunning());
        data.put("documentCount", ingestionService.countDocuments());
        data.put("publishedArticleCount", ingestionService.countPublishedArticles());
        data.put("embeddingModel", embeddingClient.modelId());
        data.put("chunkCount", chunkRepository.countAll());
        data.put("embeddedChunkCount", chunkRepository.countEmbeddingsByModel(embeddingClient.modelId()));
        data.put("embeddingCount", chunkRepository.countAllEmbeddings());
        data.put("recentRuns", ingestionService.recentRuns(10));
        return Result.success(data);
    }

    /**
     * 强制重分块并重新生成向量。采集的幂等跳过不会发现分块参数/模型变化，所以改配置后调用这里。
     */
    @PostMapping("/reindex")
    public Result<?> reindex(@RequestAttribute("role") String role) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可重建知识库索引");
        }
        try {
            return Result.success("索引重建完成", ingestionService.rebuildIndex());
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        }
    }

    /**
     * 管理员调试检索：返回带相似度、文章元数据、章节路径和摘要的命中片段，便于和 AI 回答的 [n] 对照。
     */
    @PostMapping("/search")
    public Result<?> search(@RequestAttribute("role") String role,
                            @RequestAttribute("userId") Long userId,
                            @RequestBody RagSearchRequest request) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可调试检索");
        }
        if (request == null || request.query() == null || request.query().isBlank()) {
            return Result.error(400, "query 不能为空");
        }
        int topK = request.topK() == null ? retrievalProperties.getTopK() : request.topK();
        // 管理员调试检索使用管理员访问范围，才能看到仅作者/管理员可见的片段。
        List<RetrievedChunk> chunks = retrievalService.retrieve(request.query(), topK,
                RagAccessScope.of(userId, role));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("query", request.query());
        data.put("count", chunks.size());
        data.put("retrievalMode", retrievalProperties.getMode());
        data.put("reranker", reranker.isAvailable() ? reranker.modelId() : "unavailable-rrf-fallback");
        data.put("items", chunks);
        return Result.success(data);
    }

    /**
     * 管理员查看 RAG 问答日志。默认不返回问题、回答预览和错误明文；
     * 只有显式传 reveal=true 才按字段解密，便于排障后立即停止明文暴露。
     */
    @GetMapping("/qa-logs")
    public Result<?> qaLogs(@RequestAttribute("role") String role,
                            @RequestParam(defaultValue = "1") int page,
                            @RequestParam(defaultValue = "20") int size,
                            @RequestParam(defaultValue = "false") boolean reveal) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可查看 RAG 问答日志");
        }
        return Result.success(qaLogService.list(page, size, reveal));
    }

    private boolean isAdmin(String role) {
        return ADMIN_ROLE.equalsIgnoreCase(role);
    }
}
