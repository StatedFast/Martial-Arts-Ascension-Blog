package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.entity.Article;
import spring.ai.example.spring_ai_demo.mapper.ArticleMapper;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 以 MySQL 中文章当前状态为准的 RAG 可见性判定。
 *
 * <p>PostgreSQL 里的 visibility 只是采集时的快照。文章下架/删除后、增量采集清理
 * 向量之前，旧 chunk 仍可能存在。因此检索还要回查文章当前状态：公开文章所有人可读，
 * 草稿只允许作者本人和管理员读取，已删除或不存在的文章一律不可读。</p>
 */
@Component
@RequiredArgsConstructor
public class RagArticleAccessPolicy {

    private final ArticleMapper articleMapper;

    public boolean canView(Article article, RagAccessScope scope) {
        if (article == null) {
            return false;
        }
        RagAccessScope effectiveScope = scope == null ? RagAccessScope.anonymous() : scope;
        if (effectiveScope.isAdmin()) {
            return true;
        }
        if (Integer.valueOf(1).equals(article.getStatus())) {
            return true;
        }
        return effectiveScope.userId() != null
                && effectiveScope.userId().equals(article.getAuthorId());
    }

    public boolean canView(Long articleId, RagAccessScope scope) {
        return articleId != null && canView(articleMapper.selectById(articleId), scope);
    }

    /**
     * 返回这批文章中当前仍可见的 ID。selectBatchIds 带了 MyBatis-Plus 的逻辑删除条件，
     * 已删除文章不会出现在结果里。
     */
    public Set<Long> visibleArticleIds(Collection<Long> articleIds, RagAccessScope scope) {
        if (articleIds == null || articleIds.isEmpty()) {
            return Set.of();
        }
        RagAccessScope effectiveScope = scope == null ? RagAccessScope.anonymous() : scope;
        return articleMapper.selectBatchIds(articleIds).stream()
                .filter(article -> canView(article, effectiveScope))
                .map(Article::getId)
                .collect(Collectors.toUnmodifiableSet());
    }
}
