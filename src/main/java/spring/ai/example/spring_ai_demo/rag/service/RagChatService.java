package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import spring.ai.example.spring_ai_demo.dto.AiChatDTO;
import spring.ai.example.spring_ai_demo.prompt.AiPrompts;
import spring.ai.example.spring_ai_demo.rag.config.RagQaLogProperties;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;
import spring.ai.example.spring_ai_demo.rag.model.RagChatResult;
import spring.ai.example.spring_ai_demo.rag.model.RagQaLogEvent;
import spring.ai.example.spring_ai_demo.rag.model.RagSource;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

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
    private final RagQaLogService qaLogService;
    private final RagQaLogProperties qaLogProperties;
    private final RagEvidenceRegistry evidenceRegistry;

    public RagChatResult chat(Long userId, AiChatDTO dto) {
        return chat(userId, null, dto);
    }

    public RagChatResult chat(Long userId, String role, AiChatDTO dto) {
        long startNanos = System.nanoTime();
        String requestId = MDC.get("requestId");
        String question = dto.getMessage();
        String conversationId = resolveConversationId(userId, dto.getConversationId());
        RagAccessScope scope = RagAccessScope.of(userId, role);
        RetrievalOutcome retrieval = safeRetrieve(question, scope);
        String evidenceKey = null;
        try {
            RagContextBuilder.RagContext context = contextBuilder.build(retrieval.chunks());
            evidenceKey = evidenceRegistry.open(context.chunks());
            RagEvidenceCollector collector = evidenceRegistry.get(evidenceKey);
            String rawReply = chatClient.prompt()
                    .system(AiPrompts.ragSystemPrompt(context.text(), context.chunks()))
                    .user(question)
                    .toolContext(toolContext(userId, role, question, evidenceKey))
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                    .call()
                    .content();
            List<RetrievedChunk> evidence = collector == null ? context.chunks() : collector.chunks();
            String reply = RagCitationGuard.enforce(rawReply, evidence.size());
            RetrievalOutcome finalOutcome = new RetrievalOutcome(evidence, retrieval.degraded());
            RagChatResult result = new RagChatResult(reply, conversationId, toSources(evidence));
            recordQaLog(requestId, userId, conversationId, RagQaLogService.ENDPOINT_CHAT,
                    RagQaLogService.STATUS_SUCCESS, question, reply,
                    reply == null ? 0 : reply.length(), null, null,
                    finalOutcome, startNanos);
            return result;
        } catch (RuntimeException e) {
            // 记录失败不能改变原本要返回给用户的异常：先记日志（内部也会兜底），再原样抛出。
            recordQaLog(requestId, userId, conversationId, RagQaLogService.ENDPOINT_CHAT,
                    RagQaLogService.STATUS_FAILED, question, null, 0, null, e.getMessage(),
                    retrieval, startNanos);
            throw e;
        } finally {
            evidenceRegistry.close(evidenceKey);
        }
    }

    /**
     * 保持原有 SSE 文本流协议；回答里的 [n] 与同步接口使用相同的检索编号规则。
     */
    public Flux<String> chatStream(Long userId, AiChatDTO dto) {
        return chatStream(userId, null, dto);
    }

    public Flux<String> chatStream(Long userId, String role, AiChatDTO dto) {
        long startNanos = System.nanoTime();
        String requestId = MDC.get("requestId");
        String question = dto.getMessage();
        String conversationId = resolveConversationId(userId, dto.getConversationId());
        RagAccessScope scope = RagAccessScope.of(userId, role);
        RetrievalOutcome retrieval = safeRetrieve(question, scope);
        RagContextBuilder.RagContext context;
        Flux<String> content;
        String evidenceKey = null;
        try {
            context = contextBuilder.build(retrieval.chunks());
            evidenceKey = evidenceRegistry.open(context.chunks());
            content = chatClient.prompt()
                    .system(AiPrompts.ragSystemPrompt(context.text(), context.chunks()))
                    .user(question)
                    .toolContext(toolContext(userId, role, question, evidenceKey))
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                    .stream()
                    .content();
        } catch (RuntimeException e) {
            evidenceRegistry.close(evidenceKey);
            recordQaLog(requestId, userId, conversationId, RagQaLogService.ENDPOINT_STREAM,
                    RagQaLogService.STATUS_FAILED, question, null, 0, null, e.getMessage(),
                    retrieval, startNanos);
            return Flux.error(e);
        }

        // 回答可能很长，但日志只需要一段预览。这里最多保留预览上限 + 1 个字符，
        // 服务层截断时会用最后一个位置追加省略号；完整回答不会为了日志常驻内存。
        StreamLogState state = new StreamLogState(Math.max(1, qaLogProperties.getMaxAnswerPreviewChars()) + 1);
        RagEvidenceCollector collector = evidenceRegistry.get(evidenceKey);
        AtomicReference<String> finalAnswer = new AtomicReference<>();
        final String openedEvidenceKey = evidenceKey;
        return content
                .doOnNext(state::onToken)
                // 强制引用必须看完整回答，故 SSE 先聚合、校验后再一次性输出；
                // 代价是放弃逐 token 显示，换来“不合规回答不会先展示给用户”。
                .collectList()
                .defaultIfEmpty(List.of())
                .map(parts -> RagCitationGuard.enforce(String.join("", parts),
                        collector == null ? 0 : collector.chunks().size()))
                .doOnNext(finalAnswer::set)
                .flatMapMany(Flux::just)
                .doOnComplete(() -> recordQaLog(requestId, userId, conversationId,
                        RagQaLogService.ENDPOINT_STREAM, RagQaLogService.STATUS_SUCCESS,
                        question, finalAnswer.get(), finalAnswer.get() == null ? 0 : finalAnswer.get().length(),
                        state.firstTokenMs(startNanos), null,
                        new RetrievalOutcome(collector == null ? retrieval.chunks() : collector.chunks(),
                                retrieval.degraded()), startNanos))
                .doOnError(e -> recordQaLog(requestId, userId, conversationId,
                        RagQaLogService.ENDPOINT_STREAM, RagQaLogService.STATUS_FAILED,
                        question, state.preview(), state.answerChars(), state.firstTokenMs(startNanos),
                        e.getMessage(), retrieval, startNanos))
                .doOnCancel(() -> recordQaLog(requestId, userId, conversationId,
                        RagQaLogService.ENDPOINT_STREAM, RagQaLogService.STATUS_CANCELLED,
                        question, state.preview(), state.answerChars(), state.firstTokenMs(startNanos),
                        null, retrieval, startNanos))
                .doFinally(signal -> evidenceRegistry.close(openedEvidenceKey));
    }

    private RetrievalOutcome safeRetrieve(String question, RagAccessScope scope) {
        try {
            return new RetrievalOutcome(retrievalService.retrieve(question == null ? "" : question, scope), false);
        } catch (Exception e) {
            // 检索/embedding 故障不应让整个对话 500；降级为无资料，并让模型明确不要编造。
            log.warn("RAG retrieval failed, answering without context", e);
            return new RetrievalOutcome(List.of(), true);
        }
    }

    private Map<String, Object> toolContext(Long userId, String role, String question, String evidenceKey) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("userId", userId);
        if (role != null && !role.isBlank()) {
            context.put("role", role);
        }
        if (question != null) {
            context.put("question", question);
        }
        context.put("ragEvidenceKey", evidenceKey);
        return context;
    }

    /**
     * 统一构造问答日志事件。只带元数据和截断后的正文；真正的加密在 RagQaLogService 的异步线程中完成。
     */
    private void recordQaLog(String requestId, Long userId, String conversationId, String endpoint,
                             String status, String question, String answer, int answerChars,
                             Long firstTokenMs, String error, RetrievalOutcome retrieval, long startNanos) {
        try {
            List<RetrievedChunk> chunks = retrieval.chunks();
            String sourceIds = chunks.stream()
                    .map(RetrievedChunk::articleId)
                    .distinct()
                    .map(String::valueOf)
                    .collect(Collectors.joining(","));
            Double topScore = chunks.stream()
                    .map(RetrievedChunk::score)
                    .max(Double::compareTo)
                    .orElse(null);
            qaLogService.record(RagQaLogEvent.builder()
                    .requestId(requestId)
                    .endpoint(endpoint)
                    .userId(userId)
                    .conversationId(conversationId)
                    .status(status)
                    .latencyMs(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos))
                    .firstTokenMs(firstTokenMs)
                    .question(question)
                    .answer(answer)
                    .answerChars(answerChars)
                    .error(error)
                    .retrievedCount(chunks.size())
                    .sourceIds(sourceIds)
                    .topScore(topScore)
                    .retrievalDegraded(retrieval.degraded())
                    .build());
        } catch (Exception e) {
            // 日志属于旁路能力，绝不能因为日志代码异常影响正常问答。
            log.warn("提交 RAG 问答日志失败: {}", e.getMessage());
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

    private record RetrievalOutcome(List<RetrievedChunk> chunks, boolean degraded) {
    }

    /**
     * 单次流式调用的日志状态。只保留有界的回答预览和计数；firstTokenNanos 为 -1 表示首个 token 尚未到达。
     */
    private static final class StreamLogState {
        private final int previewLimit;
        private final StringBuilder preview = new StringBuilder();
        private long firstTokenNanos = -1L;
        private int answerChars;

        private StreamLogState(int previewLimit) {
            this.previewLimit = previewLimit;
        }

        private void onToken(String token) {
            if (token == null || token.isEmpty()) {
                return;
            }
            if (firstTokenNanos < 0) {
                firstTokenNanos = System.nanoTime();
            }
            answerChars += token.length();
            int remaining = previewLimit - preview.length();
            if (remaining > 0) {
                preview.append(token, 0, Math.min(token.length(), remaining));
            }
        }

        private String preview() {
            return preview.toString();
        }

        private int answerChars() {
            return answerChars;
        }

        private Long firstTokenMs(long startNanos) {
            return firstTokenNanos < 0 ? null : TimeUnit.NANOSECONDS.toMillis(firstTokenNanos - startNanos);
        }
    }
}
