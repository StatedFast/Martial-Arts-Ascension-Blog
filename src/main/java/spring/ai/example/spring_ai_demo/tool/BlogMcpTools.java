package spring.ai.example.spring_ai_demo.tool;

import org.springaicommunity.mcp.annotation.McpMeta;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 博客工具的 MCP 适配层。
 *
 * <p>通过 Spring AI 的 @McpTool 注解把已有四个工具注册到同一个
 * Streamable HTTP MCP Server（/mcp）。业务实现仍委托给 {@link BlogTools}，
 * 原有 HTTP 接口和进程内 @Tool 保持不变。</p>
 *
 * <p>getMyArticleStats 不接收 userId 工具参数：调用方通过 MCP 请求的
 * _meta.userId 传入身份（Spring AI 的 SyncMcpToolCallback 会自动把 ChatClient
 * 的 ToolContext 转为 _meta），避免模型伪造用户 ID。</p>
 */
@Component
public class BlogMcpTools {

    private final BlogTools blogTools;

    public BlogMcpTools(BlogTools blogTools) {
        this.blogTools = blogTools;
    }

    @McpTool(
            name = "searchArticles",
            title = "搜索博客文章",
            description = "根据关键词和分类搜索博客文章，返回匹配文章的ID、标题、分类、浏览量和摘要。当用户想查找、搜索、推荐文章时使用。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String searchArticles(
            @McpToolParam(description = "搜索关键词，如 JWT、Spring、缓存") String keyword,
            @McpToolParam(description = "文章分类，用户没有指定分类时传空字符串", required = false) String category) {
        return blogTools.searchArticles(keyword, category);
    }

    @McpTool(
            name = "getHotArticles",
            title = "热门文章排行",
            description = "获取全站最热门的文章排行榜（按热度排序）。当用户问什么文章最受欢迎、最热、最火时使用。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getHotArticles(
            @McpToolParam(description = "返回文章数量，默认5，最大10", required = false) Integer limit) {
        return blogTools.getHotArticles(limit == null ? 5 : limit);
    }

    @McpTool(
            name = "getArticleDetail",
            title = "文章详情",
            description = "根据文章ID获取完整标题和正文内容，用于总结、分析或评价文章。用户要求总结某篇文章时使用。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getArticleDetail(
            @McpToolParam(description = "文章ID，例如 1") Long articleId) {
        return blogTools.getArticleDetail(articleId);
    }

    @McpTool(
            name = "getMyArticleStats",
            title = "当前用户文章统计",
            description = "获取当前登录用户自己的文章发布统计（按月份分组）。当用户问自己发布了多少文章时使用。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getMyArticleStats(McpMeta meta) {
        Object userId = meta == null ? null : meta.get("userId");
        if (userId == null) {
            return "当前用户未登录，无法获取个人文章统计";
        }
        return blogTools.getMyArticleStats(new ToolContext(Map.of("userId", userId)));
    }
}
