package spring.ai.example.spring_ai_demo.rag.model;

/**
 * 返回给前端的引用来源；index 必须与回答里的 [n] 一一对应。
 */
public record RagSource(
        int index,
        long articleId,
        String title,
        String headingPath,
        String excerpt,
        double score,
        String url
) {
}
