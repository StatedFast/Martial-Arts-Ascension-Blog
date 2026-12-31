package spring.ai.example.spring_ai_demo.rag.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RagCitationGuardTest {

    @Test
    void validCitationShouldPassThrough() {
        String answer = "虚拟线程是 Java 21 的特性 [1]。";

        assertThat(RagCitationGuard.enforce(answer, 2)).isEqualTo(answer);
    }

    @Test
    void citationWithoutEvidenceShouldBeRejected() {
        assertThat(RagCitationGuard.enforce("这是编造的事实 [1]。", 0))
                .isEqualTo("无法确定：当前没有检索到足够的可引用资料。");
    }

    @Test
    void outOfRangeCitationShouldBeRejected() {
        assertThat(RagCitationGuard.enforce("结论 [3]。", 2))
                .isEqualTo("无法确定：当前回答引用了不存在的资料编号，已拒绝展示。");
    }

    @Test
    void evidenceRequiresCitationUnlessAnswerExplicitlySaysUncertain() {
        assertThat(RagCitationGuard.enforce("这是一个没有引用的结论。", 1))
                .startsWith("无法确定").contains("没有提供资料编号引用");
        assertThat(RagCitationGuard.enforce("无法确定：现有片段不足。", 1))
                .isEqualTo("无法确定：现有片段不足。");
    }

    @Test
    void blankAnswerShouldBeReplaced() {
        assertThat(RagCitationGuard.enforce("  ", 1))
                .isEqualTo("无法确定：当前没有生成有效回答，请稍后重试。");
    }
}
