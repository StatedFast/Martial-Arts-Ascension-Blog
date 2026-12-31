package spring.ai.example.spring_ai_demo.tool;

import org.springaicommunity.mcp.annotation.McpMeta;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.dto.ArticleDTO;
import spring.ai.example.spring_ai_demo.entity.ApprovalRequest;
import spring.ai.example.spring_ai_demo.exception.BusinessException;
import spring.ai.example.spring_ai_demo.service.ApprovalService;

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
    private final ApprovalService approvalService;

    public BlogMcpTools(BlogTools blogTools, ApprovalService approvalService) {
        this.blogTools = blogTools;
        this.approvalService = approvalService;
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
            description = "根据文章ID和当前用户问题，在权限校验后从这篇文章的知识库分块中检索最相关的原文片段（不是整篇正文截断）。用于总结、分析或定位文章内容；返回值里的 [n] 是本轮证据编号，引用时必须标注。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getArticleDetail(
            @McpToolParam(description = "文章ID，例如 1") Long articleId,
            McpMeta meta) {
        Map<String, Object> context = new java.util.LinkedHashMap<>();
        for (String key : java.util.List.of("userId", "role", "question", "ragEvidenceKey")) {
            Object value = meta == null ? null : meta.get(key);
            if (value != null) {
                context.put(key, value);
            }
        }
        return blogTools.getArticleDetail(articleId, new ToolContext(context));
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

    /**
     * 高风险写工具：只创建 status=0 的待发布草稿和 PENDING 审批单。
     * 它没有发布、删除或审批能力；审批与执行只能由管理员通过服务端接口完成。
     * 申请人 userId 从服务端注入的 MCP _meta 读取，不接受模型以工具参数伪造。
     */
    @McpTool(
            name = "preparePublishApproval",
            title = "生成待发布草稿并提交审批",
            description = "为用户生成一篇 status=0 的待发布博客草稿并提交人工审批。"
                    + "仅有站内用户明确要求写文章或提交发布审批时使用；审批通过前不会公开文章。"
                    + "该工具不执行发布、删除或审批。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String preparePublishApproval(
            @McpToolParam(description = "文章标题，最多 200 个字符") String title,
            @McpToolParam(description = "文章正文，最多 200000 个字符") String content,
            @McpToolParam(description = "文章摘要，可选", required = false) String summary,
            @McpToolParam(description = "文章分类，可选", required = false) String category,
            @McpToolParam(description = "文章标签，逗号分隔，可选", required = false) String tags,
            @McpToolParam(description = "封面图片 URL，可选", required = false) String coverImage,
            McpMeta meta) {
        Long userId = userId(meta);
        if (userId == null) {
            return "提交审批失败：当前用户未登录，无法识别申请人";
        }
        try {
            ArticleDTO dto = new ArticleDTO();
            dto.setTitle(title);
            dto.setContent(content);
            dto.setSummary(summary);
            dto.setCategory(category);
            dto.setTags(tags);
            dto.setCoverImage(coverImage);
            ApprovalRequest request = approvalService.submitPublishApproval(userId, dto);
            return "已生成待发布草稿（文章ID=" + request.getArticleId()
                    + "）并提交审批（审批单ID=" + request.getId()
                    + "），当前状态：PENDING。"
                    + "审批通过前文章不会发布；只有管理员登录服务端审批并执行后才会公开。";
        } catch (BusinessException e) {
            return "提交审批失败：" + e.getMessage();
        }
    }

    private Long userId(McpMeta meta) {
        Object raw = meta == null ? null : meta.get("userId");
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
}
