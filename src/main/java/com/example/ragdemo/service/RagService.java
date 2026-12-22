package com.example.ragdemo.service;

import com.example.ragdemo.api.dto.AskResponse;
import com.example.ragdemo.api.dto.Citation;
import com.example.ragdemo.api.dto.RagStreamEvent;
import com.example.ragdemo.config.RagProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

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

    /**
     * 流式问答：事件序列为 citations → delta* → done；空召回发出 refusal，其余异常发出 failed。
     *
     * <p>Advisor 的检索与增强在订阅时执行，所以用 Flux.defer 保证每次订阅都重新跑一遍链路。
     * 命中片段从每个 ChatClientResponse 的 context 里取（ChatModelStreamAdvisor 会把
     * before() 写进请求的 context 原样带回来），第一个 chunk 到达时先发 citations。</p>
     */
    public Flux<RagStreamEvent> streamAsk(String question) {
        return Flux.defer(() -> {
            StringBuilder answer = new StringBuilder();
            AtomicBoolean firstChunk = new AtomicBoolean(true);

            Flux<ChatClientResponse> responses = chatClient.prompt()
                    .system(props.systemPrompt())
                    .user(question)
                    .stream()
                    .chatClientResponse();

            return responses
                    .concatMap(response -> {
                        List<RagStreamEvent> events = new ArrayList<>(2);
                        if (firstChunk.compareAndSet(true, false)) {
                            List<Document> docs = retrievedDocuments(response);
                            if (docs.isEmpty()) {
                                // 正常情况下 fail-fast QueryAugmenter 已经拦住，这里兜底保证事件契约
                                throw new EmptyRetrievalException();
                            }
                            List<Citation> citations = buildCitations(docs);
                            events.add(new RagStreamEvent.Citations(citations, citations.size()));
                        }
                        String content = textOf(response.chatResponse());
                        if (content != null && !content.isEmpty()) {
                            answer.append(content);
                            events.add(new RagStreamEvent.Delta(content));
                        }
                        return Flux.fromIterable(events);
                    })
                    .concatWith(Flux.defer(() -> {
                        if (answer.isEmpty()) {
                            return Flux.just(new RagStreamEvent.Failed("模型未返回任何内容"));
                        }
                        return Flux.just(new RagStreamEvent.Done(answer.toString()));
                    }))
                    .timeout(props.streamTimeout())
                    .onErrorResume(ex -> {
                        if (hasCause(ex, EmptyRetrievalException.class)) {
                            // BaseAdvisor.adviseStream 会把检索阶段的异常包成 IllegalStateException，沿 cause 链识别
                            log.debug("问题 [{}] 未检索到任何片段，直接拒答", question);
                            return Flux.just(new RagStreamEvent.Refusal(NO_RESULT_ANSWER));
                        }
                        log.error("流式问答失败，问题 [{}]，原因：{}", question, errorDetail(ex), ex);
                        return Flux.just(new RagStreamEvent.Failed(friendlyError(ex)));
                    })
                    .doOnCancel(() -> log.info("客户端断开，取消流式问答：问题 [{}]", question));
        });
    }

    @SuppressWarnings("unchecked")
    private static List<Document> retrievedDocuments(ChatClientResponse response) {
        Object documents = response.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT);
        // 语法说明：instanceof 模式匹配（JDK 16）。判断类型成立时直接把值绑定到变量 list，
        // 省掉先强转再赋值的写法：if (documents instanceof List) { List<?> list = (List<?>) documents; ... }
        if (documents instanceof List<?> list) {
            return (List<Document>) list;
        }
        return List.of();
    }

    private static String answerOf(ChatClientResponse response) {
        return textOf(response.chatResponse());
    }

    private static String textOf(ChatResponse chatResponse) {
        if (chatResponse == null || chatResponse.getResult() == null) {
            return null;
        }
        return chatResponse.getResult().getOutput().getText();
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    /** 把 WebClient 400/401 等响应体带出来，否则只看到一句 400 Bad Request 没法排查 */
    private static String errorDetail(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            // instanceof 模式匹配（JDK 16）：命中时直接得到变量 w，无需再强转
            if (t instanceof WebClientResponseException w) {
                return w.getStatusCode() + " " + w.getResponseBodyAsString();
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return error.getMessage();
    }

    private static String friendlyError(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof TimeoutException) {
                return "生成回答超时，请稍后重试";
            }
            String msg = t.getMessage();
            if (msg != null && (msg.contains("api-key") || msg.contains("401") || msg.contains("InvalidApiKey"))) {
                return "调用模型失败，请检查 DASHSCOPE_API_KEY 是否正确配置";
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return "生成回答失败，请稍后重试";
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
                    // 语法说明：三元表达式里的 instanceof 模式变量（JDK 16）：
                    // 条件为 true 时 number 已绑定为 Number，可继续调用 intValue()；否则走 -1
                    chunkIndex instanceof Number number ? number.intValue() : -1,
                    d.getScore() == null ? 0.0 : d.getScore(),
                    d.getText()));
        }
        return citations;
    }
}
