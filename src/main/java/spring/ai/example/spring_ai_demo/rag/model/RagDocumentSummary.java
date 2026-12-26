package spring.ai.example.spring_ai_demo.rag.model;

import java.time.Instant;
import java.util.List;

/**
 * 管理端查看知识库时使用的轻量视图，不把 blocks/plain_text 这类大字段搬到列表接口。
 */
public record RagDocumentSummary(
        Long id,
        Long sourceId,
        String title,
        String category,
        List<String> tags,
        String visibility,
        String sourceFormat,
        int blockCount,
        String contentHash,
        Instant indexedAt
) {
}
