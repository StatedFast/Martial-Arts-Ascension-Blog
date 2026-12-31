package spring.ai.example.spring_ai_demo.tool;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.entity.Article;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;
import spring.ai.example.spring_ai_demo.rag.service.RagArticleAccessPolicy;
import spring.ai.example.spring_ai_demo.rag.service.RagEvidenceCollector;
import spring.ai.example.spring_ai_demo.rag.service.RagEvidenceRegistry;
import spring.ai.example.spring_ai_demo.rag.service.RagRetrievalService;
import spring.ai.example.spring_ai_demo.service.ArticleService;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 博客系统 AI 工具集（Tool Calling 核心）
 *
 * 原理：模型只负责"决定调用哪个工具、传什么参数"（返回 JSON 指令），
 * 真正的 Java 方法执行永远发生在本进程，执行结果回灌给模型后继续推理，
 * 直到模型不再请求工具，产出最终回答（tool loop）。
 *
 * 设计原则：
 * - 只读优先：目前只暴露查询类工具，避免 Agent 误操作业务数据
 * - 返回精简：只回传模型需要的关键字段，控制 token 消耗
 * - 权限隔离：用户身份通过 ToolContext 注入，不作为工具参数暴露给模型
 */
@Component
public class BlogTools {

    private final ArticleService articleService;
    private final RagRetrievalService retrievalService;
    private final RagArticleAccessPolicy articleAccessPolicy;
    private final RagEvidenceRegistry evidenceRegistry;

    public BlogTools(ArticleService articleService,
                     RagRetrievalService retrievalService,
                     RagArticleAccessPolicy articleAccessPolicy,
                     RagEvidenceRegistry evidenceRegistry) {
        this.articleService = articleService;
        this.retrievalService = retrievalService;
        this.articleAccessPolicy = articleAccessPolicy;
        this.evidenceRegistry = evidenceRegistry;
    }

    /** 按关键词/分类搜索文章（用户想找文章时调用） */
    @Tool(description = "根据关键词和分类搜索博客文章，返回匹配文章的ID、标题、分类、浏览量和摘要。当用户想查找、搜索、推荐文章时使用。")
    public String searchArticles(
            @ToolParam(description = "搜索关键词，如 JWT、Spring、缓存") String keyword,
            @ToolParam(description = "文章分类，用户没有指定分类时传空字符串", required = false) String category) {
        Page<Article> page = articleService.getArticlePage(1, 5, category, keyword, null);
        if (page.getRecords().isEmpty()) {
            return "没有找到匹配的文章（关键词：" + keyword + "）";
        }
        return page.getRecords().stream()
                .map(this::formatBrief)
                .collect(Collectors.joining("\n"));
    }

    /** 热门文章排行（用户问什么文章最受欢迎时调用） */
    @Tool(description = "获取全站最热门的文章排行榜（按热度排序）。当用户问什么文章最受欢迎、最热、最火时使用。")
    public String getHotArticles(
            @ToolParam(description = "返回文章数量，默认5，最大10") int limit) {
        int size = Math.max(1, Math.min(limit, 10));
        List<Article> hot = articleService.getHotArticles(size, null);
        if (hot == null || hot.isEmpty()) {
            return "暂时没有热门文章数据";
        }
        return hot.stream()
                .map(this::formatBrief)
                .collect(Collectors.joining("\n"));
    }

