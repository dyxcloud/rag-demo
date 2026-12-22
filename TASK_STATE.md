# TASK_STATE.md — rag-demo 交接快照

> 生成时间：2026-12-22 16:35（Asia/Shanghai）  
> 仓库：`C:\WorkSpace\Projects\rag-demo`；分支 `master`；HEAD `9c30e11`（`RetrievalAugmentationAdvisor`）。  
> 接手前先读：`AGENTS.md` → `README.md` → `.agents/skills/rag-demo-knowledge/SKILL.md` → 本文件。

## 0. 先看结论（不要被旧对话里的“已完成”误导）

1. **总体目标**：从零学习 RAG / AI 应用，做出一个能运行、能演示、能讲清楚、可写进简历的个人项目；场景是 ERP 售后工单知识库问答助手，求职方向是 **Java 后端 + AI 应用工程化**。
2. **当前项目状态：不能编译、不能启动，不是可交付状态。** `mvn -B test` 实测失败，主代码引用了已不存在的 `EmptyRetrievalException`；8080 端口当前也没有服务。
3. **之前对话里做过的“Advisor 替换”和“流式输出”都不能直接记作完成**：
   - Advisor 代码已在 HEAD，但缺少它依赖的未提交类，当前构建失败。
   - 流式输出是失败/中断的尝试；当前源码里没有 `/api/ask/stream`、`RagService.stream`、SSE 相关代码或测试。`README.md` 仍把它列为下一步练习。

## 1. 学习动机与背景

- 用户是 Java 后端，希望为求职补上 AI 应用能力；从 RAG 入手，而不是转算法岗。
- 选择 **ERP 售后工单知识库问答**，因为与过往 ERP / 售后业务经验衔接自然，面试时也容易讲清楚“为什么做、解决什么问题”。
- 用户手上已有：项目源代码、问题工单及解决方案表格、部分内部业务科普文档。
- 硬约束：**只能用脱敏样例或公开资料，不上传公司涉密内容**；不能把实习/个人 demo 写成生产上线项目。
- 学习方式：可以用 AI / Agent 加速搭环境、写样板和排查，但用户必须亲自理解关键链路、运行验证、做对比实验；面试时讲不清的项目是负资产。
- 当前实现选型：Java + Spring Boot + Spring AI / Spring AI Alibaba + 阿里云百炼 DashScope（`qwen-plus` 对话、`text-embedding-v3` 向量化）。这是当前仓库的实际选型，不要按旧计划写成 DeepSeek / Ollama / Redis；那些并未在本项目中落地。
- 原始背景入口：用户最初分享的 DeepSeek 问答链接 <https://chat.deepseek.com/share/6jl2iyq9ea5iuemdsp>；以及用户提出的要求：结合三个模型对“如何学习 RAG、如何写进简历”的建议，用 ERP 售后工单场景制定上手步骤和简历优化方案。

## 2. RAG 学习路线与各阶段目标

定位：**“Java 后端 + AI 应用落地”**，不是 RAG 算法工程师。优势应放在后端工程能力：入库流程、数据一致性、权限过滤、超时降级、重试、日志可观测、成本控制和评测闭环。

| 阶段 | 学什么 / 做什么 | 交付物 | 当前状态 |
|---|---|---|---|
| ① 最小闭环 | LLM API、Embedding、文档解析、分块、向量检索 TopK、Prompt 注入、引用来源、无答案拒答 | 一个能演示的问答程序：提问 → 找到资料 → 回答 → 标出来源 | **进行中，且当前损坏**：代码存在，但构建失败；本阶段验收未通过 |
| ② 质量闭环（最重要） | 30～50 题评测集，覆盖口语化、型号/故障码精确匹配、多跳、无答案；对比切块大小、TopK、阈值、纯向量 vs BM25+向量、重排 | 一页评测报告：Recall@5、引用支撑率、拒答准确率、延迟、Token 成本 | **未开始**；目前没有评测集、没有实验数据 |
| ③ 工程化 | 异步入库、内容哈希去重、增量更新/删除、失败重试、限流、SSE 流式、超时降级、Token 统计、Redis 会话、权限过滤、pgvector 持久化 | 可复现仓库、测试、README、架构图、日志/监控 | **大部分未开始**；仅在建库/问答原型阶段 |
| ④ 有界 Agentic RAG（加分项） | 把检索封装成 Tool，由 LLM 决定是否检索；查询改写；最多 2 轮检索；证据不足拒答；与固定 RAG 基线比较 | 对比报告：准确率、延迟、成本 | **未开始**；先把前两阶段做扎实 |

