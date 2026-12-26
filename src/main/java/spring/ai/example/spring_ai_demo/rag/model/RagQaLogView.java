package spring.ai.example.spring_ai_demo.rag.model;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理员查看问答日志的返回结构。默认不返回明文；只有显式 reveal=true 才解密。
 */
public record RagQaLogView(
        Long id,
        String requestId,
        Long userId,
        String conversationHash,
        String endpoint,
        String status,
        long latencyMs,
        Long firstTokenMs,
        int questionChars,
        int answerChars,
        int retrievedCount,
        List<Long> sourceIds,
        Double topScore,
        boolean retrievalDegraded,
        boolean contentEncrypted,
        LocalDateTime createdAt,
        String question,
        String answerPreview,
        String error
) {
}
