package com.example.ragdemo.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.spec.DashScopeApiSpec.RerankRequest;
import com.alibaba.cloud.ai.dashscope.spec.DashScopeApiSpec.RerankRequestInput;
import com.alibaba.cloud.ai.dashscope.spec.DashScopeApiSpec.RerankRequestParameter;
import com.alibaba.cloud.ai.dashscope.spec.DashScopeApiSpec.RerankResponse;
import com.alibaba.cloud.ai.dashscope.spec.DashScopeApiSpec.RerankResponseOutputResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** 用百炼对向量召回结果重排，返回原始 Document，保留来源元数据和向量相似度。 */
public class DashScopeReranker {

    private static final Logger log = LoggerFactory.getLogger(DashScopeReranker.class);

    private final DashScopeApi api;
    private final String model;

    public DashScopeReranker(DashScopeApi api, String model) {
        this.api = api;
        this.model = model;
    }

    public List<Document> rerank(String query, List<Document> candidates, int topK) {
        // 没有候选时由 Advisor 拒答，只有一个候选时顺序不会变化，两种情况都不用调用百炼。
        if (candidates.size() <= 1) {
            return candidates;
        }

        int topN = Math.min(topK, candidates.size());
        RerankRequest request = new RerankRequest(model,
                new RerankRequestInput(query, candidates.stream().map(Document::getText).toList()),
                new RerankRequestParameter(topN, null));
        long started = System.nanoTime();
        RerankResponse response;
        try {
            response = api.rerankEntity(request).getBody();
        } catch (RuntimeException e) {
            log.warn("重排调用失败：model={}，候选={}，耗时={}ms，异常={}，使用向量排序前 {} 个片段",
                    model, candidates.size(), elapsedMillis(started), e.getClass().getSimpleName(), topN);
            return candidates.subList(0, topN);
        }

        List<Document> ranked = new ArrayList<>(topN);
        List<RerankResponseOutputResult> results = response == null || response.output() == null
                ? List.of() : response.output().results();
        if (results != null && results.size() == topN) {
            Set<Integer> seen = new HashSet<>();
            for (RerankResponseOutputResult result : results) {
                Integer index = result == null ? null : result.index();
                if (index == null || index < 0 || index >= candidates.size() || !seen.add(index)) {
                    break;
                }
                ranked.add(candidates.get(index));
            }
        }
        if (ranked.size() != topN) {
            log.warn("重排结果无效：model={}，候选={}，耗时={}ms，使用向量排序前 {} 个片段",
                    model, candidates.size(), elapsedMillis(started), topN);
            return candidates.subList(0, topN);
        }

        Integer totalTokens = response.usage() == null ? null : response.usage().totalTokens();
        log.info("重排完成：model={}，候选={}，返回={}，耗时={}ms，totalTokens={}，requestId={}",
                model, candidates.size(), ranked.size(), elapsedMillis(started), totalTokens, response.requestId());
        log.debug("重排结果（候选下标与重排分数）：{}", results.stream()
                .map(result -> result.index() + "=" + result.relevanceScore()).toList());
        return ranked;
    }

    private static long elapsedMillis(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }
}
