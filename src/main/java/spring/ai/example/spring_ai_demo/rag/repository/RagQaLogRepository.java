package spring.ai.example.spring_ai_demo.rag.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import spring.ai.example.spring_ai_demo.rag.model.RagQaLog;

import java.time.LocalDateTime;
import java.util.List;

/**
 * rag_qa_log 的 JDBC 访问。加密在 service 层完成，这里只处理已脱敏/已加密的行。
 */
@Repository
@RequiredArgsConstructor
public class RagQaLogRepository {

    private final RagPostgresStore ragStore;

    private JdbcTemplate jdbc() {
        return ragStore.jdbcTemplate();
    }

    public void insert(RagQaLog log) {
        jdbc().update(
                "INSERT INTO rag_qa_log (request_id, user_id, conversation_hash, endpoint, status, " +
                        "latency_ms, first_token_ms, question_chars, answer_chars, retrieved_count, " +
                        "source_ids, top_score, retrieval_degraded, question_cipher, answer_cipher, " +
                        "error_cipher, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                log.getRequestId(), log.getUserId(), log.getConversationHash(), log.getEndpoint(), log.getStatus(),
                log.getLatencyMs(), log.getFirstTokenMs(), log.getQuestionChars(), log.getAnswerChars(),
                log.getRetrievedCount(), log.getSourceIds(), log.getTopScore(), log.isRetrievalDegraded(),
                log.getQuestionCipher(), log.getAnswerCipher(), log.getErrorCipher(), log.getCreatedAt());
    }

    public long count() {
        Long count = jdbc().queryForObject("SELECT COUNT(*) FROM rag_qa_log", Long.class);
        return count == null ? 0L : count;
    }

    public List<RagQaLog> findPage(long offset, int limit) {
        String sql = "SELECT id, request_id, user_id, conversation_hash, endpoint, status, latency_ms, " +
                "first_token_ms, question_chars, answer_chars, retrieved_count, source_ids, top_score, " +
                "retrieval_degraded, question_cipher, answer_cipher, error_cipher, created_at " +
                "FROM rag_qa_log ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?";
        return jdbc().query(sql, (rs, rowNum) -> RagQaLog.builder()
                .id(rs.getLong("id"))
                .requestId(rs.getString("request_id"))
                .userId(rs.getObject("user_id", Long.class))
                .conversationHash(rs.getString("conversation_hash"))
                .endpoint(rs.getString("endpoint"))
                .status(rs.getString("status"))
                .latencyMs(rs.getLong("latency_ms"))
                .firstTokenMs(rs.getObject("first_token_ms", Long.class))
                .questionChars(rs.getInt("question_chars"))
                .answerChars(rs.getInt("answer_chars"))
                .retrievedCount(rs.getInt("retrieved_count"))
                .sourceIds(rs.getString("source_ids"))
                .topScore(rs.getObject("top_score", Double.class))
                .retrievalDegraded(rs.getBoolean("retrieval_degraded"))
                .questionCipher(rs.getString("question_cipher"))
                .answerCipher(rs.getString("answer_cipher"))
                .errorCipher(rs.getString("error_cipher"))
                .createdAt(rs.getObject("created_at", LocalDateTime.class))
                .build(), limit, offset);
    }
}
