package com.example.ragdemo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * RAG Demo 启动类。
 *
 * <p>第一阶段（当前）目标：把"文档 -> 切块 -> 向量化 -> 检索 -> 拼 Prompt -> 问模型"这条链路
 * 完整跑通，并且每一步都看得见、能单独测。基础设施刻意保持最简（内存向量库、本地文件目录），
 * 后面再逐步替换成生产组件。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class RagDemoApplication {

    public static void main(String[] args) {
        SpringApplication.run(RagDemoApplication.class, args);
    }
}
