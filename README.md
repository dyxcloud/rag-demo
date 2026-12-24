# RAG Demo（从零搭建）

一个能跑起来的最小可用 RAG（检索增强生成）项目：Spring Boot 4 + Spring AI 2.1 + 阿里云百炼（DashScope）。

## 它做了什么

```
建库（离线，只跑一次）
  外部 docs/ → 多语料解析（md/Excel/Tika）→ 按 token 切片 → Embedding 向量化 → 存入向量库 → 落盘 JSON

问答（在线，每次请求）
  问题 → VectorStoreDocumentRetriever 检索 TopK
       → RetrievalAugmentationAdvisor 拼参考资料提示词
       → ChatClient 调用大模型 → 带引用出处返回
```

问答链路现在由 Spring AI 的 `RetrievalAugmentationAdvisor` 编排：`RagConfig` 提供 advisor Bean，`RagService` 只调用 `ChatClient`，并从 `ChatClientResponse.context()` 读取本次命中的文档生成引用。

## 目录结构

```
src/main/java/com/example/ragdemo/
├── RagDemoApplication.java        启动类
├── config/
│   ├── RagConfig.java             向量库 / RAG Advisor / ChatClient 三个 Bean
│   └── RagProperties.java         绑定 application.yml 的 rag.* 配置
├── service/
│   ├── IngestService.java         建库：读取 → 解析 → 切片 → 向量化 → 落盘
│   ├── parser/                    多语料解析：DocumentParser + Markdown / Excel(POI) / Tika
│   ├── RagService.java            问答：同步 ask + 流式 streamAsk
│   └── EmptyRetrievalException.java 空召回信号：直接拒答，不调用模型
└── api/
    ├── RagController.java         POST /api/index、GET /api/ask、GET /api/ask/stream
    ├── GlobalExceptionHandler.java 把 Key 错误翻译成人话
    └── dto/                       AskResponse、Citation、RagStreamEvent
docs/                              外置知识库语料（不进 jar；支持 md/xlsx/docx/pdf/html，图片与 .gz 跳过）
src/main/resources/
├── application.yml                配置（模型、TopK、阈值、切片大小、流式超时…）
└── static/stream.html             SSE 流式演示页
http/                              IDEA HTTP Client 调试文件（见 http/README.md）
├── index.http                     建库 / 重建索引
├── ask.http                       8 个同步问答用例（含拒答验证、参数校验）
├── ask-stream.http                4 个 SSE 流式用例
└── http-client.env.json           环境变量（dev / docker）
```

## 版本矩阵（勿随意升级）

| 组件 | 版本 | 说明 |
|---|---|---|
| Spring Boot | 4.2.0 | Spring AI Alibaba 2.1.0.1 官方对齐版本 |
| Spring AI | 2.1.0 | ChatClient / VectorStore / Document |
| Spring AI Alibaba | 2.1.0.1 | DashScope 适配 |
| JDK | 21+ | 本机 25 可跑 |

**踩坑记录（必读）**：Spring AI 的 starter 不传递 optional 依赖，编译能过但打 jar 缺类。以下三个必须显式声明，否则启动就报错：

| 缺失的依赖 | 报错现象 |
|---|---|
| `spring-ai-client-chat` | `NoClassDefFoundError: ChatClient$Builder` |
| `spring-ai-rag` | 找不到 `RetrievalAugmentationAdvisor` |
| `spring-ai-alibaba-dashscope` | `required a bean of type 'EmbeddingModel'` |

## 运行前准备

1. **JDK 21+**（本机是 25，可用）
2. **阿里云百炼 API Key**：登录 <https://bailian.console.aliyun.com/> → 右上角「API-KEY」→ 创建。
   新账号通常有免费额度，`qwen-plus` 与 `text-embedding-v3` 都在免费额度内。
3. **设置环境变量**（不要写进代码，也不要提交到 Git）：

```powershell
# PowerShell（当前窗口有效）
$env:DASHSCOPE_API_KEY="sk-你的key"

# 永久生效
setx DASHSCOPE_API_KEY "sk-你的key"
```

