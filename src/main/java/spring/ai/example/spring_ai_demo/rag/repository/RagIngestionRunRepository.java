package spring.ai.example.spring_ai_demo.rag.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import spring.ai.example.spring_ai_demo.rag.model.IngestionMode;
import spring.ai.example.spring_ai_demo.rag.model.IngestionReport;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 采集任务审计与增量游标。游标保存源库时钟的 LocalDateTime，不复用 UTC 转换。
 */
@Repository
@RequiredArgsConstructor
public class RagIngestionRunRepository {

    private final RagPostgresStore ragStore;

    private JdbcTemplate jdbc() {
        return ragStore.jdbcTemplate();
    }

    public void insertRunning(String runId, IngestionMode mode, Instant startedAt) {
        jdbc().update(
                "INSERT INTO rag_ingestion_run (run_id, mode, status, started_at) VALUES (?, ?, 'RUNNING', ?)",
                runId, mode.name(), RagDocumentRepository.dbTime(startedAt));
    }

    public void finish(IngestionReport report) {
        jdbc().update(
                "UPDATE rag_ingestion_run SET status = ?, finished_at = ?, scanned_count = ?, created_count = ?, " +
                        "updated_count = ?, skipped_count = ?, removed_count = ?, failed_count = ?, " +
                        "error_message = ? WHERE run_id = ?",
                report.getStatus(), RagDocumentRepository.dbTime(report.getFinishedAt()),
                report.getScanned(), report.getCreated(), report.getUpdated(), report.getSkipped(),
                report.getRemoved(), report.getFailed(), report.getErrorMessage(), report.getRunId());
    }

    public Optional<LocalDateTime> findCheckpoint(String pipelineKey) {
        List<LocalDateTime> values = jdbc().query(
                "SELECT last_source_updated_at FROM rag_ingestion_checkpoint WHERE pipeline_key = ?",
                (rs, rowNum) -> rs.getObject(1, LocalDateTime.class), pipelineKey);
        return values.stream().findFirst();
    }

    public void saveCheckpoint(String pipelineKey, LocalDateTime lastSourceUpdatedAt) {
        jdbc().update(
                "INSERT INTO rag_ingestion_checkpoint (pipeline_key, last_source_updated_at, updated_at) " +
                        "VALUES (?, ?, ?) " +
                        "ON CONFLICT (pipeline_key) DO UPDATE SET " +
                        "last_source_updated_at = EXCLUDED.last_source_updated_at, " +
                        "updated_at = EXCLUDED.updated_at",
                pipelineKey, lastSourceUpdatedAt, RagDocumentRepository.dbTime(Instant.now()));
    }

    public List<IngestionReport> findRecentRuns(int limit) {
        RowMapper<IngestionReport> mapper = (rs, rowNum) -> IngestionReport.builder()
                .runId(rs.getString("run_id"))
                .mode(IngestionMode.valueOf(rs.getString("mode")))
                .status(rs.getString("status"))
                .startedAt(RagDocumentRepository.utcInstant(rs.getObject("started_at", LocalDateTime.class)))
                .finishedAt(RagDocumentRepository.utcInstant(rs.getObject("finished_at", LocalDateTime.class)))
                .scanned(rs.getInt("scanned_count"))
                .created(rs.getInt("created_count"))
                .updated(rs.getInt("updated_count"))
                .skipped(rs.getInt("skipped_count"))
                .removed(rs.getInt("removed_count"))
                .failed(rs.getInt("failed_count"))
                .errorMessage(rs.getString("error_message"))
                .build();
        return jdbc().query(
                "SELECT run_id, mode, status, started_at, finished_at, scanned_count, created_count, " +
                        "updated_count, skipped_count, removed_count, failed_count, error_message " +
                        "FROM rag_ingestion_run ORDER BY started_at DESC LIMIT ?",
                mapper, limit);
    }
}
