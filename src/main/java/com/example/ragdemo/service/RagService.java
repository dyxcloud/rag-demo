package com.example.ragdemo.service;

import com.example.ragdemo.api.dto.AskResponse;
import com.example.ragdemo.api.dto.Citation;
import com.example.ragdemo.config.RagProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 问答（在线阶段）：检索 → 拼上下文 → 调模型 → 带出处返回。
 *
 * <p>这里刻意手写检索与提示词拼装，而不是用 RetrievalAugmentationAdvisor 一把梭，
 * 因为新手最需要看清 RAG 每一步到底发生了什么。等看懂后再换 Advisor 只需几行。</p>
 */
@Service
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    private static final String USER_TEMPLATE = """
            【参考资料】
            %s

            【用户问题】
            %s
            """;

    private final SimpleVectorStore vectorStore;
    private final ChatClient chatClient;
    private final RagProperties props;

    public RagService(SimpleVectorStore vectorStore, ChatClient chatClient, RagProperties props) {
        this.vectorStore = vectorStore;
        this.chatClient = chatClient;
        this.props = props;
    }

    public AskResponse ask(String question) {
        // 1) 检索：把问题也转成向量，在向量库里找最相近的片段
        List<Document> docs = vectorStore.similaritySearch(SearchRequest.builder()
                .query(question)
                .topK(props.topK())
                .similarityThreshold(props.similarityThreshold())
                .build());

        if (docs.isEmpty()) {
            // 2) 没检索到就直接拒答，不浪费一次模型调用，也避免模型瞎编
            log.debug("问题 [{}] 未检索到任何片段，直接拒答", question);
            return new AskResponse("资料中未找到相关信息。", List.of(), 0);
        }

        log.debug("问题 [{}] 命中 {} 个片段：{}", question, docs.size(),
                docs.stream().map(d -> d.getMetadata().get("source") + "#" + d.getMetadata().get("chunk_index")).toList());

        // 3) 拼上下文：给每段编号，方便模型用 [1] [2] 引用
        StringBuilder ctx = new StringBuilder();
        for (int i = 0; i < docs.size(); i++) {
            Document d = docs.get(i);
            ctx.append('[').append(i + 1).append("] 来源：")
                    .append(d.getMetadata().get("source"))
                    .append('\n').append(d.getText()).append("\n\n");
        }

        // 4) 生成：system 约束行为，user 带资料和问题
        String answer = chatClient.prompt()
                .system(props.systemPrompt())
                .user(USER_TEMPLATE.formatted(ctx, question))
                .call()
                .content();

        // 5) 把命中的片段一并返回，前端可以展开看“模型到底看了什么”
        List<Citation> citations = new ArrayList<>();
        for (int i = 0; i < docs.size(); i++) {
            Document d = docs.get(i);
            citations.add(new Citation(
                    i + 1,
                    String.valueOf(d.getMetadata().get("source")),
                    d.getMetadata().get("chunk_index") == null ? -1 : ((Number) d.getMetadata().get("chunk_index")).intValue(),
                    d.getScore() == null ? 0.0 : d.getScore(),
                    d.getText()));
        }
        return new AskResponse(answer, citations, citations.size());
    }
}
