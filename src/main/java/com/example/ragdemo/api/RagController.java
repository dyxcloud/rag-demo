package com.example.ragdemo.api;

import com.example.ragdemo.api.dto.AskResponse;
import com.example.ragdemo.service.IngestService;
import com.example.ragdemo.service.RagService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class RagController {

    private final IngestService ingestService;
    private final RagService ragService;

    public RagController(IngestService ingestService, RagService ragService) {
        this.ingestService = ingestService;
        this.ragService = ragService;
    }

    /** 建库/重建索引：curl -X POST http://localhost:8080/api/index */
    @PostMapping("/index")
    public Map<String, Object> index() throws IOException {
        int chunks = ingestService.reindex();
        return Map.of("chunks", chunks);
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
}
