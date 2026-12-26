package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import spring.ai.example.spring_ai_demo.rag.config.RagQaLogProperties;
import spring.ai.example.spring_ai_demo.rag.model.RagQaLog;
import spring.ai.example.spring_ai_demo.rag.model.RagQaLogEvent;
import spring.ai.example.spring_ai_demo.rag.model.RagQaLogView;
import spring.ai.example.spring_ai_demo.rag.repository.RagQaLogRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * RAG 问答日志：异步写独立文件 + 加密后入库。
 *
 * <p>只保存排查所需的元数据和截断后的密文，不保存 prompt、检索上下文、完整答案或工具参数。
 * 文件日志与密文字段都不含问题/回答正文，避免为了排障把内容复制到另一个地方。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RagQaLogService {

    public static final String ENDPOINT_CHAT = "CHAT";
    public static final String ENDPOINT_STREAM = "STREAM";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    private static final String DECRYPT_FAILED = "〔解密失败：RAG_QA_LOG_KEY 可能与写入时不一致〕";

    private static final Logger RAG_QA_LOG = LoggerFactory.getLogger("RAG_QA_LOG");

    private final RagQaLogRepository repository;
    private final RagQaLogCrypto crypto;
    private final RagQaLogProperties properties;

    /** 在独立线程中落盘，失败只记应用告警，不影响对话响应。 */
    @Async("taskExecutor")
    public void record(RagQaLogEvent event) {
        if (event == null || !properties.isEnabled()) {
            return;
        }
        try {
            RagQaLog row = buildRow(event);
            writeFileLog(row);
            try {
                repository.insert(row);
            } catch (Exception e) {
                log.warn("RAG 问答日志入库失败（文件日志已记录）: {}", e.getMessage());
            }
        } catch (Exception e) {
            log.warn("保存 RAG 问答日志失败: {}", e.getMessage());
        }
    }

    /** 管理员分页查看；reveal=false 时不返回密文字段，reveal=true 时才解密。 */
    public Map<String, Object> list(int page, int size, boolean reveal) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 100));
        long total = repository.count();
        long offset = (long) (safePage - 1) * safeSize;
        List<RagQaLogView> items = new ArrayList<>();
        for (RagQaLog row : repository.findPage(offset, safeSize)) {
            items.add(toView(row, reveal));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", items);
        data.put("page", safePage);
        data.put("size", safeSize);
        data.put("total", total);
        data.put("totalPages", (total + safeSize - 1) / safeSize);
        return data;
    }

    private RagQaLog buildRow(RagQaLogEvent event) {
        String question = event.getQuestion() == null ? "" : event.getQuestion();
        String answer = event.getAnswer();
        String error = event.getError();
        return RagQaLog.builder()
                .requestId(normalizeRequestId(event.getRequestId()))
                .userId(event.getUserId())
                .conversationHash(crypto.hmac(event.getConversationId()))
                .endpoint(normalizeEndpoint(event.getEndpoint()))
                .status(normalizeStatus(event.getStatus()))
                .latencyMs(Math.max(0L, event.getLatencyMs()))
                .firstTokenMs(event.getFirstTokenMs())
                .questionChars(question.length())
                .answerChars(Math.max(event.getAnswerChars(), answer == null ? 0 : answer.length()))
                .retrievedCount(Math.max(0, event.getRetrievedCount()))
                // VARCHAR(255)：clipPlain 超长时会补一个省略号，因此这里传 254。
                .sourceIds(clipPlain(event.getSourceIds(), 254))
                .topScore(event.getTopScore())
                .retrievalDegraded(event.isRetrievalDegraded())
                .questionCipher(crypto.encrypt(clipPlain(question, properties.getMaxQuestionChars())))
                .answerCipher(crypto.encrypt(clipPlain(answer, properties.getMaxAnswerPreviewChars())))
                .errorCipher(crypto.encrypt(clipPlain(error, properties.getMaxErrorChars())))
                .createdAt(LocalDateTime.now())
                .build();
    }

    /**
     * 独立文件只写元数据，不写问/答/错误正文；即使入库失败，也能知道哪次请求失败以及耗时。
     */
    private void writeFileLog(RagQaLog row) {
        try {
            RAG_QA_LOG.info("endpoint={} status={} requestId={} userId={} latencyMs={} firstTokenMs={} " +
                            "retrieved={} topScore={} degraded={} questionChars={} answerChars={} sourceIds={} " +
                            "errorStored={}",
                    row.getEndpoint(), row.getStatus(), row.getRequestId(), row.getUserId(),
                    row.getLatencyMs(), row.getFirstTokenMs() == null ? "-" : row.getFirstTokenMs(),
                    row.getRetrievedCount(), row.getTopScore() == null ? "-" : row.getTopScore(),
                    row.isRetrievalDegraded(), row.getQuestionChars(), row.getAnswerChars(),
                    row.getSourceIds() == null ? "-" : row.getSourceIds(),
                    row.getErrorCipher() != null);
        } catch (Exception e) {
            log.warn("写 RAG 问答文件日志失败: {}", e.getMessage());
        }
    }

    private RagQaLogView toView(RagQaLog row, boolean reveal) {
        String question = reveal ? decryptSafely(row.getQuestionCipher(), row.getId(), "question") : null;
        String answer = reveal ? decryptSafely(row.getAnswerCipher(), row.getId(), "answer") : null;
        String error = reveal ? decryptSafely(row.getErrorCipher(), row.getId(), "error") : null;
        boolean contentEncrypted = row.getQuestionCipher() != null || row.getAnswerCipher() != null
                || row.getErrorCipher() != null;
        return new RagQaLogView(
                row.getId(), row.getRequestId(), row.getUserId(), row.getConversationHash(),
                row.getEndpoint(), row.getStatus(), row.getLatencyMs(), row.getFirstTokenMs(),
                row.getQuestionChars(), row.getAnswerChars(), row.getRetrievedCount(),
                parseSourceIds(row.getSourceIds()), row.getTopScore(), row.isRetrievalDegraded(),
                contentEncrypted, row.getCreatedAt(), question, answer, error);
    }

    private String decryptSafely(String cipher, Long id, String field) {
        if (cipher == null || cipher.isBlank()) {
            return null;
        }
        try {
            return crypto.decrypt(cipher);
        } catch (RuntimeException e) {
            log.warn("RAG 问答日志字段解密失败: id={} field={}", id, field);
            return DECRYPT_FAILED;
        }
    }

    private List<Long> parseSourceIds(String sourceIds) {
        if (sourceIds == null || sourceIds.isBlank()) {
            return List.of();
        }
        List<Long> values = new ArrayList<>();
        for (String part : sourceIds.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty() && trimmed.chars().allMatch(Character::isDigit)) {
                try {
                    values.add(Long.parseLong(trimmed));
                } catch (NumberFormatException ignored) {
                    // 极端情况下数据库内容异常，忽略单个坏值即可，不影响整页日志。
                }
            }
        }
        return List.copyOf(values);
    }

    private String normalizeRequestId(String raw) {
        String value = raw == null ? "" : raw.replaceAll("[^A-Za-z0-9._-]", "");
        if (value.isEmpty()) {
            value = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        return value.length() > 64 ? value.substring(0, 64) : value;
    }

    private String normalizeEndpoint(String endpoint) {
        return ENDPOINT_STREAM.equalsIgnoreCase(endpoint) ? ENDPOINT_STREAM : ENDPOINT_CHAT;
    }

    private String normalizeStatus(String status) {
        if (STATUS_SUCCESS.equalsIgnoreCase(status)) {
            return STATUS_SUCCESS;
        }
        if (STATUS_CANCELLED.equalsIgnoreCase(status)) {
            return STATUS_CANCELLED;
        }
        return STATUS_FAILED;
    }

    private String clipPlain(String value, int maxChars) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        int max = Math.max(1, maxChars);
        if (value.length() <= max) {
            return value;
        }
        int end = value.offsetByCodePoints(0, Math.min(max, value.codePointCount(0, value.length())));
        return value.substring(0, end) + "…";
    }
}
