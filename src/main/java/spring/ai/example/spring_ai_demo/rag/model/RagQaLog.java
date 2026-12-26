package spring.ai.example.spring_ai_demo.rag.model;

import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;

/**
 * rag_qa_log 一行记录。敏感字段只以密文形式存在，仓库层不会接收明文。
 */
@Getter
@Builder
public class RagQaLog {
    private final Long id;
    private final String requestId;
    private final Long userId;
    private final String conversationHash;
    private final String endpoint;
    private final String status;
    private final long latencyMs;
    private final Long firstTokenMs;
    private final int questionChars;
    private final int answerChars;
    private final int retrievedCount;
    private final String sourceIds;
    private final Double topScore;
    private final boolean retrievalDegraded;
    private final String questionCipher;
    private final String answerCipher;
    private final String errorCipher;
    private final LocalDateTime createdAt;
}
