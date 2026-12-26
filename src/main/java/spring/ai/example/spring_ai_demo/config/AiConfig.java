package spring.ai.example.spring_ai_demo.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import spring.ai.example.spring_ai_demo.prompt.AiPrompts;

/**
 * Spring AI 配置
 *
 * - ChatClient：业务侧使用的高层 API（自动编排工具调用循环、拦截器链）
 * - ChatMemory：多轮对话记忆（滑动窗口，控制 token 成本）
 */
@Configuration
public class AiConfig {

    /** 记忆窗口：只保留最近 20 条消息（控制上下文长度与成本） */
    private static final int MAX_MESSAGES = 20;

    @Bean
    public ChatMemory chatMemory() {
        return MessageWindowChatMemory.builder()
                .maxMessages(MAX_MESSAGES)
                .build();
    }

    @Bean
    public ChatClient chatClient(ChatClient.Builder builder,
                                 ChatMemory chatMemory,
                                 SyncMcpToolCallbackProvider mcpTools) {
        return builder
                .defaultSystem(AiPrompts.BASE_SYSTEM)
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .defaultToolCallbacks(mcpTools)
                .build();
    }
}