> 设置用户级环境变量后，必须**重新打开终端 / 完全重启 IDEA**（不是只点 Rerun），新启动的进程才能读到；已经运行的 IDEA 会继续使用旧环境。

## 跑起来

```powershell
# 编译（使用全局 Maven 配置与 ~/.m2 本地仓库）
mvn -B clean package -DskipTests

# 启动（无需额外启动参数；语料目录配置在 application.yml 的 rag.docs-location）
java -jar target/rag-demo-0.0.1-SNAPSHOT.jar
```

> 语料已外置到项目根目录 `docs/`，**不会打进 jar**；jar 只包含代码、`application.yml` 与演示页。
> 要更换语料目录，直接改 `application.yml`：
>
> ```yaml
> rag:
>   docs-location: file:./docs/**            # 相对启动目录
>   # docs-location: file:D:/data/rag-docs/**  # 绝对路径
> ```

### 1) 建库

```powershell
curl -X POST http://localhost:8080/api/index
# {"chunks":9}
```

这一步会真正调用 Embedding 接口（会产生少量费用），结果保存在 `./data/vector-store.json`。
**之后重启不会重复调用**，除非你改了文档、想重建。

### 2) 提问

```powershell
curl "http://localhost:8080/api/ask?q=年假有几天"
```

> 命令行直接敲中文会 400（shell 没做 URL 编码），要用 `%E5%B9%B4%E5%81%87...` 这种编码形式。
> **推荐改用 [http/](http/README.md) 下的 `.http` 文件**，IDEA 会自动编码，还能跑断言脚本。

返回：

```json
{
  "answer": "根据资料，正式员工入职满12个月后享有带薪年假：工龄1-3年每年5天，3-5年7天，5-10年10天，10年以上15天 [1]。",
  "citations": [
    { "index": 1, "source": "employee-handbook.md", "chunkIndex": 1, "score": 0.82, "text": "..." }
  ],
  "hitCount": 1
}
```

### 3) 问答链路由谁编排

- `RagConfig#retrievalAugmentationAdvisor` 把 `VectorStoreDocumentRetriever`（使用 `rag.top-k` 与 `rag.similarity-threshold`）、`ContextualQueryAugmenter` 和自定义 `QueryAugmenter` 串成一条 Advisor 链，再挂到 `ChatClient` 的默认 advisor 上。
- `RagService` 不再自己调用向量库、也不手拼参考资料，只执行 `chatClient.prompt().system(...).user(question).call().chatClientResponse()`。
- Spring AI 内置的 `ContextualQueryAugmenter.allowEmptyContext(false)` 在空召回时仍会调用模型（只是换成拒答提示词）。本项目要求「空召回不调模型」，所以自定义 `QueryAugmenter` 在召回为空时抛 `EmptyRetrievalException`，由 `RagService` 捕获并返回 `hitCount=0`。
- 命中文档直接从 `ChatClientResponse.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)` 取，按顺序生成 `citations`，不再二次检索，避免两次结果不一致。

### 4) 流式问答（SSE）

```powershell
# -N 关闭 curl 缓冲，才能看到逐条到达的事件
curl -N "http://localhost:8080/api/ask/stream?q=%E5%B9%B4%E5%81%87%E6%9C%89%E5%87%A0%E5%A4%A9"
```

事件契约固定为 `citations → delta* → done`，异常分支为单独的 `refusal` 或 `failed`：

```
event:citations
data: {"citations":[{"index":1,"source":"employee-handbook.md",...}],"hitCount":1}

event:delta
data: {"content":"年假天数"}

event:delta
data: {"content":"根据工龄确定……"}

event:done
data: {"answer":"拼接后的完整回答……"}
```

