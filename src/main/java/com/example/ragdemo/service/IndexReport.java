package com.example.ragdemo.service;

/**
 * 增量索引（POST /api/index/incremental）的结果统计。
 *
 * <p>语法说明：{@code record} 是 JDK 16 引入的记录类，这里声明不可变的结果对象，
 * Spring 序列化成 JSON 时字段名就是括号里的名字（addedFiles / updatedFiles / ...）。</p>
 *
 * @param addedFiles      新增入库的文件数
 * @param updatedFiles    内容变化后重建切片的文件数
 * @param deletedFiles    已从 docs 移除、对应切片被删掉的来源数
 * @param unchangedFiles  内容未变、被跳过的文件数（不会调用 Embedding）
 * @param duplicateFiles  内容与其它已入库文件完全相同、被去重跳过的文件数
 * @param failedFiles     解析或向量化失败的文件数（不影响其它文件，下次增量会重试）
 * @param writtenChunks   本次实际写入（重新 embedding）的切片数
 */
public record IndexReport(
        int addedFiles,
        int updatedFiles,
        int deletedFiles,
        int unchangedFiles,
        int duplicateFiles,
        int failedFiles,
        int writtenChunks) {
}
