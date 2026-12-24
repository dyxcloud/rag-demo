# RAG 评测结果

## 说明

- 题库：`eval/questions.json`（28 题：20 基础事实 + 2 跨段综合 hard + 4 近邻负例 + 2 远距负例；可答 22 含 hard 2，不可答 6）
- 脚本：`src/test/java/com/example/ragdemo/eval/RagEvalRunner.java`（类名不以 Test 结尾，默认 `mvn test` 不会触发，避免误烧额度）
- 运行方式（在项目根目录、已配置 `DASHSCOPE_API_KEY` 的终端或 IDEA 里）：

```powershell
mvn -B test -Dtest=RagEvalRunner
# 可选：给这次实验起个备注，写进最后一行
mvn -B test -Dtest=RagEvalRunner -Deval.note="chunk400 topk4 thr0.45"
```

- 每次运行会：
  1. 逐题调用内置完整问答链路 `RagService.ask()`（检索 + 拼提示词 + 调 LLM），在控制台打印逐题结果与汇总；
  2. 把逐题明细覆盖写入 `test-result-detail.md`（最近一次运行）；
  3. 在下方「汇总结果」表末尾追加一行。
- 调参方式：改 `src/main/resources/application.yml` 里的 `rag.top-k` / `rag.similarity-threshold` 后直接重跑。
  改 `chunk-size` / `chunk-overlap` / embedding 模型后必须先重建索引（启动应用后执行 `POST /api/index`），否则向量库里还是旧切片/旧向量。
- 前提：当前 `data/vector-store.json` 必须是用当前 embedding 模型（`qwen3.7-text-embedding-flash`）和新 `docs/` 建出来的；旧模型/旧语料建的库结果不可信。

## 指标口径

| 指标 | 定义 | 适用题目 |
|---|---|---|
| 检索命中率 | 命中的 `citations` 中至少一条 `source` 属于 `expectedSources` 的比例 | 可答题（含 hard） |
| 要点覆盖率 | `mustInclude` 中每组的同义词至少命中一个，记为该组命中；命中组数 ÷ 总组数的平均值（匹配前会去空白/标点/Markdown 符号、统一全半角） | 可答题 |
| 答对率 | 未拒答 且 要点覆盖率 = 100% 的比例 | 可答题 |
| 引用支撑率 | 返回的 `citations` 中 `source` 属于 `expectedSources` 的比例（取平均） | 可答题 |
| 拒答正确率 | 被拒答（`hitCount=0` 空召回，或回答出现「未找到/未提及/无法确认」等拒答话术）的比例 | 不可答题 |
| 误拒率 | 被拒答的比例（越低越好） | 可答题 |
| 平均耗时 | 单题 `RagService.ask()` 的平均墙钟毫秒数（含真实 LLM 调用，会波动） | 全部 |

> 注意：hard 题计入上表全部指标（用于看上限）；做取舍时可按 `test-result-detail.md` 里的 `type` 列单独看 `fact` 题的指标。

## 语料快照

- 版本：`docs-2026-12-24`
- 位置：`docs/`（16 个文件，约 1.07MB）：md × 8、xlsx × 3、docx / pdf / html 各 1
- 说明：本表每行的指标只对应当行记录的语料版本，跨版本的分数不能直接比较

## 汇总结果

> 由 `RagEvalRunner` 自动追加，一行 = 一次完整运行。

| 时间 | 语料版本 | topK | 阈值 | chunkSize | overlap | 向量模型 | LLM | 题量 | 检索命中率 | 要点覆盖率 | 答对率 | 引用支撑率 | 拒答正确率 | 误拒率 | 平均耗时ms | 备注 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
