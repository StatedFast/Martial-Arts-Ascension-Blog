package spring.ai.example.spring_ai_demo.tool;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.model.ToolContext;
import spring.ai.example.spring_ai_demo.entity.Article;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;
import spring.ai.example.spring_ai_demo.rag.service.RagArticleAccessPolicy;
import spring.ai.example.spring_ai_demo.rag.service.RagEvidenceRegistry;
import spring.ai.example.spring_ai_demo.rag.service.RagRetrievalService;
import spring.ai.example.spring_ai_demo.service.ArticleService;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BlogToolsTest {

    @Mock
    private ArticleService articleService;
    @Mock
    private RagRetrievalService retrievalService;
    @Mock
    private RagArticleAccessPolicy articleAccessPolicy;

    private RagEvidenceRegistry evidenceRegistry;
    private BlogTools tools;

    @BeforeEach
    void setUp() {
        evidenceRegistry = new RagEvidenceRegistry();
        tools = new BlogTools(articleService, retrievalService, articleAccessPolicy, evidenceRegistry);
    }

    @Test
    void detailShouldRejectArticleTheUserCannotView() {
        Article privateArticle = article(55L, 0, 10L);
        when(articleService.getById(55L)).thenReturn(privateArticle);
        when(articleAccessPolicy.canView(eq(privateArticle), any(RagAccessScope.class))).thenReturn(false);

        String result = tools.getArticleDetail(55L, new ToolContext(Map.of(
                "userId", 42L, "role", "USER", "question", "总结这篇")));

        assertThat(result).startsWith("无法确定").contains("无权");
        verifyNoInteractions(retrievalService);
    }

    @Test
    void detailShouldRetrieveOnlyRelevantChunksAndUseGlobalEvidenceNumbers() {
        Article publicArticle = article(55L, 1, 10L);
        when(articleService.getById(55L)).thenReturn(publicArticle);
        when(articleAccessPolicy.canView(eq(publicArticle), any(RagAccessScope.class))).thenReturn(true);

        RetrievedChunk first = chunk(11L, "主检索片段", "主检索片段正文");
        String key = evidenceRegistry.open(List.of(first));
        RetrievedChunk detail = chunk(22L, "文章标题", "文章里与问题最相关的原文片段");
        when(retrievalService.retrieveForArticle(eq("总结这篇"), eq(55L), any(RagAccessScope.class)))
                .thenReturn(List.of(detail));

        String result = tools.getArticleDetail(55L, new ToolContext(Map.of(
                "userId", 42L, "role", "USER", "question", "总结这篇", "ragEvidenceKey", key)));

        assertThat(result).contains("文章标题", "[2] 《文章标题》 / 第一章", "文章里与问题最相关的原文片段");
        ArgumentCaptor<RagAccessScope> scope = ArgumentCaptor.forClass(RagAccessScope.class);
        verify(retrievalService).retrieveForArticle(eq("总结这篇"), eq(55L), scope.capture());
        assertThat(scope.getValue()).isEqualTo(RagAccessScope.of(42L, "USER"));
        assertThat(evidenceRegistry.get(key).chunks()).containsExactly(first, detail);
        evidenceRegistry.close(key);
        assertThat(evidenceRegistry.get(key)).isNull();
    }

    private Article article(Long id, int status, Long authorId) {
        Article article = new Article();
        article.setId(id);
        article.setTitle("文章标题");
        article.setCategory("技术");
        article.setTags("RAG,Java");
        article.setViewCount(12L);
        article.setContent("这里故意放一段整篇正文；工具不应再整段返回它。");
        article.setStatus(status);
        article.setAuthorId(authorId);
        return article;
    }

    private RetrievedChunk chunk(Long chunkId, String title, String text) {
        return new RetrievedChunk(chunkId, 55L, title, "第一章", text, text, 0.9, "/article/55");
    }
}
