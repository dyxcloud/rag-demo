package com.example.ragdemo.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.example.ragdemo.api.dto.AskResponse;
import com.example.ragdemo.api.dto.Citation;
import com.example.ragdemo.api.dto.RagStreamEvent;
import com.example.ragdemo.config.RagConfig;
import com.example.ragdemo.config.RagProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RagServiceTest {

    private static final RagProperties PROPS = new RagProperties(
            "pgvector", 4, 0.45, 400, 50, "structured", "classpath:docs/*.md", "./data/vector-store.json",
            "./data/index-manifest.json", "只依据参考资料回答。", Duration.ofSeconds(5), Duration.ZERO, 0,
            new RagProperties.Rerank(false, "qwen3.7-text-rerank", "https://rerank.test", 20, Duration.ofSeconds(5)));

    private VectorStore vectorStore;
    private ChatModel chatModel;
    private RagService ragService;

    @BeforeEach
    void setUp() {
        vectorStore = mock(VectorStore.class);
        chatModel = mock(ChatModel.class);
        // Mockito mock 的 getOptions() 默认返回 null，DefaultChatClient 会 NPE
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());

        configureService(Optional.empty());
    }

    private void configureService(Optional<DashScopeReranker> reranker) {
        RetrievalAugmentationAdvisor advisor = new RagConfig()
                .retrievalAugmentationAdvisor(vectorStore, PROPS, reranker);
        ChatClient chatClient = ChatClient.builder(chatModel)
                .defaultAdvisors(advisor)
                .build();
        ragService = new RagService(chatClient, PROPS);
    }

    @Test
    void askUsesRerankedDocumentsForCitations() {
        MockRestServiceServer server = configureReranking();
        server.expect(requestTo(PROPS.rerank().baseUrl() + "/api/v1/services/rerank/text-rerank/text-rerank"))
                .andExpect(jsonPath("$.model").value("qwen3.7-text-rerank"))
                .andExpect(jsonPath("$.input.query").value("年假有几天？"))
                .andExpect(jsonPath("$.input.documents[5]").value("候选 5"))
                .andExpect(jsonPath("$.parameters.top_n").value(4))
                // 三个双引号是 JDK 15 文本块，用来保留 JSON 的换行。
                .andRespond(withSuccess("""
                        {"output":{"results":[{"index":5,"relevance_score":0.9},{"index":1,"relevance_score":0.8},
                        {"index":3,"relevance_score":0.7},{"index":0,"relevance_score":0.6}]},"usage":{"total_tokens":42}}
                        """, MediaType.APPLICATION_JSON));
        stubCandidates();

        AskResponse response = ragService.ask("年假有几天？");

        assertThat(response.citations()).extracting(Citation::chunkIndex).containsExactly(5, 1, 3, 0);
        assertThat(response.citations().getFirst().score()).isEqualTo(0.85);
        verify(chatModel).call(argThat((Prompt prompt) -> {
            String userMessage = prompt.getUserMessage().getText();
            assertThat(userMessage).containsSubsequence("候选 5", "候选 1", "候选 3", "候选 0")
                    .doesNotContain("候选 2", "候选 4");
            return true;
        }));
        verify(vectorStore).similaritySearch(argThat((SearchRequest request) ->
                request.getTopK() == 20 && request.getSimilarityThreshold() == 0.45));
        server.verify();
    }

    @Test
    void askFallsBackToVectorOrderWhenRerankFails() {
        MockRestServiceServer server = configureReranking();
        server.expect(requestTo(PROPS.rerank().baseUrl() + "/api/v1/services/rerank/text-rerank/text-rerank"))
                .andRespond(withServiceUnavailable());
        stubCandidates();

        assertThat(ragService.ask("年假有几天？").citations())
                .extracting(Citation::chunkIndex).containsExactly(0, 1, 2, 3);
        server.verify();
    }

    @Test
    void emptyRetrievalSkipsRerankingAndChat() {
        MockRestServiceServer server = configureReranking();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        assertThat(ragService.ask("年假有几天？").citations()).isEmpty();
        verify(chatModel, never()).call(any(Prompt.class));
        server.verify();
    }

    private MockRestServiceServer configureReranking() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        DashScopeApi api = DashScopeApi.builder().restClientBuilder(builder)
                .baseUrl(PROPS.rerank().baseUrl()).apiKey("test-key").build();
        configureService(Optional.of(new DashScopeReranker(api, PROPS.rerank().model())));
        return server;
    }

    private void stubCandidates() {
        List<Document> candidates = IntStream.range(0, 6)
                .mapToObj(index -> Document.builder().text("候选 " + index)
                        .metadata(Map.of("source", "handbook.md", "chunk_index", index))
                        .score((90 - index) / 100.0).build())
                .toList();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(candidates);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("参考资料 [1]")))));
    }

    @Test
    void askReturnsAnswerWithCitationsFromRetrievedDocuments() {
        Document first = Document.builder()
                .text("正式员工每年享有 5 天年假。")
                .metadata(Map.of("source", "employee-handbook.md", "chunk_index", 0))
                .score(0.92)
                .build();
        Document second = Document.builder()
                .text("年假需提前三天在系统申请。")
                .metadata(Map.of("source", "employee-handbook.md", "chunk_index", 1))
                .score(0.81)
                .build();
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(first, second));
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("每年 5 天年假 [1][2]")))));

        AskResponse response = ragService.ask("年假有几天");

        assertThat(response.answer()).isEqualTo("每年 5 天年假 [1][2]");
        assertThat(response.hitCount()).isEqualTo(2);
        assertThat(response.citations()).hasSize(2);

        Citation c1 = response.citations().get(0);
        assertThat(c1.index()).isEqualTo(1);
        assertThat(c1.source()).isEqualTo("employee-handbook.md");
        assertThat(c1.chunkIndex()).isEqualTo(0);
        assertThat(c1.score()).isEqualTo(0.92);
        assertThat(c1.text()).isEqualTo("正式员工每年享有 5 天年假。");

        Citation c2 = response.citations().get(1);
        assertThat(c2.index()).isEqualTo(2);
        assertThat(c2.chunkIndex()).isEqualTo(1);
        assertThat(c2.score()).isEqualTo(0.81);
    }

    @Test
    void askRefusesWithoutCallingModelWhenNothingRetrieved() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        AskResponse response = ragService.ask("火星基地的氧气配额是多少");

        assertThat(response.answer()).isEqualTo("资料中未找到相关信息。");
        assertThat(response.citations()).isEmpty();
        assertThat(response.hitCount()).isZero();
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void streamAskEmitsCitationsThenDeltasThenDone() {
        Document doc = Document.builder()
                .text("正式员工入职满 12 个月后享有带薪年假。")
                .metadata(Map.of("source", "employee-handbook.md", "chunk_index", 0))
                .score(0.9)
                .build();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chunk("入职满 12 个月"), chunk("后享有年假"), chunk(" [1]")));

        List<RagStreamEvent> events = ragService.streamAsk("年假有几天").collectList().block();

        assertThat(events).hasSize(5);
        assertThat(events.get(0)).isInstanceOf(RagStreamEvent.Citations.class);
        RagStreamEvent.Citations citations = (RagStreamEvent.Citations) events.get(0);
        assertThat(citations.hitCount()).isEqualTo(1);
        assertThat(citations.citations().getFirst().source()).isEqualTo("employee-handbook.md");

        assertThat(((RagStreamEvent.Delta) events.get(1)).content()).isEqualTo("入职满 12 个月");
        assertThat(((RagStreamEvent.Delta) events.get(2)).content()).isEqualTo("后享有年假");
        assertThat(((RagStreamEvent.Delta) events.get(3)).content()).isEqualTo(" [1]");
        assertThat(events.get(4)).isEqualTo(
                new RagStreamEvent.Done("入职满 12 个月后享有年假 [1]"));
    }

    @Test
    void streamAskRefusesWithoutCallingModelWhenNothingRetrieved() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        List<RagStreamEvent> events = ragService.streamAsk("火星基地的氧气配额是多少").collectList().block();

        assertThat(events).containsExactly(new RagStreamEvent.Refusal("资料中未找到相关信息。"));
        verify(chatModel, never()).stream(any(Prompt.class));
    }

    @Test
    void streamAskEmitsFailedWhenModelErrors() {
        Document doc = Document.builder()
                .text("正式员工入职满 12 个月后享有带薪年假。")
                .metadata(Map.of("source", "employee-handbook.md", "chunk_index", 0))
                .score(0.9)
                .build();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.error(new RuntimeException("boom")));

        List<RagStreamEvent> events = ragService.streamAsk("年假有几天").collectList().block();

        assertThat(events).containsExactly(new RagStreamEvent.Failed("生成回答失败，请稍后重试"));
    }

    private static ChatResponse chunk(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
