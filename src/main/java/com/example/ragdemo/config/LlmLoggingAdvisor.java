package com.example.ragdemo.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * LLM 调用报文日志（M3 调试用）：
 * 记录真正发给大模型的完整输入（system + 经 RAG Advisor 增强后的 user，含检索上下文）
 * 以及模型的最终输出文本；同步 / 流式两种链路都覆盖。
 *
 * <p>顺序说明：RetrievalAugmentationAdvisor 的 order 默认是 0，本类设为 100，
 * 让它在 RAG 检索与上下文拼装之后执行，日志里看到的才是真正发给模型的报文。</p>
 */
@Component
public class LlmLoggingAdvisor implements CallAdvisor, StreamAdvisor {

    private static final Logger log = LoggerFactory.getLogger(LlmLoggingAdvisor.class);

    /** 在 RetrievalAugmentationAdvisor(0) 之后执行 */
    private static final int ORDER = 100;

    @Override
    public String getName() {
        return "LlmLoggingAdvisor";
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest chatClientRequest, CallAdvisorChain callAdvisorChain) {
        logInput(chatClientRequest, "同步");
        ChatClientResponse response = callAdvisorChain.nextCall(chatClientRequest);
        log.info("LLM 调用输出（同步最终结果）：\n{}", textOf(response));
        return response;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest chatClientRequest,
                                                 StreamAdvisorChain streamAdvisorChain) {
        logInput(chatClientRequest, "流式");
        StringBuilder answer = new StringBuilder();
        return streamAdvisorChain.nextStream(chatClientRequest)
                // 每个 chunk 只是增量，这里顺手累计，流结束时打印完整最终结果
                .doOnNext(response -> {
                    String content = textOf(response);
                    if (content != null && !content.isEmpty()) {
                        answer.append(content);
                    }
                })
                .doOnComplete(() -> log.info("LLM 调用输出（流式最终结果）：\n{}", answer))
                .doOnError(ex -> log.warn("LLM 流式调用异常：{}", ex.getMessage()));
    }

    private void logInput(ChatClientRequest request, String mode) {
        StringBuilder sb = new StringBuilder();
        for (Message message : request.prompt().getInstructions()) {
            sb.append('[').append(message.getMessageType().getValue()).append("]\n")
                    .append(message.getText() == null ? "" : message.getText())
                    .append("\n");
        }
        log.info("LLM 调用输入报文（{}）：\n{}", mode, sb);
    }

    private static String textOf(ChatClientResponse response) {
        if (response == null || response.chatResponse() == null) {
            return "";
        }
        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse.getResult() == null || chatResponse.getResult().getOutput() == null) {
            return "";
        }
        String text = chatResponse.getResult().getOutput().getText();
        return text == null ? "" : text;
    }
}
