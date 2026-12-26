package spring.ai.example.spring_ai_demo.rag.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 采集阶段的原始文章投影。
 *
 * <p>只带 RAG 需要的字段，不把 view_count / like_count 等高频变化字段带进链路，
 * 避免“阅读量 +1”导致正文被反复清洗、重新向量化。
 */
@Data
public class ArticleSourceRecord {
    private Long id;
    private String title;
    private String content;
    private String summary;
    private Long authorId;
    private String authorName;
    private String category;
    private String tags;
    private Integer status;
    private Integer deleted;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