学习优先级：

- 前两个阶段必须做扎实；第三阶段是 Java 后端的优势；第四阶段是加分项，不是当前目标。
- 暂时不要碰 GraphRAG、多 Agent、微调、手写 ANN 索引。先把可靠检索链路和评测体系做出来。
- 推荐循环：建立最小知识地图 → 用 AI 辅助做最小可运行版本 → 亲自验收和拆解 → 改坏再修好 → 按需补原理 → 做对比实验 → 脱稿复述或独立重建。

之前商量的项目练习规模（**计划值，不是当前实绩**）：知识库约 15～20 篇文档、2～4 万字；脱敏工单/QA 约 40～60 条；评测集约 40 题（约 30 题有答案 + 10 题无答案/超范围）；估计总投入约 34～50 小时、2～3 周。当前仓库只有 2 篇示例文档、建库约 9 个切片，也没有接入真实工单表格，离该规模还远。

## 3. 简历优化目标

- 项目名称定位：**售后工单 RAG 知识库问答服务（个人项目）**。
- 求职定位从“只会调用向量库 / 调接口”升级为“做过可评测、可维护、能说明技术取舍的 RAG 问答服务，具备后端工程化能力”。
- 示例方向（**只是目标模板，不能直接当已完成经历投递**）：

  > **售后工单 RAG 知识库问答服务（个人项目）**  
  > - 基于 Spring AI 搭建工单知识库 RAG 链路：文档解析、清洗、分块、Embedding、检索、引用溯源、无答案拒答。  
  > - 构建 __ 题评测集，对比纯向量与 BM25+向量混合检索 / 重排策略，将 Recall@5 从 __% 提升到 __%，记录延迟与 Token 成本。  
  > - 实现文档增量同步、哈希去重、权限过滤、超时降级与可观测性（只保留实际做过的条目）。

写作规则：

1. 只写**实际跑过、能当场解释、最好能演示**的组件和指标。
2. 技术栈只列当前真正使用的：Java、Spring Boot、Spring AI / Spring AI Alibaba、DashScope、SimpleVectorStore 等；pgvector、Redis、混合检索、SSE 等在真正完成前不要写成已实现。
3. 简历里只挑 2～3 条最强成果；`__%` 必须用自己评测集实测数据填写；没有提升的优化不要包装成成果。
4. 明确是个人项目 / demo；没上生产就绝不写“线上服务”“高并发生产系统”。
5. 每个阶段结束应能回答：分块和 TopK 为什么这么选？召回不准怎么定位？为什么加 BM25 / 重排？怎么证明优化有效？文档更新、删除、权限过滤怎么处理？

## 4. 当前仓库实际状态（以 2026-12-22 16:35 左右实测为准）

### 4.1 Git 与文件

- `HEAD = 9c30e11 RetrievalAugmentationAdvisor`；生成本文件前 `git status` 为干净（除本文件外无其他变更；`.gitignore` 忽略 `.idea/`、`.tmp-probe/`、`target/`、`data/`）。
- 当前根目录只有：`.agents/`、`.git/`、`.idea/`、`.tmp-probe/`、`data/`、`http/`、`src/`、`target/`、`.gitignore`、`AGENTS.md`、`README.md`、`pom.xml`。
- **根目录 `docs/` 不存在**：之前可能见过的 `00-学习路线.md` 等学习笔记不在仓库里；不要假设它们可读。
- 当前已有且已跟踪的源码：`RagDemoApplication`、`RagController`、`GlobalExceptionHandler`、`AskResponse`、`Citation`、`RagConfig`、`RagProperties`、`IngestService`、`RagService`；并有两篇示例文档 `src/main/resources/docs/employee-handbook.md`、`oncall-runbook.md`。
- 当前**没有**被跟踪的自动化测试文件；`src/test/` 下没有可用测试。也没有 `EmptyRetrievalException.java`（尽管 `RagConfig.java:3`、`RagConfig.java:84`、`RagService.java:50` 引用了它）。

