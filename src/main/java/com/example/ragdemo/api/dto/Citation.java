package com.example.ragdemo.api.dto;

/**
 * 一条引用出处。
 *
 * @param index      回答里的编号，对应 [1] [2]
 * @param source     文档文件名
 * @param chunkIndex 该片段在文档中的序号
 * @param score      相似度得分
 * @param text       片段原文
 */
public record Citation(int index, String source, int chunkIndex, double score, String text) {
}
