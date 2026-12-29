package spring.ai.example.spring_ai_demo.config;

import io.modelcontextprotocol.client.McpSyncClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * MCP client 与 Web 服务在同一个应用中，不能用默认方式在 Bean 创建阶段连接：
 * 那时 Tomcat 还没开始监听 8081。等应用就绪后再初始化，机器人请求时就能读到 MCP 工具。
 */
@Component
@Slf4j
public class McpClientInitializer {

    private final List<McpSyncClient> mcpClients;

    public McpClientInitializer(List<McpSyncClient> mcpClients) {
        this.mcpClients = mcpClients;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initializeMcpClients() {
        mcpClients.forEach(client -> {
            if (!client.isInitialized()) {
                try {
                    client.initialize();
                } catch (Exception e) {
                    // 自连接 MCP 是增强能力，不是应用启动的硬前提；测试（MOCK 环境无 Tomcat）也应能加载上下文。
                    log.warn("MCP self client initialization failed; chat will continue without MCP tools: {}",
                            e.getMessage());
                }
            }
        });
    }
}
