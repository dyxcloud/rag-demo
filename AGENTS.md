# AGENTS.md — rag-demo 项目约定

> 本文件记录项目的技术决策与踩坑结论。新会话开始前请先读本文件。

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
service/  IngestService(建库) / RagService(问答) / EmptyRetrievalException
api/      RagController + GlobalExceptionHandler + dto/
```

- 配置一律走 `rag.*`，绑定在 `RagProperties` record，不要在代码里写死数字。
- **API Key 只能来自环境变量 `DASHSCOPE_API_KEY`**，yml 里写 `${DASHSCOPE_API_KEY:}`，禁止硬编码。
- 检索结果必须带 `source` + `chunk_index` 元数据，回答必须能溯源。
- 召回为空时**直接拒答**，不调用模型（省钱且防幻觉）。
- **问答主链路统一走 `RetrievalAugmentationAdvisor`**（2026-12-22 起）：`RagConfig` 组装 `VectorStoreDocumentRetriever`（`topK` / `similarityThreshold` 取 `RagProperties`）+ `ContextualQueryAugmenter` + 自定义 fail-fast `QueryAugmenter`；`RagService` 只依赖 `ChatClient`，不要重新手写「检索 → 拼提示词」。
- **空召回拒答必须用自定义 `QueryAugmenter` 抛 `EmptyRetrievalException`**：内置 `ContextualQueryAugmenter.allowEmptyContext(false)` 在空文档时仍会调用模型（只是换一段拒答提示词），满足不了本项目的「不调模型」约束。
- 引用不再二次检索：从 `ChatClientResponse.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)` 取本次召回的 `List<Document>`，按顺序生成 `Citation`；`ChatClientResponse` 由 `chatClient.prompt()...call().chatClientResponse()` 获取。

## 五、接口调试约定

- 接口调试统一用 `http/` 目录下的 IDEA HTTP Client 文件（`.http`），**不要用 curl 敲中文**：命令行不做 URL 编码，Tomcat 会直接返回 400 HTML 页。
- `http/http-client.env.json` 定义 `dev` / `docker` 两套 `host` 变量；新增接口时同步补到对应 `.http` 文件并加 `client.test` 断言。
- 参数校验必须返回 **400**：缺参走 `MissingServletRequestParameterException`，空值走 `IllegalArgumentException`，两者都在 `GlobalExceptionHandler` 里单独处理，不要落到兜底 500。

## 六、当前状态与下一步

已完成：建库链路、问答链路、向量落盘/加载、异常中文化（含 400 参数校验）、IDEA HTTP 调试文件、问答主链路改用 `RetrievalAugmentationAdvisor`（含空召回 fail-fast 单测与实机接口验证）。
未完成：流式输出、多轮对话、pgvector、混合检索、评测集。
