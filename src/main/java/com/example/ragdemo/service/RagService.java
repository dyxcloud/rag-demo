package com.example.ragdemo.service;

import com.example.ragdemo.api.dto.AskResponse;
import com.example.ragdemo.api.dto.Citation;
import com.example.ragdemo.config.RagProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 问答（在线阶段）：把问题交给装配了 RetrievalAugmentationAdvisor 的 ChatClient，
 * 再把本次命中的片段整理成引用一起返回。
 *
 * <p>检索与上下文拼装由 Advisor 自动完成；命中片段可以从 ChatClientResponse 的
 * context（键 {@link RetrievalAugmentationAdvisor#DOCUMENT_CONTEXT}）中取出，
 * 用于构造接口返回的 citations。</p>
 */
@Service
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    private static final String NO_RESULT_ANSWER = "资料中未找到相关信息。";

    private final ChatClient chatClient;
    private final RagProperties props;

    public RagService(ChatClient chatClient, RagProperties props) {
        this.chatClient = chatClient;
        this.props = props;
    }

    public AskResponse ask(String question) {
        ChatClientResponse response;
        try {
            // 检索 → 上下文增强 → 调用模型，全部由 ChatClient 上默认挂载的 Advisor 完成
            response = chatClient.prompt()
                    .system(props.systemPrompt())
                    .user(question)
                    .call()
                    .chatClientResponse();
        } catch (EmptyRetrievalException ex) {
            // 召回为空：Advisor 在调用模型之前抛异常，这里直接拒答
            log.debug("问题 [{}] 未检索到任何片段，直接拒答", question);
            return new AskResponse(NO_RESULT_ANSWER, List.of(), 0);
        }

        List<Document> docs = retrievedDocuments(response);
        if (docs.isEmpty()) {
            log.warn("问题 [{}] 的问答链路未带回命中文档，直接拒答", question);
            return new AskResponse(NO_RESULT_ANSWER, List.of(), 0);
        }

        log.debug("问题 [{}] 命中 {} 个片段：{}", question, docs.size(),
                docs.stream().map(d -> d.getMetadata().get("source") + "#" + d.getMetadata().get("chunk_index")).toList());

        String answer = answerOf(response);
        List<Citation> citations = buildCitations(docs);
        return new AskResponse(answer, citations, citations.size());
    }

    @SuppressWarnings("unchecked")
    private static List<Document> retrievedDocuments(ChatClientResponse response) {
        Object documents = response.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT);
        if (documents instanceof List<?> list) {
            return (List<Document>) list;
        }
        return List.of();
    }

    private static String answerOf(ChatClientResponse response) {
        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse == null || chatResponse.getResult() == null) {
            return null;
        }
        return chatResponse.getResult().getOutput().getText();
    }

    /**
     * 把命中的片段整理成接口引用；顺序与 Advisor 拼进 {context} 的 [1] [2] 编号一致。
     */
    private static List<Citation> buildCitations(List<Document> docs) {
        List<Citation> citations = new ArrayList<>(docs.size());
        for (int i = 0; i < docs.size(); i++) {
            Document d = docs.get(i);
            Object chunkIndex = d.getMetadata().get("chunk_index");
            citations.add(new Citation(
                    i + 1,
                    String.valueOf(d.getMetadata().get("source")),
                    chunkIndex instanceof Number number ? number.intValue() : -1,
                    d.getScore() == null ? 0.0 : d.getScore(),
                    d.getText()));
        }
        return citations;
    }
}