### 4.2 已落盘/已有的代码能力（“代码存在”不等于“当前验收通过”）

- **版本钉死**：Spring Boot `4.2.0`、Spring AI `2.1.0`、Spring AI Alibaba `2.1.0.1`，`java.version=21`，本机 JDK 25。BOM 顺序：`spring-ai-alibaba-bom` → `spring-ai-alibaba-extensions-bom` → `spring-ai-bom`（最后导入者优先）。
- **建库**：`POST /api/index` → `IngestService.reindex()`：Tika 读取文档 → `TokenTextSplitter`（`chunk-size=400`、`chunk-overlap=50`）→ 每批最多 10 条调用 DashScope Embedding → `SimpleVectorStore`；启动时从 `./data/vector-store.json` 加载，建库时 `save` 到该文件。
- **同步问答**：`GET /api/ask?q=...` → `RagController#ask` → `RagService#ask` → `ChatClient.prompt().system(...).user(...).call().chatClientResponse()`；`RagConfig#retrievalAugmentationAdvisor` 用 `VectorStoreDocumentRetriever`（`topK=4`、`similarityThreshold=0.45`）、`ContextualQueryAugmenter`（`allowEmptyContext(false)`、自定义编号文档格式化）和自定义 fail-fast `QueryAugmenter` 编排；回答从 `ChatClientResponse.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)` 取文档生成 `citations`，不二次检索。
- **拒答设计**：自定义 `QueryAugmenter` 在 `documents` 为空时抛 `EmptyRetrievalException`，由 `RagService#ask` 捕获返回 `{"answer":"资料中未找到相关信息。","citations":[],"hitCount":0}`，目标是**不调用模型**。但自定义异常类当前缺失，该链路不能编译通过。
- **异常处理**：`GlobalExceptionHandler` 将缺参 / 空参转为 400；`api-key`、`401`、`InvalidApiKey` 等错误翻译成中文提示。
- **接口调试资料**：`http/index.http`、`http/ask.http`（8 个用例，含拒答、缺参、空参、中文标点、长问句）、`http/http-client.env.json`、`http/README.md`。这是 IDEA 格式的请求/断言文件，不等于当前已经全部运行通过。
- **项目约定**：`AGENTS.md` 和 `.agents/skills/rag-demo-knowledge/SKILL.md` 记录了依赖、Maven、接口、Advisor 等约定。`README.md` 内容较详尽，但“已知限制”仍写没有流式输出，“下一步”第 1 条仍是加流式输出。

### 4.3 当前阻塞（实测）

- 运行 `mvn -B test` 失败（exit code 1），Maven 在主代码编译阶段报 `找不到符号`：
  - `src/main/java/com/example/ragdemo/config/RagConfig.java:[3,35]`（import `EmptyRetrievalException`）
  - `src/main/java/com/example/ragdemo/config/RagConfig.java:[84,27]`（`throw new EmptyRetrievalException()`）
  - `src/main/java/com/example/ragdemo/service/RagService.java:[50,18]`（`catch (EmptyRetrievalException ex)`）
- 上次历史记录中该未跟踪类的消息是“未检索到任何相关片段”；根因是它在上一轮只作为未跟踪文件存在，**没有被 commit**，后续清理后丢失。
- 当前端口 8080 没有监听；之前后台 `java` 进程已停止。
- `target/` 里还留着上一轮流式实验的旧 jar（`target/rag-demo-0.0.1-SNAPSHOT.jar`，时间约 16:11），解压可见 `RagStreamEvent`、`RagStreamEvent$Citations/Delta/Done/Failed/Refusal` 等实验 class。**这是过时构建产物，不是当前源码状态，也不能作为流式功能已完成的证据**；修复源码后先 `mvn -B clean ...` 重新构建。

## 5. 流式输出：上一轮失败尝试（不计入已完成）