- 空召回只发 `refusal`（`{"answer":"资料中未找到相关信息。"}`），仍然不调用模型。
- 检索/模型/超时异常统一转成 `failed`（`{"error":"..."}`），不再向 SSE 连接抛异常。
- `rag.stream-timeout` 控制相邻两个事件的最大等待时间，超时后发 `failed` 收尾。
- 实现上复用同一个 `RetrievalAugmentationAdvisor`：`ChatClient...stream().chatClientResponse()` 的每个 chunk 都带着本次召回的 context，第一个 chunk 到达时先发 `citations`，后续文本作为 `delta` 推送。
- 响应头显式带 `Content-Type: text/event-stream;charset=UTF-8`（`RagController` 里 `response.setCharacterEncoding("UTF-8")`），否则 IDEA HTTP Client 等客户端会按 ISO-8859-1 解码中文导致乱码。
- 想直观看到逐字输出效果：启动后打开 <http://localhost:8080/stream.html>（`src/main/resources/static/stream.html`），页面用 `fetch` + `ReadableStream` 解析 SSE 并实时渲染，同时显示每个事件的到达时间线。

### 5) 验证「会拒答」

```powershell
curl "http://localhost:8080/api/ask?q=公司的股票代码是多少"
# {"answer":"资料中未找到相关信息。","citations":[],"hitCount":0}
```

**能拒答，比能回答更重要。** 这是判断 RAG 是否可信的第一道门槛。

## 关键参数怎么调

全在 `application.yml` 的 `rag.*` 下：

| 参数 | 含义 | 调大的效果 |
|---|---|---|
| `top-k` | 每次召回几个片段 | 召回更全，但提示词变长、更贵、更易跑题 |
| `similarity-threshold` | 低于此分数的片段丢弃 | 更严格，减少无关内容，但可能该答的也拒答 |
| `chunk-size` | 切片大小（token） | 片段更完整，但检索精度下降 |
| `chunk-overlap` | 相邻切片重叠量 | 减少「一句话被切断」的损失，代价是冗余 |

调参口诀：**先看召回对不对，再看回答好不好。** 回答错了，九成是召回没捞到正确片段。

## 换模型时的坑

- `spring.ai.dashscope.chat.options.multi-model: true`：当前使用的 `qwen4-35b-a3b` 是多模态输入模型，但 Spring AI Alibaba 2.1.0.1 的内置白名单还没收录它，不设置时会被路由到 `text-generation` 端点，DashScope 返回 `400 InvalidParameter: url error, please check url`。强制走 `multimodal-generation` 后即可正常调用；换回 `qwen-plus` 等纯文本模型如果报端点错误，再去掉这一项。
- 换 embedding 模型后必须重建索引：`POST /api/index` 会先清空旧向量再写入，避免新旧模型向量混在一起或重复引用。
- 模型名写错、余额不足、免费额度用尽等都会返回 HTTP 400/403，日志里现在会带出 DashScope 的响应体，先看 `request_id` 和 `message`。

## 已知限制（这是 demo，不是生产）

- 向量库在内存 + JSON 文件，重启加载、无并发写入保护 → 生产换 **pgvector / Milvus / Elasticsearch**
- 只有向量检索，没有关键词检索 → 生产用 **BM25 + 向量混合检索 + RRF 融合**
- 切片按固定 token 数，不看文档结构 → 可改为按标题层级切
- 没有多轮对话、没有鉴权
- 没有评测集，无法量化「改完到底变好没有」

## 下一步练习（建议顺序，与 `.agents/PROJECT_PLAN.md` 的 M 路线对齐）

1. **M3 关键环节实验**：多语料解析（补 xlsx/csv 工单、docx、PDF 样例）→ 分块策略对比 → TopK / 阈值调参
2. **M4 评测集**：造 40 题（30 题有答案 + 10 题无答案），算 Recall@5、引用支撑率、拒答准确率、延迟与 Token 成本；后续每次改动都用它量化
3. **M3 重排**：大召回 + rerank，对比效果、延迟与成本
4. **M5 增强检索与工程化**：pgvector 持久化（含元数据过滤）→ 异步入库 / 去重 / 增量更新与删除 → 混合检索（BM25 + 向量 + RRF）→ 多轮对话（重点观察指代消解 / 查询改写）→ 其余工程化项
