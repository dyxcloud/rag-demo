package com.example.ragdemo.service;

import com.example.ragdemo.api.dto.AskResponse;
import com.example.ragdemo.api.dto.Citation;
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
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagServiceTest {

    private static final RagProperties PROPS = new RagProperties(
            4, 0.45, 400, 50, "classpath:docs/*.md", "./data/vector-store.json", "只依据参考资料回答。");

    private VectorStore vectorStore;
    private ChatModel chatModel;
    private RagService ragService;

    @BeforeEach
    void setUp() {
        vectorStore = mock(VectorStore.class);
        chatModel = mock(ChatModel.class);
        // Mockito mock 的 getOptions() 默认返回 null，DefaultChatClient 会 NPE
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());

        RetrievalAugmentationAdvisor advisor = new RagConfig()
                .retrievalAugmentationAdvisor(vectorStore, PROPS);
        ChatClient chatClient = ChatClient.builder(chatModel)
                .defaultAdvisors(advisor)
                .build();
        ragService = new RagService(chatClient, PROPS);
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
}
