# AGENTS.md — rag-demo 项目约定

> 本文件是跨 agent 入口：记录项目的技术决策、踩坑结论与规则文档索引。新会话开始前请先读本文件。

## 〇、文档入口（先读这里）

| 文档 | 内容 | 说明 |
|---|---|---|
| `.agents/PROJECT_PLAN.md` | 项目背景、动机、M1–M6 学习路线、M3 实验清单、简历目标 | 长期规划 |
| `.agents/MEMORY.md` | 跨 agent 规则记忆：文档分工、M1–M6 分级、技术点标注规则、协作约定 | **项目规则类记忆优先写这里** |
| `.agents/skills/rag-demo-knowledge/SKILL.md` | Spring AI / DashScope 踩坑速查 | 改代码/排障前查 |
| `TASK_STATE.md` | 交接快照：当前真实进度、阻塞、下一步 | **仅切换agent时读写，方便同步上下文** |

约定：
- 提到要学习/验证的技术点，必须标注「深度 = M几」+「重要程度 = 业界使用广泛度（高/中/低 + 理由）」。
- 新的项目规则/偏好写进 `.agents/MEMORY.md`（或对应 `.agents/` 文档），并在本文件入口区关联；`.workbuddy/memory/` 只做会话日志。
- **编码规则**：用户不熟悉 JDK 11+ 语法，代码中用到新关键字/新语法（`record`、`sealed/permits`、文本块 `"""`、`instanceof` 模式匹配、`switch` 表达式、`var` 等）必须就地写注释说明作用，细则见 `.agents/MEMORY.md §5`。
- **范围红线**：项目核心目的是 Java 后端学经典 RAG 最小 MVP + 面试能讲；任何新知识点先判定「加主线 / 只了解 / 不展开」，不要自动扩进学习计划，细则见 `.agents/MEMORY.md §0` 与 `.agents/PROJECT_PLAN.md §2.4`。
- 进度判断以 `TASK_STATE.md` 和实机验证为准，不要轻信历史对话里的“已完成”。

## 一、技术栈与版本（锁死，勿随意升级）

| 组件 | 版本 | 说明 |
|---|---|---|
| Spring Boot | **4.2.0** | Spring AI Alibaba 2.1.0.1 官方对齐版本，不要升到 4.2.x 其它补丁 |
| Spring AI | **2.1.0** | 核心：ChatClient / VectorStore / Document |
| Spring AI Alibaba | **2.1.0.1** | DashScope 适配 |
| JDK | 21+（本机 25） | `java.version=21`，编译目标 21 |

三个 BOM 必须全部 import，且 `spring-ai-bom` **放最后**（后导入者优先）：
`spring-ai-alibaba-bom` → `spring-ai-alibaba-extensions-bom` → `spring-ai-bom`。

## 二、Optional 依赖坑（本项目最贵的教训）

Spring AI 的 starter **不会传递** optional 依赖，编译能过、打 jar 就缺类。以下三个必须**显式声明**：

```xml
org.springframework.ai:spring-ai-client-chat     <!-- ChatClient，否则 NoClassDefFoundError -->
org.springframework.ai:spring-ai-rag             <!-- RetrievalAugmentationAdvisor -->
com.alibaba.cloud.ai:spring-ai-alibaba-dashscope <!-- DashScopeApi，否则 EmbeddingModel Bean 不创建 -->
```

排查手法：`mvn dependency:tree | findstr optional` 看到 `(optional)` 就说明没传递进来；
启动报 `@ConditionalOnClass did not find required class` 就是这一类问题。

## 三、本机构建约定

- **Maven 直接使用全局配置**：全局 `~/.m2/settings.xml` 已配置国内镜像仓库，本地仓库使用默认的 `~/.m2/repository`。项目内不再保留 `mvn-settings.xml`，运行 `mvn` 时不要加 `-s`，也不要修改 `localRepository` 或代理配置。
- **pwsh 里不要用 `Start-Process` 起 java**：环境变量里同时存在 `NO_PROXY`/`no_proxy` 等大小写重复键，PowerShell 会抛 `已添加了具有相同键的项`。改用后台任务 `java -jar ... | Tee-Object`。
- **`Invoke-WebRequest`/`curl.exe` 出网失败**（schannel SEC_E_NO_CREDENTIALS），但 Java 侧走代理正常。需要下载时用 Java 或 Maven。

## 四、代码结构约定

```
config/   RagConfig(VectorStore / RetrievalAugmentationAdvisor / ChatClient Bean) + RagProperties(record 绑定 rag.*)
service/  IngestService(建库编排) / RagService(问答) / EmptyRetrievalException
service/parser/  DocumentParser 接口 + MarkdownDocumentParser(md/txt) + ExcelDocumentParser(xlsx/xls, POI 行→Document) + TikaDocumentParser(docx/pdf/html)
api/      RagController + GlobalExceptionHandler + dto/
```

