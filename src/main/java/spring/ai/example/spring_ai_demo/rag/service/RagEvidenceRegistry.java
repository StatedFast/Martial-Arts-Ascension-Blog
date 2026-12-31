package spring.ai.example.spring_ai_demo.rag.service;

import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 以不可猜测的 request evidenceKey 绑定当前请求的 collector。
 *
 * <p>MCP 工具在 HTTP 调用线程中执行，不能依赖 ThreadLocal；ChatClient 把该 key
 * 放进 ToolContext -> MCP _meta，工具的适配层原样取出后查回这次请求的编号表。
 * 请求结束（成功/失败/取消）一定 close，避免内存泄漏。</p>
 */
@Component
public class RagEvidenceRegistry {

    private final Map<String, RagEvidenceCollector> collectors = new ConcurrentHashMap<>();

    public String open(List<RetrievedChunk> initialChunks) {
        String key = UUID.randomUUID().toString();
        collectors.put(key, new RagEvidenceCollector(initialChunks));
        return key;
    }

    public RagEvidenceCollector get(String key) {
        return key == null ? null : collectors.get(key);
    }

    public void close(String key) {
        if (key != null) {
            collectors.remove(key);
        }
    }
}
