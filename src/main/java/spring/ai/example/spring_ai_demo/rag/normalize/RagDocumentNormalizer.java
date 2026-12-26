package spring.ai.example.spring_ai_demo.rag.normalize;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.rag.clean.TextNormalizer;
import spring.ai.example.spring_ai_demo.rag.model.ArticleSourceRecord;
import spring.ai.example.spring_ai_demo.rag.model.CleanedContent;
import spring.ai.example.spring_ai_demo.rag.model.RagBlock;
import spring.ai.example.spring_ai_demo.rag.model.RagBlockType;
import spring.ai.example.spring_ai_demo.rag.model.RagDocument;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 把“采集的原始文章 + 清洗结果”组装成可幂等落库的 RagDocument。
 */
@Component
public class RagDocumentNormalizer {

    public static final String SOURCE_TYPE = "BLOG_ARTICLE";
    public static final String SCHEMA_VERSION = "rag-clean-v1";
    public static final String VISIBILITY_PUBLIC = "PUBLIC";

    private final ZoneId sourceZone;

    public RagDocumentNormalizer(@Value("${rag.ingest.source-zone:Asia/Shanghai}") String sourceZoneId) {
        this.sourceZone = ZoneId.of(sourceZoneId);
    }

    public RagDocument toDocument(ArticleSourceRecord source, CleanedContent cleaned, Instant indexedAt) {
        String title = TextNormalizer.normalizeInline(source.getTitle());
        if (title.isEmpty()) {
            title = "未命名文章";
        }
        title = TextNormalizer.truncate(title, 255);

        String summary = TextNormalizer.normalizeSummary(source.getSummary());
        if (summary.isEmpty()) {
            summary = buildExcerpt(cleaned);
        }

        String authorName = TextNormalizer.normalizeInline(source.getAuthorName());
        if (authorName.isEmpty()) {
            authorName = "未知作者";
        }
        authorName = TextNormalizer.truncate(authorName, 100);

        String category = TextNormalizer.normalizeInline(source.getCategory());
        if (category.isEmpty()) {
            category = "未分类";
        }
        category = TextNormalizer.truncate(category, 64);

        List<String> tags = normalizeTags(source.getTags());
        LocalDateTime sourceUpdated = source.getUpdateTime() != null
                ? source.getUpdateTime() : source.getCreateTime();
        LocalDateTime sourceCreated = source.getCreateTime() != null
                ? source.getCreateTime() : sourceUpdated;
        Instant createdAt = sourceCreated == null ? indexedAt : sourceCreated.atZone(sourceZone).toInstant();
        Instant updatedAt = sourceUpdated == null ? indexedAt : sourceUpdated.atZone(sourceZone).toInstant();

        RagDocument withoutHash = RagDocument.builder()
                .sourceType(SOURCE_TYPE)
                .sourceId(source.getId())
                .title(title)
                .summary(summary)
                .authorId(source.getAuthorId())
                .authorName(authorName)
                .category(category)
                .tags(tags)
                .visibility(VISIBILITY_PUBLIC)
                .sourceFormat(cleaned.format().name())
                .canonicalUrl("/article/" + source.getId())
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .schemaVersion(SCHEMA_VERSION)
                .blocks(cleaned.blocks())
                .plainText(cleaned.plainText())
                .blockCount(cleaned.blocks().size())
                .indexedAt(indexedAt)
                .build();

        return withoutHash.toBuilder().contentHash(fingerprint(withoutHash)).build();
    }

    /**
     * 只对“会影响检索/展示的规范化内容”做哈希：源更新时间、本次 indexedAt 不参与。
     * 这样阅读量变化或重复扫描不会被当成正文变化；清洗规则变更时通过 SCHEMA_VERSION 触发重建。
     */
    public String fingerprint(RagDocument document) {
        StringBuilder canonical = new StringBuilder();
        appendField(canonical, "schemaVersion", SCHEMA_VERSION);
        appendField(canonical, "sourceType", document.getSourceType());
        appendField(canonical, "sourceId", String.valueOf(document.getSourceId()));
        appendField(canonical, "title", document.getTitle());
        appendField(canonical, "summary", document.getSummary());
        appendField(canonical, "authorId", String.valueOf(document.getAuthorId()));
        appendField(canonical, "authorName", document.getAuthorName());
        appendField(canonical, "category", document.getCategory());
        appendField(canonical, "visibility", document.getVisibility());
        appendField(canonical, "sourceFormat", document.getSourceFormat());
        appendField(canonical, "canonicalUrl", document.getCanonicalUrl());
        appendField(canonical, "tagCount", String.valueOf(document.getTags().size()));
        for (int i = 0; i < document.getTags().size(); i++) {
            appendField(canonical, "tag." + i, document.getTags().get(i));
        }
        appendField(canonical, "blockCount", String.valueOf(document.getBlocks().size()));
        for (RagBlock block : document.getBlocks()) {
            appendField(canonical, "block.ordinal", String.valueOf(block.ordinal()));
            appendField(canonical, "block.type", block.type().name());
            appendField(canonical, "block.level", String.valueOf(block.headingLevel()));
            appendField(canonical, "block.headingPath", String.join("\u001F", block.headingPath()));
            appendField(canonical, "block.text", block.text());
        }
        return sha256(canonical.toString());
    }

    List<String> normalizeTags(String rawTags) {
        if (rawTags == null || rawTags.isBlank()) {
            return List.of();
        }
        Map<String, String> unique = new LinkedHashMap<>();
        for (String part : rawTags.split("[,，、;；\\n]+")) {
            String tag = TextNormalizer.normalizeInline(part).replaceFirst("^#+", "").strip();
            if (tag.isEmpty()) {
                continue;
            }
            unique.putIfAbsent(tag.toLowerCase(Locale.ROOT), TextNormalizer.truncate(tag, 64));
            if (unique.size() >= 30) {
                break;
            }
        }
        return List.copyOf(new ArrayList<>(unique.values()));
    }

    private String buildExcerpt(CleanedContent cleaned) {
        for (RagBlock block : cleaned.blocks()) {
            if (block.type() != RagBlockType.HEADING && block.type() != RagBlockType.CODE) {
                String text = TextNormalizer.normalizeInline(block.text());
                if (!text.isEmpty()) {
                    return TextNormalizer.truncate(text, 200);
                }
            }
        }
        return TextNormalizer.truncate(TextNormalizer.normalizeInline(cleaned.plainText()), 200);
    }

    private void appendField(StringBuilder target, String key, String value) {
        target.append(key.length()).append(':').append(key).append('=')
                .append(value == null ? -1 : value.length()).append(':')
                .append(value == null ? "" : value).append('\n');
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