- 用户之前的明确需求：为项目增加流式输出，并简单描述运行流程和原理。
- 那次尝试曾修改过 `RagService`、`RagController`、`RagProperties`、`application.yml`、`GlobalExceptionHandler` 等，并新增过 `RagStreamEvent` 与 `RagServiceStreamTest`；中途曾编译/单测通过，也曾在旧 jar 上看到 SSE 输出。
- **但最终没有落在 Git 中**：后续工作区恢复/清理后，上述对已跟踪文件的修改都回到 HEAD，新增的流式类和测试也不见了。当前 HEAD 没有 `/api/ask/stream`、没有 `RagService.stream`、没有 SSE 超时配置。请把流式视为 **未完成、需要重新设计并从头实现和验收的需求**，不要从旧 jar 反推为已交付。
- `target` 旧 jar 内也混有旧 `RagController` / `RagService` 的流式实验 bytecode；任何验证都应先重新打包，避免把旧 class 与当前源码混在一起。

## 6. 已知风险 / 矛盾点（下一任必须注意）

1. **先修构建，不要先加新功能**：恢复 `EmptyRetrievalException` 并纳入 Git；跑 `mvn -B clean test`，再启动应用验证 `/api/index`、`/api/ask`。在此之前任何“接口已通过”“功能完成”的说法都不可靠。
2. **阈值 0.45 与拒答用例存在冲突**：当前 `application.yml` 的 `similarity-threshold` 是 `0.45`（commit `9c30e11` 从 0.55 改为 0.45），而 `README.md`、`http/ask.http` 第 4 条以及旧 skill 中的“公司的股票代码是多少”断言 `hitCount=0`。在 16:12 左右的失败流式实验运行中（当时配置同为 0.45），该问题命中了 `oncall-runbook.md#0`，score 约 `0.4577`，`hitCount=1`，最后是模型回复“资料中未找到相关信息”而不是真正的空召回拒答。修复构建后要重新确认：是调整阈值、换更合适的拒答测试问题，还是改写断言；不要把该用例的“拒答”误当成空召回链路验证。
3. **之前的测试/实机结果只能当历史记录**：`src/test/` 已被清理，当前没有任何可复现测试；`README.md`、`AGENTS.md` 里“已完成/已实测”的描述与当前工作树不一致，以重新执行结果为准。
4. **真实空召回与模型自行说“未找到”要区分**：
   - 真实空召回（如之前实验中问“如何做红烧肉”“火星基地的氧气配额是多少”曾得到仅含 `refusal` 的 SSE）才是自定义 fail-fast 路径；
   - 命中低分无关片段后模型说“资料中未找到相关信息”仍已调用模型，不能算“空召回不调模型”。
5. **Spring AI 流式错误的包装**：内部曾核实 `BaseAdvisor.adviseStream` 会把检索阶段的 `EmptyRetrievalException` 包装成 `IllegalStateException("Stream processing failed", cause)`，并看到 `MessageAggregator` 打 ERROR 日志。以后做流式时不能只匹配最外层异常，要沿 cause 链识别；日志噪声也要与真实失败区分。此结论来自历史源码检查，当前未重新验证。
6. **运行环境约定**：Maven 直接用全局配置，不加 `-s`；不要把 Key 写入代码或 yml，必须来自环境变量 `DASHSCOPE_API_KEY`；PowerShell 中避免用 `Start-Process` 启动 Java（环境变量大小写重复键问题），用后台任务；中文接口参数用 IDEA `.http` 或先把中文 URL 编码，curl 直接敲中文会被 Tomcat 400。完整内容见 `AGENTS.md`。

## 7. 建议的接手顺序

1. 在 `src/main/java/com/example/ragdemo/service/` 重建 `EmptyRetrievalException.java`（继承 `RuntimeException`，消息可为“未检索到任何相关片段”），`git add`。
2. 运行 `mvn -B clean test`（当前没有测试，补至少两个单测：正常同步问答带引用；空召回返回拒答且 `ChatModel` 不被调用）。同时把测试文件纳入 Git。
3. 启动服务，先用 `.http` 或编码后的 curl 验证 `POST /api/index`、`GET /api/ask`；核对阈值 0.45 下的拒答用例。
4. 提交一个可复现、可构建的同步 RAG 基线（README/AGENTS 状态同步修正）。
5. 再重新领取流式输出需求：明确 SSE 事件契约（例如 citations → delta* → done / refusal / failed）、超时与客户端断开取消、空召回不调模型、异常映射和测试，实现后实机验证。
6. 之后依次做多轮对话 `ChatMemory`、pgvector、BM25+向量混合检索、评测集与简历素材；不要跳步，也不要让 AI 生成的代码未经理解/验证就进入简历。
