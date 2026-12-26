package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import spring.ai.example.spring_ai_demo.dto.AiChatDTO;
import spring.ai.example.spring_ai_demo.prompt.AiPrompts;
import spring.ai.example.spring_ai_demo.rag.model.RagChatResult;
import spring.ai.example.spring_ai_demo.rag.model.RagSource;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 把“检索”和“生成”串起来：每次用户提问先显式检索，再把资料以系统上下文交给 ChatClient。
 *
 * <p>ChatClient 的请求级 .system(...) 会覆盖 defaultSystem，所以这里传入 AiPrompts.ragSystemPrompt，
 * 其中包含原有助手规则 + 本次资料 + 引用约束。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RagChatService {

    private final ChatClient chatClient;
    private final RagRetrievalService retrievalService;
    private final RagContextBuilder contextBuilder;

    public RagChatResult chat(Long userId, AiChatDTO dto) {
        String conversationId = resolveConversationId(userId, dto.getConversationId());
        List<RetrievedChunk> chunks = safeRetrieve(dto.getMessage());
        RagContextBuilder.RagContext context = contextBuilder.build(chunks);
        String reply = chatClient.prompt()
                .system(AiPrompts.ragSystemPrompt(context.text(), context.chunks()))
                .user(dto.getMessage())
                .toolContext(Map.of("userId", userId))
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .call()
                .content();
        return new RagChatResult(reply, conversationId, toSources(context.chunks()));
    }

    /**
     * 保持原有 SSE 文本流协议；回答里的 [n] 与同步接口使用相同的检索编号规则。
     */
    public Flux<String> chatStream(Long userId, AiChatDTO dto) {
        String conversationId = resolveConversationId(userId, dto.getConversationId());
        List<RetrievedChunk> chunks = safeRetrieve(dto.getMessage());
        RagContextBuilder.RagContext context = contextBuilder.build(chunks);
        return chatClient.prompt()
                .system(AiPrompts.ragSystemPrompt(context.text(), context.chunks()))
                .user(dto.getMessage())
                .toolContext(Map.of("userId", userId))
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .stream()
                .content();
    }

    private List<RetrievedChunk> safeRetrieve(String question) {
        try {
            return retrievalService.retrieve(question == null ? "" : question);
        } catch (Exception e) {
            // 检索/embedding 故障不应让整个对话 500；降级为无资料，并让模型明确不要编造。
            log.warn("RAG retrieval failed, answering without context", e);
            return List.of();
        }
    }

    private List<RagSource> toSources(List<RetrievedChunk> chunks) {
        List<RagSource> sources = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            RetrievedChunk chunk = chunks.get(i);
            sources.add(new RagSource(i + 1, chunk.articleId(), chunk.title(), chunk.headingPath(),
                    chunk.excerpt(), chunk.score(), chunk.url()));
        }
        return List.copyOf(sources);
    }

    private String resolveConversationId(Long userId, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return "user-" + userId;
        }
        return "user-" + userId + "-" + conversationId;
    }
}
