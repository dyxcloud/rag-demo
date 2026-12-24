# rag-demo 项目规则记忆（跨 agent 共享）

> 本文件是**项目级长期规则**的唯一落盘位置，所有 agent 共用。
> 入口关联：`AGENTS.md`（新会话先读）；WorkBuddy 的 `.workbuddy/memory/` 只保留会话工作日志和指向本文件的指针。
> 最近更新：2026-12-24

## 0. 核心目的与范围红线（2026-12-24 用户重申，最高优先级）

**核心目的只有四条**：
1. 作为 Java 后端开发，学习 RAG 相关**基础知识**。
2. 简历能写、面试能讲清 RAG。
3. 代码实现**经典 RAG 的最小 MVP**。
4. 业界常用知识点了解**流程和原理**即可。

**准入规则**：提到任何新知识点/新方案时，先过三问，再决定是否加入学习计划：
1. 是否直接服务于「经典 RAG 最小 MVP」或面试必答？→ 加入主线（对应 M 级）。
2. 是否属于「业界常用、了解流程和原理即可」？→ 只做了解/一句话带过，不安排实现。
3. 是否超出上述范围？→ **明确不展开**，不进计划、不写代码。

**三档分类**：
- **主线必做**：M1–M3 核心链路与四类关键环节实验（以现有语料为准）、M4 最小评测集。
- **了解原理 / 可选做**：混合检索、多轮对话、pgvector、重排服务化、权限过滤、多模态图片描述等——面试被问到能说清原理，时间允许再做。
- **明确不展开**：源码 AST 解析 / 代码双索引 / 调用图、图片 OCR 深度方案、GraphRAG、多 Agent、微调、手写 ANN、复杂高并发工程化（Redis/限流/异步等非 MVP 项）。

**回答要求**：每次涉及扩展知识点，必须先给结论——「加主线 / 只了解 / 不展开」及理由；不要默认把新东西塞进学习计划导致主线涣散。

## 1. 文档分工

| 文档 | 内容 | 约定 |
|---|---|---|
| `AGENTS.md` | 技术栈版本、坑、代码结构、接口调试约定、文档入口 | 新会话必读 |
| `.agents/PROJECT_PLAN.md` | 项目背景/动机/路线 M1–M6/实验计划/简历目标 | 长期规划 |
| `.agents/MEMORY.md` | 本文件：跨 agent 规则记忆 | 规则类记忆优先写这里 |
| `.agents/skills/rag-demo-knowledge/SKILL.md` | Spring AI / DashScope 踩坑速查 | 改代码/排障前查 |
| `TASK_STATE.md` | 交接快照：当前真实进度、阻塞、下一步 | **只读，用户要求不修改** |
| `.workbuddy/memory/YYYY-MM-DD.md` | WorkBuddy 会话工作日志 | 仅日志，不做规则主存储 |

## 2. 学习计划深度分级（M1–M6）

来源：`.agents/PROJECT_PLAN.md §4`（此前临时 M1–M4 映射作废）。

| 级别 | 阶段 | 内容 |
|---|---|---|
| **M1** | 基础框架与调用链路 | Spring Boot + Spring AI Alibaba 工程；DashScope Chat / Embedding API；异常/400 |
| **M2** | 传统 RAG 基础链路 | 读文档 → 切片 → 向量化 → SimpleVectorStore → TopK 检索 → Prompt 注入 → 回答 + 引用 + 拒答 |
| **M3** | 传统 RAG 关键环节深挖（重点） | A 多语料解析（工单 Excel 为核心 + md 科普；其余样例有再做，源码不纳入）/ B 分块策略 / C TopK+阈值调参 / D 重排 |
| **M4** | 评测闭环 | 40 题评测集；Recall@5、引用支撑率、拒答准确率、延迟、Token 成本；M3 的量化依据 |
| **M5** | 增强检索与工程化 | 混合检索（BM25+向量+RRF）、SSE 流式、多轮对话、pgvector、异步入库、去重/增量、重试限流、超时降级、Token 统计、Redis、权限过滤 |
| **M6** | 有界 Agentic RAG（加分） | 检索封装 Tool、查询改写、最多 2 轮检索、证据不足拒答、基线对比 |
| 不做 | — | GraphRAG、多 Agent、微调、手写 ANN 索引 |

