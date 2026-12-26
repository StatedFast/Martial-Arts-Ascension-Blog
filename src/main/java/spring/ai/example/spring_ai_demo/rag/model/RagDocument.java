package spring.ai.example.spring_ai_demo.rag.model;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.time.Instant;
import java.util.List;

/**
 * 规范化后的知识库文档（第一步的最终产物）。不含 chunk 和 embedding。
 */
@Getter
@Builder(toBuilder = true)
@EqualsAndHashCode
@ToString
public class RagDocument {
    private final String sourceType;
    private final Long sourceId;
    private final String title;
    private final String summary;
    private final Long authorId;
    private final String authorName;
    private final String category;
    private final List<String> tags;
    private final String visibility;
    private final String sourceFormat;
    private final String canonicalUrl;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final String contentHash;
    private final String schemaVersion;
    private final List<RagBlock> blocks;
    private final String plainText;
    private final int blockCount;
    private final Instant indexedAt;
}
