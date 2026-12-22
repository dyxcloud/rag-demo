package com.example.ragdemo.service;

/**
 * 召回为空时由自定义 QueryAugmenter 抛出，在调用大模型之前中断链路。
 */
public class EmptyRetrievalException extends RuntimeException {

    public EmptyRetrievalException() {
        super("未检索到任何相关片段");
    }
}
