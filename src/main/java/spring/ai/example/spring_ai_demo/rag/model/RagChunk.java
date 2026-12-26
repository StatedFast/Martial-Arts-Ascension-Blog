package spring.ai.example.spring_ai_demo.rag.model;

import java.util.List;

/**
 * 一个可被检索的 chunk。它还没入库，因此没有数据库 id。
 */
public record RagChunk(
        int chunkIndex,
        String title,
        List<String> headingPath,
        String text,
        int charCount,
        String contentHash
) {
    public RagChunk {
        headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
    }

    /**
     * 用于生成向量的文本：标题和章节路径提供语义锚点，正文保留上下文。
     */
    public String embeddingText() {
        String path = headingPath.isEmpty() ? "（无标题）" : String.join(" > ", headingPath);
        return "标题：" + title + "\n章节：" + path + "\n内容：" + text;
    }
}
