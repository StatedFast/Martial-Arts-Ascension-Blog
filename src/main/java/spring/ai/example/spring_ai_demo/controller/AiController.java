package spring.ai.example.spring_ai_demo.controller;

import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import spring.ai.example.spring_ai_demo.annotation.RateLimit;
import spring.ai.example.spring_ai_demo.common.Result;
import spring.ai.example.spring_ai_demo.dto.AiChatDTO;
import spring.ai.example.spring_ai_demo.rag.model.RagChatResult;
import spring.ai.example.spring_ai_demo.rag.service.RagChatService;

/**
 * AI 助手接口（RAG：显式向量检索 + LLM + MCP 工具 + 记忆）
 *
 * 所有接口需要登录（JWT）：
 * - 登录用户 ID 通过 ToolContext 传给工具，用于个人数据隔离
 * - 会话 ID 按用户隔离，保证多轮对话互不串扰
 * - 接口均有限流，防止 AI 调用被刷导致费用失控
 */
@RestController
@RequestMapping("/api/ai")
public class AiController {

    private final RagChatService ragChatService;

    public AiController(RagChatService ragChatService) {
        this.ragChatService = ragChatService;
    }

    /**
     * 同步对话：先检索 rag_chunk 向量，再交给模型回答并返回引用；多轮对话带记忆
     */
    @RateLimit(limit = 10, window = 60, message = "AI 请求过于频繁，请稍后再试")
    @PostMapping("/chat")
    public Result<?> chat(@RequestAttribute("userId") Long userId,
                          @RequestAttribute(value = "role", required = false) String role,
                          @Valid @RequestBody AiChatDTO dto) {
        RagChatResult result = ragChatService.chat(userId, role, dto);
        return Result.success(result);
    }

    /**
     * 流式对话（SSE）：逐字返回，适合前端打字机效果
     */
    @RateLimit(limit = 10, window = 60, message = "AI 请求过于频繁，请稍后再试")
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> chatStream(@RequestAttribute("userId") Long userId,
                                   @RequestAttribute(value = "role", required = false) String role,
                                   @Valid @RequestBody AiChatDTO dto) {
        return ragChatService.chatStream(userId, role, dto);
    }
}
