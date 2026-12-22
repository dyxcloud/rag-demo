package com.example.ragdemo.api.dto;

/**
 * 一条引用出处。
 *
 * @param index      回答里的编号，对应 [1] [2]
 * @param source     文档文件名
 * @param chunkIndex 该片段在文档中的序号
 * @param score      相似度得分
 * @param text       片段原文
 *
 * <p>语法说明：{@code record}（JDK 16）自动生成全参构造器、同名字段访问方法
 * 与 {@code equals/hashCode/toString}，用来声明只读的接口返回对象。</p>
 */
public record Citation(int index, String source, int chunkIndex, double score, String text) {
}
