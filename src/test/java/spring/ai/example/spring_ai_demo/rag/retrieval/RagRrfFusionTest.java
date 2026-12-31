package spring.ai.example.spring_ai_demo.rag.retrieval;

import org.junit.jupiter.api.Test;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class RagRrfFusionTest {

    @Test
    void shouldFuseByRankInBothChannels() {
        RagChunkSearchRow one = row(1);
        RagChunkSearchRow two = row(2);
        RagChunkSearchRow three = row(3);

        List<RagRrfFusion.FusedCandidate> fused = RagRrfFusion.fuse(
                List.of(new RagRrfFusion.VectorHit(one, 0.9), new RagRrfFusion.VectorHit(two, 0.8)),
                List.of(new RagBm25Ranker.LexicalHit(two, 5.0), new RagBm25Ranker.LexicalHit(three, 4.0)),
                60, 1.0, 1.0);

        assertThat(fused).extracting(item -> item.row().chunkId()).containsExactly(2L, 1L, 3L);
        RagRrfFusion.FusedCandidate top = fused.get(0);
        assertThat(top.rrfScore()).isCloseTo(1.0 / 62.0 + 1.0 / 61.0, within(0.000001));
        assertThat(top.vectorRank()).isEqualTo(2);
        assertThat(top.lexicalRank()).isEqualTo(1);
        assertThat(top.vectorScore()).isCloseTo(0.8, within(0.000001));
        assertThat(top.lexicalScore()).isCloseTo(5.0, within(0.000001));
        RagRrfFusion.FusedCandidate vectorOnly = fused.get(1);
        assertThat(vectorOnly.rrfScore()).isCloseTo(1.0 / 61.0, within(0.000001));
        assertThat(vectorOnly.lexicalScore()).isNull();
        RagRrfFusion.FusedCandidate lexicalOnly = fused.get(2);
        assertThat(lexicalOnly.rrfScore()).isCloseTo(1.0 / 62.0, within(0.000001));
        assertThat(lexicalOnly.vectorScore()).isNull();
    }

    @Test
    void zeroWeightChannelShouldBeIgnored() {
        RagChunkSearchRow one = row(1);
        RagChunkSearchRow two = row(2);

        List<RagRrfFusion.FusedCandidate> fused = RagRrfFusion.fuse(
                List.of(new RagRrfFusion.VectorHit(one, 0.9)),
                List.of(new RagBm25Ranker.LexicalHit(two, 5.0)),
                60, 0.0, 1.0);

        assertThat(fused).extracting(item -> item.row().chunkId()).containsExactly(2L);
        assertThat(fused.get(0).rrfScore()).isCloseTo(1.0 / 61.0, within(0.000001));
    }

    @Test
    void emptyChannelsShouldReturnEmpty() {
        assertThat(RagRrfFusion.fuse(List.of(), List.of(), 60, 1.0, 1.0)).isEmpty();
    }

    private RagChunkSearchRow row(long chunkId) {
        return new RagChunkSearchRow(chunkId, chunkId, "BLOG_ARTICLE", chunkId, "标题", "", "正文",
                null, 0.0);
    }
}