    /**
     * 文章详情（先检索、再取上下文）。
     *
     * <p>不再截断整篇正文：先校验当前用户对文章是否有可见权限，再用当前用户问题
     * 在这篇文章的 RAG chunk 里检索，只把最相关的片段交给模型。返回的 [n] 是
     * 本轮请求的全局证据编号，通过 RagEvidenceRegistry 与最终 sources 对齐。</p>
     */
    @Tool(description = "根据文章ID和当前用户问题，在权限校验后从该文章的知识库分块中检索最相关的原文片段（不是整篇正文截断）。用于总结、分析或定位文章内容；返回值中的 [n] 是本轮证据编号，引用时必须照常标注。")
    public String getArticleDetail(
            @ToolParam(description = "文章ID，例如 1") Long articleId,
            ToolContext toolContext) {
        Map<String, Object> context = toolContext == null || toolContext.getContext() == null
                ? Map.of() : toolContext.getContext();
        Long userId = asLong(context.get("userId"));
        String role = context.get("role") == null ? null : context.get("role").toString();
        RagAccessScope scope = RagAccessScope.of(userId, role);
        Article article = articleService.getById(articleId);
        if (!articleAccessPolicy.canView(article, scope)) {
            return "无法确定：文章不存在，或当前账号无权查看该文章。";
        }

        String question = asText(context.get("question"));
        if (question == null || question.isBlank()) {
            question = article.getTitle();
        }
        RagEvidenceCollector collector = evidenceRegistry.get(asText(context.get("ragEvidenceKey")));
        if (collector == null) {
            // 直接本地调用（没有 ChatClient 请求上下文）时仍使用同样的全局编号格式。
            collector = new RagEvidenceCollector(List.of());
        }
        List<RetrievedChunk> chunks;
        try {
            chunks = retrievalService.retrieveForArticle(question, articleId, scope);
        } catch (RuntimeException e) {
            return "无法确定：文章检索服务暂不可用，无法读取相关原文片段。";
        }
        if (chunks == null || chunks.isEmpty()) {
            return "无法确定：知识库中暂无这篇文章的可检索片段（可能尚未被采集，或当前账号无可见片段）。";
        }

        List<RagEvidenceCollector.NumberedEvidence> evidence = collector.register(chunks);
        StringBuilder result = new StringBuilder("标题：").append(article.getTitle())
                .append("\n分类：").append(article.getCategory())
                .append("\n标签：").append(article.getTags())
                .append("\n浏览量：").append(article.getViewCount())
                .append("\n");
        result.append("以下是这篇文章中与当前问题最相关的原文片段；方括号里的编号是本轮全局证据编号，回答引用这些片段时必须使用对应编号：\n");
        for (RagEvidenceCollector.NumberedEvidence item : evidence) {
            RetrievedChunk chunk = item.chunk();
            result.append('[').append(item.index()).append("] 《").append(chunk.title()).append("》");
            if (chunk.headingPath() != null && !chunk.headingPath().isBlank()) {
                result.append(" / ").append(chunk.headingPath());
            }
            result.append('\n').append(chunk.text()).append("\n\n");
        }
        return result.toString().stripTrailing();
    }

    /** 当前登录用户的文章统计（通过 ToolContext 获取身份，安全隔离） */
    @Tool(description = "获取当前登录用户自己的文章发布统计（按月份分组）。当用户问自己发布了多少文章时使用。")
    public String getMyArticleStats(ToolContext toolContext) {
        Object userId = toolContext.getContext().get("userId");
        if (userId == null) {
            return "当前用户未登录，无法获取个人文章统计";
        }
        List<Map<String, Object>> stats = articleService.getArchiveStats(Long.valueOf(userId.toString()));
        if (stats == null || stats.isEmpty()) {
            return "当前用户还没有发布过文章";
        }
        return stats.stream()
                .map(m -> m.get("month") + "：" + m.get("count") + " 篇")
                .collect(Collectors.joining("\n", "文章归档统计（月份：数量）\n", ""));
    }

    /** 统一格式化：控制返回给模型的字段数量，节省 token */
    private String formatBrief(Article a) {
        return "ID:" + a.getId() + " | " + a.getTitle()
                + " | 分类:" + a.getCategory()
                + " | 浏览:" + a.getViewCount() + " | 点赞:" + a.getLikeCount()
                + " | 摘要:" + a.getSummary();
    }

    private Long asLong(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.valueOf(raw.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String asText(Object raw) {
        return raw == null ? null : raw.toString();
    }
}
