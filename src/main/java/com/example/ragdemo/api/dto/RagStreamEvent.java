package com.example.ragdemo.api.dto;

import java.util.List;

/**
 * SSE 流式问答的事件体。SSE 的 event 名与实现类型一一对应：
 * citations → delta* → done / refusal / failed。
 *
 * <p>语法说明：{@code sealed interface}（JDK 17 密封接口）+ {@code permits} 用来限定
 * 只允许列出的几个实现类实现本接口，事件类型不会被随意扩展。</p>
 */
public sealed interface RagStreamEvent
        permits RagStreamEvent.Citations, RagStreamEvent.Delta, RagStreamEvent.Done,
                RagStreamEvent.Refusal, RagStreamEvent.Failed {

    String eventName();

    /**
     * 检索完成：本次命中的引用片段，先于任何 delta 发出。
     *
     * <p>语法说明：{@code record}（JDK 16 记录类）自动生成构造器、字段访问方法和
     * equals/hashCode/toString；这里用作只读的事件数据载体。</p>
     */
    record Citations(List<Citation> citations, int hitCount) implements RagStreamEvent {
        @Override
        public String eventName() {
            return "citations";
        }
    }

    /** 回答增量片段 */
    record Delta(String content) implements RagStreamEvent {
        @Override
        public String eventName() {
            return "delta";
        }
    }

    /** 流正常结束，携带拼接后的完整回答 */
    record Done(String answer) implements RagStreamEvent {
        @Override
        public String eventName() {
            return "done";
        }
    }

    /** 空召回拒答：未调用模型 */
    record Refusal(String answer) implements RagStreamEvent {
        @Override
        public String eventName() {
            return "refusal";
        }
    }

    /** 流处理失败（检索异常、模型调用失败、超时等） */
    record Failed(String error) implements RagStreamEvent {
        @Override
        public String eventName() {
            return "failed";
        }
    }
}
