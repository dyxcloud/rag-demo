package com.example.ragdemo.api;

import com.example.ragdemo.api.dto.AskResponse;
import com.example.ragdemo.api.dto.RagStreamEvent;
import com.example.ragdemo.config.RagProperties;
import com.example.ragdemo.service.IndexReport;
import com.example.ragdemo.service.IngestService;
import com.example.ragdemo.service.RagService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class RagController {

    private final IngestService ingestService;
    private final RagService ragService;
    private final RagProperties props;
    private final Environment environment;

    public RagController(IngestService ingestService, RagService ragService,
                         RagProperties props, Environment environment) {
        this.ingestService = ingestService;
        this.ragService = ragService;
        this.props = props;
        this.environment = environment;
    }

    /** 建库/重建索引（全量重建，会清空后重灌 + 重写 manifest）：curl -X POST http://localhost:8080/api/index */
    @PostMapping("/index")
    public Map<String, Object> index() throws IOException {
        int chunks = ingestService.reindex();
        return Map.of("chunks", chunks);
    }

    /**
     * 增量索引：按文件 SHA-256 manifest 只处理新增 / 修改 / 删除的文件，未变文件不调用 Embedding、不重复切片。
     * 返回 { addedFiles, updatedFiles, deletedFiles, unchangedFiles, duplicateFiles, failedFiles, writtenChunks }。
     * 注意：首次使用增量前必须先跑一次全量重建生成 manifest。
     */
    @PostMapping("/index/incremental")
    public IndexReport incrementalIndex() throws IOException {
        return ingestService.incrementalIndex();
    }

    /**
     * 调试面板数据：模型名、切片总数、RAG 参数、是否正在建库。
     * 字段顺序用 LinkedHashMap 固定，前端按 key 取值即可。
     */
    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("chatModel", environment.getProperty("spring.ai.dashscope.chat.options.model", "?"));
        result.put("embeddingModel", environment.getProperty("spring.ai.dashscope.embedding.model", "?"));
        result.put("embeddingDimensions", environment.getProperty("spring.ai.dashscope.embedding.dimensions", "-"));
        result.put("vectorStore", props.vectorStore());
        result.put("chunkCount", ingestService.currentChunkCount());
        result.put("indexing", ingestService.isIndexing());
        result.put("topK", props.topK());
        boolean rerankEnabled = props.rerank() != null && props.rerank().enabled();
        result.put("rerankEnabled", rerankEnabled);
        if (rerankEnabled) {
            result.put("rerankModel", props.rerank().model());
            result.put("rerankCandidateTopK", props.rerank().candidateTopK());
        }
        result.put("similarityThreshold", props.similarityThreshold());
        result.put("chunkSize", props.chunkSize());
        result.put("chunkOverlap", props.chunkOverlap());
        result.put("chunkStrategy", props.chunkStrategy());
        result.put("docsLocation", props.docsLocation());
        result.put("storePath", props.storePath());
        return result;
    }

    /** 提问：curl "http://localhost:8080/api/ask?q=年假有几天" */
    @GetMapping("/ask")
    public AskResponse ask(@RequestParam("q") String question) {
        if (question == null || question.isBlank()) {
            // 空问题没必要去调 Embedding 接口，直接挡掉
            throw new IllegalArgumentException("参数 q 不能为空");
        }
        return ragService.ask(question.trim());
    }

    /** 流式提问（SSE）：事件 citations → delta* → done / refusal / failed */
    @GetMapping(value = "/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8")
    public Flux<ServerSentEvent<RagStreamEvent>> askStream(
            @RequestParam("q") String question,
            HttpServletResponse response) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("参数 q 不能为空");
        }
        // Spring 的 SseEmitter 会把 Content-Type 写成不带 charset 的 text/event-stream，
        // 某些客户端（如 IDEA HTTP Client）会按 ISO-8859-1 解码导致中文乱码
        response.setCharacterEncoding("UTF-8");
        return ragService.streamAsk(question.trim())
                .map(event -> ServerSentEvent.builder(event)
                        .event(event.eventName())
                        .build());
    }
}
