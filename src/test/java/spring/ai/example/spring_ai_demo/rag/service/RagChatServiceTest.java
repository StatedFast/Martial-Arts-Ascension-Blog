package spring.ai.example.spring_ai_demo.rag.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import reactor.core.publisher.Flux;
import spring.ai.example.spring_ai_demo.dto.AiChatDTO;
import spring.ai.example.spring_ai_demo.rag.config.RagQaLogProperties;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;
import spring.ai.example.spring_ai_demo.rag.model.RagChatResult;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RagChatServiceTest {

    @Mock
    private ChatClient chatClient;
    @Mock
    private RagRetrievalService retrievalService;
    @Mock
    private RagQaLogService qaLogService;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.CallResponseSpec callResponseSpec;
    @Mock
    private ChatClient.StreamResponseSpec streamResponseSpec;

    private RagChatService service;
    private RetrievedChunk chunk;

    @BeforeEach
    void setUp() {
        RagContextBuilder contextBuilder = new RagContextBuilder(new spring.ai.example.spring_ai_demo.rag.config.RagRetrievalProperties());
        RagEvidenceRegistry evidenceRegistry = new RagEvidenceRegistry();
        service = new RagChatService(chatClient, retrievalService, contextBuilder, qaLogService,
                new RagQaLogProperties(), evidenceRegistry);
        chunk = new RetrievedChunk(11L, 1L, "Spring Boot 4.0 新特性详解", "", "虚拟线程与高并发。",
                "虚拟线程与高并发。", 0.88, "/article/1");
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.toolContext(anyMap())).thenReturn(requestSpec);
        when(requestSpec.advisors(ArgumentMatchers.<Consumer<ChatClient.AdvisorSpec>>any())).thenReturn(requestSpec);
    }

    @Test
    void chatShouldRetrievePassContextToModelAndMapSourcesToSameOrder() {
        when(retrievalService.retrieve(org.mockito.ArgumentMatchers.eq("虚拟线程有什么新特性？"),
                any(RagAccessScope.class))).thenReturn(List.of(chunk));
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("虚拟线程是 Java 21 的特性 [1]。");
        AiChatDTO dto = new AiChatDTO();
        dto.setMessage("虚拟线程有什么新特性？");

        RagChatResult result = service.chat(42L, "USER", dto);

        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(systemPrompt.capture());
        assertThat(systemPrompt.getValue()).contains("Spring Boot 4.0 新特性详解", "虚拟线程与高并发。", "[1]",
                "证据编号");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> toolContext = ArgumentCaptor.forClass(Map.class);
        verify(requestSpec).toolContext(toolContext.capture());
        assertThat(toolContext.getValue()).containsEntry("userId", 42L);
        assertThat(toolContext.getValue()).containsEntry("role", "USER");
        assertThat(toolContext.getValue().get("ragEvidenceKey")).isNotNull();
        assertThat(result.reply()).isEqualTo("虚拟线程是 Java 21 的特性 [1]。");
        assertThat(result.conversationId()).isEqualTo("user-42");
        assertThat(result.sources()).singleElement().satisfies(source -> {
            assertThat(source.index()).isEqualTo(1);
            assertThat(source.articleId()).isEqualTo(1L);
            assertThat(source.title()).isEqualTo("Spring Boot 4.0 新特性详解");
            assertThat(source.score()).isEqualTo(0.88);
            assertThat(source.url()).isEqualTo("/article/1");
        });
    }

    @Test
    void explicitConversationIdShouldBeNamespacedByUser() {
        when(retrievalService.retrieve(anyString(), any(RagAccessScope.class))).thenReturn(List.of());
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("当前知识库没有相关资料。");
        AiChatDTO dto = new AiChatDTO();
        dto.setMessage("随便问问");
        dto.setConversationId("abc");

        RagChatResult result = service.chat(7L, dto);

        assertThat(result.conversationId()).isEqualTo("user-7-abc");
        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(systemPrompt.capture());
        assertThat(systemPrompt.getValue()).contains("当前没有从博客知识库检索到相关片段");
    }

    @Test
    void retrievalFailureShouldDegradeToNoContextInsteadOfThrowing() {
        when(retrievalService.retrieve(anyString(), any(RagAccessScope.class))).thenThrow(new IllegalStateException("db down"));
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("暂时无法查看知识库。");
        AiChatDTO dto = new AiChatDTO();
        dto.setMessage("Redis 缓存策略");

        RagChatResult result = service.chat(8L, dto);

        assertThat(result.reply()).isEqualTo("暂时无法查看知识库。");
        assertThat(result.sources()).isEmpty();
        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(systemPrompt.capture());
        assertThat(systemPrompt.getValue()).contains("当前没有从博客知识库检索到相关片段");
    }

    @Test
    void streamShouldReturnModelFluxAndUseSameContextPipeline() {
        when(retrievalService.retrieve(org.mockito.ArgumentMatchers.eq("问题"),
                any(RagAccessScope.class))).thenReturn(List.of(chunk));
        when(requestSpec.stream()).thenReturn(streamResponseSpec);
        when(streamResponseSpec.content()).thenReturn(Flux.just("第一段 [1]", "，第二段。"));
        AiChatDTO dto = new AiChatDTO();
        dto.setMessage("问题");

        List<String> parts = service.chatStream(9L, dto).collectList().block();

        assertThat(parts).containsExactly("第一段 [1]，第二段。");
        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(systemPrompt.capture());
        assertThat(systemPrompt.getValue()).contains("Spring Boot 4.0 新特性详解");
    }

    @Test
    void answerWithoutCitationShouldBeRejectedWhenEvidenceExists() {
        when(retrievalService.retrieve(anyString(), any(RagAccessScope.class))).thenReturn(List.of(chunk));
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("虚拟线程是 Java 21 的特性。");
        AiChatDTO dto = new AiChatDTO();
        dto.setMessage("虚拟线程有什么新特性？");

        RagChatResult result = service.chat(42L, null, dto);

        assertThat(result.reply()).startsWith("无法确定").contains("没有提供资料编号引用");
        assertThat(result.sources()).hasSize(1);
    }

    @Test
    void answerWithMissingCitationNumberShouldBeRejected() {
        when(retrievalService.retrieve(anyString(), any(RagAccessScope.class))).thenReturn(List.of(chunk));
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("虚拟线程是 Java 21 的特性 [7]。");
        AiChatDTO dto = new AiChatDTO();
        dto.setMessage("虚拟线程有什么新特性？");

        RagChatResult result = service.chat(42L, null, dto);

        assertThat(result.reply()).startsWith("无法确定").contains("不存在的资料编号");
    }

    @Test
    void noEvidenceAllowsExplicitUncertainAnswerWithoutCitation() {
        when(retrievalService.retrieve(anyString(), any(RagAccessScope.class))).thenReturn(List.of());
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("无法确定：知识库暂无相关资料。");
        AiChatDTO dto = new AiChatDTO();
        dto.setMessage("没有资料的问题");

        RagChatResult result = service.chat(42L, null, dto);

        assertThat(result.reply()).isEqualTo("无法确定：知识库暂无相关资料。");
        assertThat(result.sources()).isEmpty();
    }
}
