package spring.ai.example.spring_ai_demo.rag.retrieval;

import org.junit.jupiter.api.Test;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;
import spring.ai.example.spring_ai_demo.rag.retrieval.RagBm25Ranker.LexicalHit;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RagBm25RankerTest {

    private final RagBm25Tokenizer tokenizer = new RagBm25Tokenizer();
    private final RagBm25Ranker ranker = new RagBm25Ranker();

    @Test
    void tokenizerShouldSplitChineseBigramsAndEnglishWords() {
        assertThat(tokenizer.tokenize("Spring AI 博客")).containsExactly("spring", "ai", "博客");
        assertThat(tokenizer.tokenize("韩立，突破筑基！")).containsExactly("韩立", "突破", "破筑", "筑基");
        assertThat(tokenizer.tokenize("ＡＩ 2 个")).containsExactly("ai", "个");
        assertThat(tokenizer.tokenize("   ")).isEmpty();
    }

    @Test
    void shouldRankRelevantChunksByBm25AndRespectLimit() {
        RagChunkSearchRow relevant = row(1, "修仙", "韩立突破筑基");
        RagChunkSearchRow weaker = row(2, "修仙", "韩立结丹");
        RagChunkSearchRow unrelated = row(3, "其他", "完全无关");

        List<LexicalHit> hits = ranker.rank("韩立 突破", List.of(relevant, weaker, unrelated), 10);

        assertThat(hits).extracting(hit -> hit.row().chunkId()).containsExactly(1L, 2L);
        assertThat(hits.get(0).score()).isGreaterThan(hits.get(1).score());
        assertThat(hits).allMatch(hit -> hit.score() > 0.0);
        assertThat(ranker.rank("韩立 突破", List.of(relevant, weaker, unrelated), 1))
                .extracting(hit -> hit.row().chunkId()).containsExactly(1L);
    }

    @Test
    void blankOrNoMatchingTermShouldReturnEmpty() {
        assertThat(ranker.rank(" ", List.of(row(1, "", "anything")), 10)).isEmpty();
        assertThat(ranker.rank("不存在", List.of(row(1, "", "anything")), 10)).isEmpty();
        assertThat(ranker.rank("anything", List.of(), 10)).isEmpty();
    }

    private RagChunkSearchRow row(long chunkId, String title, String text) {
        return new RagChunkSearchRow(chunkId, chunkId, "BLOG_ARTICLE", chunkId, title, "", text,
                null, 0.0);
    }
}