优先级：**M3 + M4 当前主线**；M5 按需逐项落地；M6 后置。混合检索等 M3/M4 有数据后再决定。

## 3. 技术点讨论规则（2026-12-22 用户指定）

凡提到「要学习 / 要验证 / 新增」的技术点，必须同时标注两个指标：

1. **深度**：属于 M1–M6 哪一级（基础还是后期）。
2. **重要程度**：现实业界使用广泛度（高 / 中 / 低 + 一句理由）。

不要只报技术名词让用户自己猜定位。用户原话：像 SSE 这种学习计划里没点名的技术，不标注就会很懵。

## 4. 协作约定

- 用中文回复，直接、结构化，优先表格/编号列出结论与依据。
- 用户最初的 4 条学习规划是路线校准基准：框架调用链路 → 传统 RAG 链路 → 关键技术点重点调试（解析/分块/TopK/重排）→ 混合检索等按效果再说。
- **项目规则/偏好记忆优先沉淀在 `.agents/`**，并同步在 `AGENTS.md` 留入口；不要只写在 `.workbuddy/memory/MEMORY.md`。
- 进度类信息以 `TASK_STATE.md` 与实机验证为准；历史对话里的“已完成”不等于当前可用。
- 简历素材只写实际跑过、能讲清、能演示的内容；不得虚构生产上线或指标。

## 5. 编码规则（2026-12-22 用户指定）

- 用户不熟悉 **JDK 11 及以后**的语法。代码中凡用到 JDK 11+ 的新关键字/新语法，**必须就地写注释说明它的作用**，不要让用户靠猜。
- 常见需要注释的语法（本项目 JDK 21 编译，均可使用）：
  - `var` 局部变量类型推断（JDK 10）
  - 文本块 `"""..."""`（JDK 15），多行字符串免转义/免拼接
  - `instanceof Type name` 模式匹配（JDK 16），判断类型同时绑定变量，免强转
  - `record` 记录类（JDK 16），自动生成构造器、访问器、equals/hashCode/toString，用于只读 DTO / 配置绑定
  - `sealed interface ... permits ...` 密封类型（JDK 17），限定只允许列出的子类实现
  - `switch` 表达式 / 箭头 case（JDK 14）、`case Type t ->` 模式匹配（JDK 21）
  - `List.of()/Map.of()`（JDK 9）、`Optional.orElseThrow()` 无参（JDK 10）、`String.isBlank()/strip()`（JDK 11）等新 API，必要时同样注释
- 注释写法：一句话讲清「这是什么语法 + 在这里起什么作用」，不写教科书式长文。
- 存量代码已用到：`record`、`sealed/permits`、文本块、`instanceof` 模式匹配、三元表达式里的模式变量；后续改动不要删这些注释。

## 6. 关键决策速查

- 问答主链路统一走 `RetrievalAugmentationAdvisor`；空召回拒答用自定义 `QueryAugmenter` 抛 `EmptyRetrievalException`，不调用模型。
- 流式接口 `GET /api/ask/stream`，事件契约 `citations → delta* → done / refusal / failed`；响应必须 UTF-8。
- 当前模型：LLM `qwen3.7-flash`、Embedding `qwen3.7-text-embedding-flash`（1024 维）。**Embedding 配置键没有 `options` 层**：是 `spring.ai.dashscope.embedding.model` / `.dimensions`（写成 `embedding.options.model` 会静默用默认 v3）。`qwen3.7-flash` 在多模态白名单内，无需 `multi-model`；仅白名单外模型（如 `qwen4-35b-a3b`）才加 `spring.ai.dashscope.chat.options.multi-model=true`。
- 评测（M4）：题库 `eval/questions.json`，跑分 `mvn -B test -Dtest=RagEvalRunner`（类名不带 Test，默认 `mvn test` 不执行，避免误烧额度）；汇总追加 `test-result.md`，明细覆盖 `test-result-detail.md`。改 chunk/embedding 模型后先 `POST /api/index` 再评测。
- 重建索引前先清空旧向量，避免重复切片/新旧 embedding 混杂。
- 技术细节以 `AGENTS.md` 与 `.agents/skills/rag-demo-knowledge/SKILL.md` 为准，本节只做索引。
