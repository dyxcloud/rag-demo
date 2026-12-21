package com.example.ragdemo.api.dto;

import java.util.List;

/**
 * 问答接口的返回体。
 *
 * @param answer    模型回答
 * @param citations 本次命中的资料片段（可据此核查模型是否在编）
 * @param hitCount  命中片段数
 */
public record AskResponse(String answer, List<Citation> citations, int hitCount) {
}
