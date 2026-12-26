package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.rag.config.RagRetrievalProperties;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;

import java.util.List;
import java.util.ArrayList;

/**
 * 把检索结果转成带 [n] 编号的纯文本资料块；编号按检索排名从 1 开始，和 RagSource 保持一致。
 */
@Component
@RequiredArgsConstructor
public class RagContextBuilder {

    private final RagRetrievalProperties properties;

    public RagContext build(List<RetrievedChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return new RagContext("", List.of());
        }
        StringBuilder context = new StringBuilder();
        List<RetrievedChunk> included = new ArrayList<>();
        int max = Math.max(1000, properties.getMaxContextChars());
        for (int i = 0; i < chunks.size(); i++) {
            RetrievedChunk chunk = chunks.get(i);
            StringBuilder block = new StringBuilder();
            block.append('[').append(i + 1).append("] 《").append(chunk.title()).append("》");
            if (chunk.headingPath() != null && !chunk.headingPath().isBlank()) {
                block.append(" / ").append(chunk.headingPath());
            }
            block.append('\n').append(chunk.text()).append("\n\n");
            if (context.length() + block.length() > max) {
                break;
            }
            context.append(block);
            included.add(chunk);
        }
        return new RagContext(context.toString(), List.copyOf(included));
    }

    /**
     * text 是真正送进 prompt 的资料；chunks 只包含完整放进 text 的片段，用来生成与 [n] 对齐的来源。
     */
    public record RagContext(String text, List<RetrievedChunk> chunks) {
    }
}
