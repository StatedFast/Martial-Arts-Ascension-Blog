package spring.ai.example.spring_ai_demo.rag.model;

import java.util.List;

/**
 * 同步 RAG 对话响应；流式接口为保持原有前端契约仍只返回文本 token。
 */
public record RagChatResult(
        String reply,
        String conversationId,
        List<RagSource> sources
) {
}