- 配置一律走 `rag.*`，绑定在 `RagProperties` record，不要在代码里写死数字。
- **API Key 只能来自环境变量 `DASHSCOPE_API_KEY`**，yml 里写 `${DASHSCOPE_API_KEY:}`，禁止硬编码。
- 检索结果必须带 `source` + `chunk_index` 元数据，回答必须能溯源；多语料解析（M3-A）后还保留 `type`（markdown/excel/pdf/docx/html）、Excel 的 `sheet`/`row` 元数据。
- 多语料入库：语料放在**项目根目录 `docs/`**（外置，**禁止**放回 `src/main/resources/`，jar 只包含代码和配置），`rag.docs-location` 用 `file:./docs/**` 递归扫描，按扩展名分发 `service/parser/` 下解析器；`.gz` 和图片自动跳过；单文件解析失败只记日志不阻断整次建库；Excel 一行数据 → 一个 Document，保留“列名：值”语义。
- 向量化进度：`IngestService` 每 10 批（第 1 批和最后一批也打）输出 `向量化进度：已处理/总数（百分比），已用 x s，预计剩余 y s`；单批失败会打批次与切片范围。`SimpleVectorStore`/`TextSplitter` 的逐文档 INFO 日志已在 yml 降为 WARN。
- 召回为空时**直接拒答**，不调用模型（省钱且防幻觉）。
- **问答主链路统一走 `RetrievalAugmentationAdvisor`**（2026-12-22 起）：`RagConfig` 组装 `VectorStoreDocumentRetriever`（`topK` / `similarityThreshold` 取 `RagProperties`）+ `ContextualQueryAugmenter` + 自定义 fail-fast `QueryAugmenter`；`RagService` 只依赖 `ChatClient`，不要重新手写「检索 → 拼提示词」。
- **空召回拒答必须用自定义 `QueryAugmenter` 抛 `EmptyRetrievalException`**：内置 `ContextualQueryAugmenter.allowEmptyContext(false)` 在空文档时仍会调用模型（只是换一段拒答提示词），满足不了本项目的「不调模型」约束。
- 引用不再二次检索：从 `ChatClientResponse.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)` 取本次召回的 `List<Document>`，按顺序生成 `Citation`；`ChatClientResponse` 由 `chatClient.prompt()...call().chatClientResponse()` 获取。
- **流式问答（`GET /api/ask/stream`，SSE）**：事件契约为 `citations → delta* → done / refusal / failed`，事件体定义在 `RagStreamEvent`。复用同一个 Advisor，`RagService#streamAsk` 用 `Flux.defer` 包链路，从首个 `ChatClientResponse` 的 context 生成 `citations` 后转发 `delta`；空召回异常被 `BaseAdvisor.adviseStream` 包成 `IllegalStateException`，必须沿 cause 链识别 `EmptyRetrievalException` 再发 `refusal`；其余异常统一转 `failed`，不向 SSE 连接抛。超时看 `rag.stream-timeout`，参数校验（空参/缺参）仍在进入流之前返回 400 JSON。

## 五、接口调试约定

- 接口调试统一用 `http/` 目录下的 IDEA HTTP Client 文件（`.http`），**不要用 curl 敲中文**：命令行不做 URL 编码，Tomcat 会直接返回 400 HTML 页。
- `http/http-client.env.json` 定义 `dev` / `docker` 两套 `host` 变量；新增接口时同步补到对应 `.http` 文件并加 `client.test` 断言。
- 参数校验必须返回 **400**：缺参走 `MissingServletRequestParameterException`，空值走 `IllegalArgumentException`，两者都在 `GlobalExceptionHandler` 里单独处理，不要落到兜底 500。

## 六、当前状态与下一步

已完成：建库链路、问答链路、向量落盘/加载、异常中文化（含 400 参数校验）、IDEA HTTP 调试文件、问答主链路改用 `RetrievalAugmentationAdvisor`（含空召回 fail-fast 单测与实机接口验证）、SSE 流式问答 `/api/ask/stream`（事件契约 + 浏览器演示页 `static/stream.html` + UTF-8 修复）、换多模态模型后 `multi-model=true` 端点路由修复、重建索引清旧向量、M3-A 多语料解析第一版（md/Excel/Tika 三解析器 + 单元测试）。
未完成：M3 的解析实验记录/分块/TopK/重排实验、M4 评测集、多轮对话、pgvector、混合检索、异步入库与去重。详见 `.agents/PROJECT_PLAN.md`。
