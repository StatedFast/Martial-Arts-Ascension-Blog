package spring.ai.example.spring_ai_demo.service;

import lombok.extern.slf4j.Slf4j;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class DemoTools {

    @McpTool(description = "Add two numbers")
    public String add(
            @McpToolParam(description = "First number") int a,
            @McpToolParam(description = "Second number") int b) {
        String result = String.valueOf(a + b);
        log.info("MCP 工具调用: tool=add, a={}, b={}, result={}", a, b, result);
        return result;
    }


}
