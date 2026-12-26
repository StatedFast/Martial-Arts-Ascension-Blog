package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import spring.ai.example.spring_ai_demo.rag.clean.ContentCleaner;
import spring.ai.example.spring_ai_demo.rag.config.RagIngestionProperties;
import spring.ai.example.spring_ai_demo.rag.model.ArticleSourceRecord;
import spring.ai.example.spring_ai_demo.rag.model.CleanedContent;
import spring.ai.example.spring_ai_demo.rag.model.IngestionMode;
import spring.ai.example.spring_ai_demo.rag.model.IngestionReport;
import spring.ai.example.spring_ai_demo.rag.model.RagDocument;
import spring.ai.example.spring_ai_demo.rag.model.RagDocumentSummary;
import spring.ai.example.spring_ai_demo.rag.normalize.RagDocumentNormalizer;
import spring.ai.example.spring_ai_demo.rag.repository.RagArticleSourceRepository;
import spring.ai.example.spring_ai_demo.rag.repository.RagDocumentRepository;
import spring.ai.example.spring_ai_demo.rag.repository.RagIngestionRunRepository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 采集编排：读源 → 清洗 → 规范化 → 幂等落库 → 审计与游标。
 *
 * <p>全量模式做“已发布集合对账”，能清理硬删除、从未被增量看见的脏数据；
 * 增量模式读取 update_time 变化，除了更新正文，也会在下架/草稿/逻辑删除时立即移除派生文档。
 * 两者都按内容指纹跳过未变化的文章。当前进程用锁避免管理员手动触发与定时任务重叠，
 * 多实例并发则由唯一键和幂等写入兜底（不建议多实例同时跑大批量采集）。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RagIngestionService {

    private static final int SCAN_BATCH_SIZE = 100;
    private static final int MAX_RUN_ERRORS = 10;
    private static final int ERROR_MESSAGE_LIMIT = 1000;
    private static final String PIPELINE_KEY = "blog_article:incremental";
    private static final LocalDateTime EPOCH = LocalDateTime.of(1970, 1, 1, 0, 0);

    private final RagArticleSourceRepository sourceRepository;
    private final RagDocumentRepository documentRepository;
    private final RagIngestionRunRepository runRepository;
    private final ContentCleaner contentCleaner;
    private final RagDocumentNormalizer documentNormalizer;
    private final RagIndexingService indexingService;
    private final RagIngestionProperties properties;

    private final ReentrantLock runLock = new ReentrantLock();

    public IngestionReport ingest(IngestionMode mode) {
        Objects.requireNonNull(mode, "mode");
        if (!runLock.tryLock()) {
            throw new IllegalStateException("已有 RAG 采集任务在运行，请稍后重试");
        }

        String runId = UUID.randomUUID().toString();
        Instant startedAt = Instant.now();
        Counters counters = new Counters();
        List<String> failures = new ArrayList<>();
        boolean runRecorded = false;

        try {
            runRepository.insertRunning(runId, mode, startedAt);
            runRecorded = true;

            LocalDateTime previousCheckpoint = null;
            LocalDateTime since = EPOCH;
            if (mode == IngestionMode.INCREMENTAL) {
                previousCheckpoint = runRepository.findCheckpoint(PIPELINE_KEY).orElse(null);
                if (previousCheckpoint != null) {
                    since = previousCheckpoint.minusMinutes(Math.max(0, properties.getIncrementalOverlapMinutes()));
                }
            }

            long cursorId = 0L;
            LocalDateTime cursorTime = since;
            LocalDateTime maxSourceUpdatedAt = null;
            Set<Long> seenPublishedIds = new HashSet<>();

            while (true) {
                List<ArticleSourceRecord> batch = mode == IngestionMode.FULL
                        ? sourceRepository.scanPublishedAfter(cursorId, SCAN_BATCH_SIZE)
                        : sourceRepository.scanChangedSince(since, cursorTime, cursorId, SCAN_BATCH_SIZE);
                if (batch.isEmpty()) {
                    break;
                }

                for (ArticleSourceRecord source : batch) {
                    counters.scanned++;
                    if (mode == IngestionMode.INCREMENTAL && source.getUpdateTime() != null
                            && (maxSourceUpdatedAt == null
                            || source.getUpdateTime().isAfter(maxSourceUpdatedAt))) {
                        maxSourceUpdatedAt = source.getUpdateTime();
                    }

                    if (!isPublished(source)) {
                        if (mode == IngestionMode.INCREMENTAL) {
                            try {
                                counters.removed += documentRepository.deleteBySource(
                                        RagDocumentNormalizer.SOURCE_TYPE, source.getId());
                            } catch (Exception e) {
                                recordFailure(failures, source.getId(), e, counters);
                            }
                        }
                        continue;
                    }

                    if (mode == IngestionMode.FULL) {
                        seenPublishedIds.add(source.getId());
                    }
                    try {
                        processPublished(source, Instant.now(), counters);
                    } catch (Exception e) {
                        recordFailure(failures, source.getId(), e, counters);
                    }
                }

                ArticleSourceRecord last = batch.get(batch.size() - 1);
                cursorId = last.getId();
                if (mode == IngestionMode.INCREMENTAL) {
                    if (last.getUpdateTime() == null) {
                        // 正常 schema 不允许为 null；遇到脏数据时不推进游标，等待人工修复。
                        failures.add("articleId=" + last.getId() + ": update_time 为空，增量游标停止推进");
                        break;
                    }
                    cursorTime = last.getUpdateTime();
                }
                if (batch.size() < SCAN_BATCH_SIZE) {
                    break;
                }
            }

            if (mode == IngestionMode.FULL) {
                List<Long> staleIds = new ArrayList<>(documentRepository.findSourceIds(
                        RagDocumentNormalizer.SOURCE_TYPE));
                staleIds.removeAll(seenPublishedIds);
                counters.removed += documentRepository.deleteBySourceIds(
                        RagDocumentNormalizer.SOURCE_TYPE, staleIds);
            }

            // 有任何单篇失败时不推进增量游标：宁可下轮重复扫描，也不能跳过失败文章。
            if (mode == IngestionMode.INCREMENTAL && failures.isEmpty() && maxSourceUpdatedAt != null
                    && (previousCheckpoint == null || maxSourceUpdatedAt.isAfter(previousCheckpoint))) {
                runRepository.saveCheckpoint(PIPELINE_KEY, maxSourceUpdatedAt);
            }

            String status = failures.isEmpty() ? "SUCCESS" : (counters.hasAnyEffect() ? "PARTIAL" : "FAILED");
            IngestionReport report = buildReport(runId, mode, status, startedAt, counters,
                    failures.isEmpty() ? null : describeFailures(failures));
            runRepository.finish(report);
            return report;
        } catch (Exception fatal) {
            log.error("RAG ingestion run failed: runId={}, mode={}", runId, mode, fatal);
            counters.failed++;
            String message = "任务异常: " + rootMessage(fatal);
            if (!failures.isEmpty()) {
                message = describeFailures(failures) + "; " + message;
            }
            IngestionReport report = buildReport(runId, mode, "FAILED", startedAt, counters,
                    truncate(message, ERROR_MESSAGE_LIMIT));
            if (runRecorded) {
                try {
                    runRepository.finish(report);
                } catch (Exception finishFailure) {
                    log.error("Cannot persist failed RAG run state: runId={}", runId, finishFailure);
                }
            }
            return report;
        } finally {
            runLock.unlock();
        }
    }

    private void processPublished(ArticleSourceRecord source, Instant indexedAt, Counters counters) {
        CleanedContent cleaned = contentCleaner.clean(source.getContent());
        RagDocument document = documentNormalizer.toDocument(source, cleaned, indexedAt);
        String existingHash = documentRepository.findContentHash(
                document.getSourceType(), document.getSourceId()).orElse(null);
        if (existingHash == null) {
            documentRepository.insert(document);
            counters.created++;
            indexingService.indexDocument(document);
        } else if (existingHash.equals(document.getContentHash())) {
            counters.skipped++;
            // 已有文档在升级到 RAG 问答时可能还没有 chunk/embedding；未变化也要补齐。
            indexingService.ensureIndexed(document);
        } else {
            documentRepository.update(document);
            counters.updated++;
            indexingService.indexDocument(document);
        }
    }

    private boolean isPublished(ArticleSourceRecord source) {
        return Integer.valueOf(1).equals(source.getStatus())
                && (source.getDeleted() == null || source.getDeleted() == 0);
    }

    private void recordFailure(List<String> failures, Long sourceId, Exception e, Counters counters) {
        log.warn("RAG article ingestion failed: articleId={}", sourceId, e);
        counters.failed++;
        if (failures.size() < MAX_RUN_ERRORS) {
            failures.add("articleId=" + sourceId + ": " + rootMessage(e));
        }
    }

    private String describeFailures(List<String> failures) {
        String joined = String.join("; ", failures);
        return truncate(joined, ERROR_MESSAGE_LIMIT);
    }

    private IngestionReport buildReport(String runId, IngestionMode mode, String status, Instant startedAt,
                                        Counters counters, String errorMessage) {
        return IngestionReport.builder()
                .runId(runId)
                .mode(mode)
                .status(status)
                .startedAt(startedAt)
                .finishedAt(Instant.now())
                .scanned(counters.scanned)
                .created(counters.created)
                .updated(counters.updated)
                .skipped(counters.skipped)
                .removed(counters.removed)
                .failed(counters.failed)
                .errorMessage(errorMessage)
                .build();
    }

    private static String rootMessage(Throwable throwable) {
        Throwable root = throwable;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return root.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength - 3) + "...";
    }

    public boolean isRunning() {
        return runLock.isLocked();
    }

    public List<IngestionReport> recentRuns(int limit) {
        return runRepository.findRecentRuns(Math.max(1, Math.min(limit, 100)));
    }

    public List<RagDocumentSummary> listDocuments(int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 100));
        return documentRepository.findPage((safePage - 1) * safeSize, safeSize);
    }

    public long countDocuments() {
        return documentRepository.count();
    }

    public long countPublishedArticles() {
        return sourceRepository.countPublished();
    }

    /**
     * 管理员手工强制重建分块与向量；与采集共用锁，避免同时读写同一批文档的派生表。
     */
    public RagIndexingService.IndexRebuildResult rebuildIndex() {
        if (!runLock.tryLock()) {
            throw new IllegalStateException("已有 RAG 采集任务在运行，请稍后重试");
        }
        try {
            return indexingService.reindexAll();
        } finally {
            runLock.unlock();
        }
    }

    private static final class Counters {
        private int scanned;
        private int created;
        private int updated;
        private int skipped;
        private int removed;
        private int failed;

        private boolean hasAnyEffect() {
            return created + updated + skipped + removed > 0;
        }
    }
}
