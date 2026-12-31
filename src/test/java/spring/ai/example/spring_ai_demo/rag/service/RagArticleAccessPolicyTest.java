package spring.ai.example.spring_ai_demo.rag.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import spring.ai.example.spring_ai_demo.entity.Article;
import spring.ai.example.spring_ai_demo.mapper.ArticleMapper;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RagArticleAccessPolicyTest {

    @Mock
    private ArticleMapper articleMapper;

    private RagArticleAccessPolicy policy;

    @BeforeEach
    void setUp() {
        policy = new RagArticleAccessPolicy(articleMapper);
    }

    @Test
    void publicArticleIsVisibleToAnonymousAndLoggedInUsers() {
        Article article = article(1L, 1, 10L);

        assertThat(policy.canView(article, RagAccessScope.anonymous())).isTrue();
        assertThat(policy.canView(article, RagAccessScope.of(99L, "USER"))).isTrue();
    }

    @Test
    void draftIsOnlyVisibleToAuthorAndAdmin() {
        Article draft = article(2L, 0, 10L);

        assertThat(policy.canView(draft, RagAccessScope.anonymous())).isFalse();
        assertThat(policy.canView(draft, RagAccessScope.of(99L, "USER"))).isFalse();
        assertThat(policy.canView(draft, RagAccessScope.of(10L, "USER"))).isTrue();
        assertThat(policy.canView(draft, RagAccessScope.of(99L, "admin"))).isTrue();
    }

    @Test
    void missingArticleIsNeverVisible() {
        assertThat(policy.canView((Article) null, RagAccessScope.of(99L, "ADMIN"))).isFalse();
    }

    @Test
    void batchVisibilityShouldDropDraftsOwnedByOthers() {
        when(articleMapper.selectBatchIds(anyCollection())).thenReturn(List.of(
                article(1L, 1, 10L),
                article(2L, 0, 10L),
                article(3L, 0, 99L)));

        assertThat(policy.visibleArticleIds(List.of(1L, 2L, 3L), RagAccessScope.of(99L, "USER")))
                .containsExactlyInAnyOrder(1L, 3L);
    }

    @Test
    void emptyIdsShouldNotQueryDatabase() {
        assertThat(policy.visibleArticleIds(List.of(), RagAccessScope.anonymous())).isEmpty();
        verifyNoInteractions(articleMapper);
    }

    private Article article(Long id, int status, Long authorId) {
        Article article = new Article();
        article.setId(id);
        article.setStatus(status);
        article.setAuthorId(authorId);
        return article;
    }
}
