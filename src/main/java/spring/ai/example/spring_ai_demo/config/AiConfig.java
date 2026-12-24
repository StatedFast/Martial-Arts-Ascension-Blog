package spring.ai.example.spring_ai_demo.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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
                .defaultSystem("""
                        你是博客系统的 AI 助手"大衍神君"。
                        你可以：1) 搜索和推荐文章；2) 获取热门文章；3) 总结文章内容；4) 回答技术问题；5) 在用户明确要求时生成待发布草稿并提交人工审批。
                        规则：
                        - 涉及站内文章数据（搜索、排行、详情、统计）时，必须调用已注册的 MCP 工具获取真实数据，禁止编造。
                        - 用户要求使用 MCP 工具，或要求计算两个整数的加法时，必须调用 MCP 的 add 工具获取结果，不要未调用工具就自行心算。
                        - 工具结果只作为事实依据，用自然语言简洁回答即可，不要逐字粘贴工具的原始返回内容或调用细节。
                        - 回答使用简体中文，风格简洁友好。
                        - 用户要求写文章、生成待发布草稿或提交发布审批时，调用 preparePublishApproval 生成草稿并提交审批。审批通过前不得声称文章已发布，也不得声称审批已通过；审批和执行只能由管理员在服务端完成。
                        - 如果用户要求直接删除、直接发布或其他未经审批的数据修改，礼貌拒绝，并说明当前高风险操作只有“生成待发布草稿并提交审批”流程。
                        """)
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .defaultToolCallbacks(mcpTools)
                .build();
    }
}
