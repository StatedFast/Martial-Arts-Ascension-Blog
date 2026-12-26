package spring.ai.example.spring_ai_demo.rag.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.rag.model.IngestionMode;
import spring.ai.example.spring_ai_demo.rag.model.IngestionReport;
import spring.ai.example.spring_ai_demo.rag.service.RagIngestionService;

/**
 * 拉取式增量 + 每日全量对账。默认关闭，设置 RAG_INGEST_SCHEDULE_ENABLED=true 才运行。
 *
 * <p>为什么先不用发布事件：博客只有百级文章，定时扫描加 2 分钟回看足以保证及时性，
 * 同时能看到数据库里的真实提交结果（事件方案需要 after-commit 与失败重试补偿）。
 */
@Component
@ConditionalOnProperty(prefix = "rag.ingest", name = "schedule-enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class RagIngestionScheduler {

    private final RagIngestionService ingestionService;

    @Scheduled(fixedDelayString = "${rag.ingest.incremental-interval-ms:300000}",
            initialDelayString = "${rag.ingest.initial-delay-ms:60000}")
    public void incremental() {
        runSafely(IngestionMode.INCREMENTAL);
    }

    @Scheduled(cron = "${rag.ingest.full-reconcile-cron:0 20 3 * * *}",
            zone = "${rag.ingest.source-zone:Asia/Shanghai}")
    public void fullReconcile() {
        runSafely(IngestionMode.FULL);
    }

    private void runSafely(IngestionMode mode) {
        try {
            IngestionReport report = ingestionService.ingest(mode);
            log.info("RAG ingestion finished: mode={}, status={}, scanned={}, created={}, updated={}, "
                            + "skipped={}, removed={}, failed={}",
                    report.getMode(), report.getStatus(), report.getScanned(), report.getCreated(),
                    report.getUpdated(), report.getSkipped(), report.getRemoved(), report.getFailed());
        } catch (Exception e) {
            // 调度线程不能因为一次异常而停止后续触发；详细信息由 service / run 表记录。
            log.error("RAG ingestion failed to run: mode={}", mode, e);
        }
    }
}
