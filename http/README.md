# HTTP 调试文件（IntelliJ IDEA HTTP Client）

直接用 IDEA 打开 `.http` 文件即可，**不需要装插件**（IDEA 内置支持，Ultimate 和 Community 都可以）。
VS Code 用户可装 `REST Client` 扩展，语法基本兼容。

## 怎么用

1. **先选环境**：打开任意 `.http` 文件，编辑器右上角有个环境下拉框，选 `dev`。
   变量定义在 [http-client.env.json](http-client.env.json)：

   ```json
   { "dev": { "host": "http://localhost:8080" } }
   ```

2. **点击请求左侧的 ▶ 绿色箭头**发送单个请求；也可以用顶部的「Run All」。

3. **先跑建库，再跑问答**。向量库是空的时，所有提问都会返回「资料中未找到相关信息」——这不是 bug。

## 文件说明

| 文件 | 内容 |
|---|---|
| [index.http](index.http) | 建库 / 重建索引，建完自动冒烟问一次 |
| [ask.http](ask.http) | 8 个同步问答用例：正常答、跨段落推理、另一篇文档、**拒答验证**、缺参、空参、中文标点、长问句 |
| [ask-stream.http](ask-stream.http) | 4 个 SSE 流式用例：正常流、空召回拒答、空参、缺参 |
| [http-client.env.json](http-client.env.json) | 环境变量，`dev` / `docker` 两套 |

## 断言脚本

每个请求下面那段 `> {% ... %}` 是**响应处理脚本**，请求发完会自动跑，测试结果会显示在「Tests」标签页里：

```
✓ 返回 200
✓ 命中片段数 > 0
回答：根据资料，正式员工入职满12个月后享有带薪年假……
命中 2 个片段：
  [1] employee-handbook.md#1  score=0.8231
  [2] employee-handbook.md#2  score=0.6104
```

这比肉眼看 JSON 高效得多，也是后面做自动化评测的雏形。

## 两个容易踩的坑

**1. 中文不要手动 URL 编码**
`GET {{host}}/api/ask?q=年假有几天` 这样写就行，IDEA 会自动编码。
反过来，**用 curl 在命令行里直接敲中文会得到 Tomcat 的 400 页面**，那是 shell 没做编码，不是接口的问题：

```powershell
# 错的（会 400）
curl "http://localhost:8080/api/ask?q=年假有几天"
# 对的
curl "http://localhost:8080/api/ask?q=%E5%B9%B4%E5%81%87%E6%9C%89%E5%87%A0%E5%A4%A9"
```

**2. 改了 Java 代码要重启**
`.http` 文件只是发请求，不会热加载后端。改完 `RagService` 记得重启应用再点发送。

## 顺带说一句

这些 `.http` 文件建议提交到 Git —— 它们是**可执行的接口文档**，比 Swagger 更轻量，新人拉下代码就能直接验证环境是否跑通。
