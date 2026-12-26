package spring.ai.example.spring_ai_demo.rag.model;

import lombok.Builder;
import lombok.Getter;

/**
 * 问答日志的运行时事件。由 {@code RagChatService} 在回答成功、失败或取消时构造。
 * 其中 question/answer/error 仍是待截断、待加密的内容，不会直接写入数据库。
 */
@Getter
@Builder
public class RagQaLogEvent {
    private final String requestId;
    private final String endpoint;
    private final Long userId;
    private final String conversationId;
    private final String status;
    private final long latencyMs;
    private final Long firstTokenMs;
    private final String question;
    private final String answer;
    private final int answerChars;
    private final String error;
    private final int retrievedCount;
    private final String sourceIds;
    private final Double topScore;
    private final boolean retrievalDegraded;
}
