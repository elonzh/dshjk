# SDK 使用指南

[English](sdk.md) | **中文**

`com.elonzh:dshjk` 是 DeepSeek Harness 的核心 JVM SDK（支持 Java 17+ 与 Kotlin 2.2.0+，无 Spring 依赖）。依赖坐标见 [README](../README.zh.md#添加依赖)，Spring 集成见 [Spring 文档](spring.zh.md)。

```mermaid
flowchart LR
  App["Java / Kotlin 应用"] --> Harness["DeepSeekHarness"]
  Harness --> Client["HarnessClient / HarnessSession"]
  Harness --> Cli["HarnessCli"]
  App --> Attachments["AttachmentStore"]
  Attachments --> Cli
  App --> Office["HarnessOffice（独立或绑定 Harness）"]
  Office --> Runtime
  Client --> Runtime["运行时进程层"]
  Cli --> Runtime
  Runtime --> SDK["dsh · SDK profile"]
  Runtime --> Command["dsh · 命令 profile"]
  Runtime --> Kit["dsoffice · LibreOffice Kit CLI"]
```

## 会话与核心操作

一个 `DeepSeekHarness` 实例共享同一个 `dsh --profile sdk` 子进程，可同时承载多个会话。Agent 循环、历史记录、工具执行与持久化均由原生运行时负责。

- `harness.run(input)`：每次创建新会话（ID 格式为 `session-<32位十六进制UUID>`）。
- `harness.session()` / `harness.session(id)`：创建或复用会话句柄，多次 `session.run(...)` 保持连续上下文。
- `harness.resumeSession(id)`：从原 `dshHome` 恢复历史会话（不恢复旧 shell/browser 子进程）。

高层 API 在首次调用时自动初始化运行时；如需直接调用底层 JSON-RPC，可通过 `harness.client`：

| 原生方法 | Java / Kotlin API | 说明 |
| --- | --- | --- |
| `initialize` | `HarnessClient.initialize` | 握手并校验服务端标识 |
| `session/prompt` | `prompt` | 直接入队输入（绕过斜杠命令路由） |
| `session/query` | `query` | 发送普通输入或原生斜杠命令 |
| `session/resume` | `resumeSession` | 恢复已持久化会话 |
| `session/wait` | `waitForSession` | 等待会话及其子 Agent 变为 idle |
| `session/working-directory/get` | `getWorkingDirectory` | 获取当前工作目录 |
| `session/working-directory/set` | `setWorkingDirectory` | 切换当前工作目录 |
| `shutdown` | `shutdown` | 优雅关闭协议（`close` 同时回收子进程） |

可通过 `HarnessClient.request(SdkRequestMethod, ...)` 或字符串重载调用扩展方法。常见异常：`RpcException`（远端错误码与 data）、`ProtocolException`（协议字段异常）、`RequestTimeoutException`（本地超时）、`TransportClosedException`（进程关闭，附带 stderr 尾部）。

## 发送输入与原生命令

`session.run(...)` 与 `session.runStreaming(...)` 均支持纯文本或 `List<ContentBlock>`（文本、base64 图片、持久化图片/文件引用等）：

```kotlin
val input = listOf(
    ContentBlock.Text("分析这张图"),
    ContentBlock.EncodedImage(base64, ImageMediaType.IMAGE_PNG, "screenshot.png"),
)
val result = session.run(input)
```

- **`runStreaming(input, observer)`**：边收边处理通知，仅返回摘要 `RunSummary`（`sessionId`、`finalResponse`、`finishReason`），适合流式场景。
- **`run(input, observer)`**：除流式回调外，额外在 `RunResult` 中保留本次事件与原生通知列表（不含瞬态流式增量）。
- **原生命令**：以 `/` 开头的输入（如 `/permission`、`/compact`、`/plan`、`/goal`）由运行时直接处理，SDK 会等待对应命令生命周期结束。
- **并发**：支持多 Session 或同 Session 并发调用，每次调用拥有独立订阅；observer 抛出异常只中止本次收集，不会回滚已提交给运行时的工作。

## 事件订阅

原生 SDK 推送持久化的 `session.event`（如工具调用、工具结果、每步结算后的 `assistant/message`）与 `session.status` 等通知。

### 实时 assistant 输出

启动 `sdk` 或 `sdk-minimal` 时，dshjk 默认挂载内置插件 `dshjk-assistant-stream`，在模型生成过程中实时推送 `start`、`end`、思考增量（`reasoning-delta`）和回复增量（`text-delta`），默认不含工具参数增量（`tool-call-delta`）。

在订阅或 `observer` 中通过 `AssistantStreamUpdate.from(notification)` 提取（非实时流通知返回 `null`）：
- 按 `sessionId` 和 `frame.attemptId` 归并预览；
- 收到 `assistant/message` 后用结算正文替换预览，遇到 `Abandoned` 时清理预览；
- 已结算的 `End` 帧携带 `seq`，可与对应的 `assistant/message` 或 `assistant/attempt` 关联。

可通过 `HarnessPatch.assistantStream(...)` 自定义分块或关闭插件：

```kotlin
// 仅推送正文增量
val textOnly = HarnessConfig(patches = listOf(
    HarnessPatch.assistantStream(true, setOf(AssistantStreamChunkKind.TEXT_DELTA)),
))

// 同时开启思考、正文与工具参数增量
val allChunks = HarnessConfig(patches = listOf(
    HarnessPatch.assistantStream(true, setOf(
        AssistantStreamChunkKind.REASONING_DELTA,
        AssistantStreamChunkKind.TEXT_DELTA,
        AssistantStreamChunkKind.TOOL_CALL_DELTA,
    )),
))

// 关闭实时流插件
val disabled = HarnessConfig(patches = listOf(HarnessPatch.assistantStream(false)))
```

在原始 patch 文件中，可通过插件 ID `dshjk-assistant-stream` 设置 `disabled: true` 或 `config.chunks`（可选 `text-delta`、`reasoning-delta`、`tool-call-delta`，默认 `["text-delta", "reasoning-delta"]`）。

以下是一次包含思考与正文回复的 JSON-RPC 2.0（NDJSON）数据流示例（`-->` 为 JVM 发往 `dsh` stdin，`<--` 为 `dsh` stdout 返回）：

```jsonc
// 1. 发送输入
--> {"jsonrpc":"2.0","id":"req_01","method":"session/query","params":{"sessionId":"session-8f3c...","contentBlocks":[{"type":"text","text":"20 加 22 等于多少？"}]}}

// 2. 入队与回合开始
<-- {"jsonrpc":"2.0","method":"session.event","params":{"sessionId":"session-8f3c...","event":{"type":"agent/inbox/spliced","seq":1,"time":1796277000000,"data":{"target":"next-turn","start":0,"inserted":[{"id":"msg_1","role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"20 加 22 等于多少？"}]}]}}}}
<-- {"jsonrpc":"2.0","id":"req_01","result":{"kind":"prompt","messageId":"msg_1"}}
<-- {"jsonrpc":"2.0","method":"session.status","params":{"sessionId":"session-8f3c...","status":"running"}}
<-- {"jsonrpc":"2.0","method":"session.event","params":{"sessionId":"session-8f3c...","event":{"type":"turn/start","seq":2,"time":1796277000010,"data":{"turn":1}}}}

// 3. 实时思考与正文增量（默认不含 tool-call-delta）
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"start","attemptId":"att_1","revision":1,"turn":1,"step":1}}}
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"chunk","attemptId":"att_1","revision":1,"index":0,"time":1796277000120,"chunk":{"type":"reasoning-delta","index":0,"text":"先计算 20 + 22，结果为 42。"}}}}
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"chunk","attemptId":"att_1","revision":1,"index":1,"time":1796277000350,"chunk":{"type":"text-delta","index":1,"text":"结果是 "}}}}
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"chunk","attemptId":"att_1","revision":1,"index":2,"time":1796277000430,"chunk":{"type":"text-delta","index":1,"text":"42。"}}}}

// 4. 模型步骤结算：官方推送 assistant/message（seq=3），随后插件推送 end(committed, seq=3)
<-- {"jsonrpc":"2.0","method":"session.event","params":{"sessionId":"session-8f3c...","event":{"type":"assistant/message","seq":3,"time":1796277000500,"data":{"turn":1,"step":1,"stream":[],"message":{"id":"ast_1","role":"assistant","source":{"kind":"model"},"content":[{"type":"reasoning","text":"先计算 20 + 22，结果为 42。"},{"type":"text","text":"结果是 42。"}]}}}}}
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"end","attemptId":"att_1","revision":1,"index":3,"outcome":{"kind":"committed","eventType":"assistant/message","seq":3}}}}

// 5. 回合结束，进入 idle
<-- {"jsonrpc":"2.0","method":"session.event","params":{"sessionId":"session-8f3c...","event":{"type":"turn/end","seq":4,"time":1796277000510,"data":{"turn":1,"reason":{"kind":"completed"}}}}}
<-- {"jsonrpc":"2.0","method":"session.status","params":{"sessionId":"session-8f3c...","status":"idle"}}
```

### 消费通知与类型模型

`HarnessNotification` 对齐官方 6 个内置通知（`Event`、`Status`、`QueryCompleted`、`SubagentStarted`、`SubagentFinished`、`QuestionCancelled`），未知或扩展通知落入 `Extension(name, params)`。

`SessionEvent.data` 为 sealed 类型 `SessionEventData`，覆盖全部内置事件载荷，同时保留完整原始 JSON（`event.raw`）；插件自定义事件可通过 `SessionEventData.Extension` 或 `event.decodeData(serializer)` 读取。可扩展的协议枚举均提供 `.wireName`。

```kotlin
val subscription = harness.client.subscribe(session.id) // 自动包含该会话及其子 Agent
try {
    subscription.events.collect { notification ->
        if (notification is HarnessNotification.Event) {
            when (val data = notification.event.data) {
                is SessionEventData.ToolCalled -> println(data.name)
                is SessionEventData.TurnEnded -> println(data.reason.kind.wireName)
                else -> Unit
            }
        }
    }
} finally {
    subscription.close()
}
```

- **Java 消费**：调用 `subscription.events().subscribe(Flow.Subscriber)` 或阻塞方法 `subscription.next()`。每个订阅对应一个消费者，用完记得关闭。
- **缓冲与背压**：每个订阅独立缓冲（默认 8192 条原生通知）。实时流帧共享 FIFO 顺序但有独立配额（上限 256），满时仅丢弃瞬态帧，不会挤占原生事件；原生缓冲满时仅对该订阅抛出 `SlowConsumerException`。
- **完整示例**：参见 [Kotlin 示例](../examples/kotlin/src/main/kotlin/example/KotlinExample.kt) 和 [Java 示例](../examples/java/src/main/java/example/JavaExample.java)。

## 审批与用户问题

在 `HarnessConfig` 中注册回调后，高层初始化会自动声明对应 capability；未注册时交由运行时默认策略处理。

```kotlin
val config = HarnessConfig(
    approvalHandler = ApprovalHandler { request, cancellation ->
        // 展示 request.toolName 与 reason；仅用户明确同意时返回 ALLOWED_ONCE
        ApprovalResult(ApprovalOutcome.REJECTED)
    },
    userQuestionHandler = UserQuestionHandler { request, cancellation ->
        UserQuestionResult.Answer(listOf(AnswerItem(request.questions.single().id, listOf("CSV"))))
    },
)
```

- Java 使用 `HarnessConfig.builder()` 的同名方法与相同接口；取消用户提问返回 `UserQuestionResult.Cancelled.INSTANCE`。
- 回调在独立工作线程执行，可并发、也可嵌套调用 SDK；收到取消或连接关闭时，`cancellation.isCancelled` 置位并中断回调线程。

## 配置与资源生命周期

| 配置 | 默认值 / 说明 |
| --- | --- |
| `dshHome` | 省略时由运行时按 `DSH_HOME` → `~/.dsh` 自动发现 |
| `runtime` | 显式命令优先，其次[随包运行时](../README.zh.md#随应用交付-dsh)，最后 PATH 上的 `dsh` |
| `profile` | `sdk` |
| `patches` / `patchFiles` | 空；内联类型化 patch，以及随后应用的原始 patch 文件 |
| `cwd` / `processCwd` | JVM 当前目录 / 同 `cwd`；分别为 Agent 工作目录与子进程目录 |
| `environment` / `inheritEnvironment` | 空 / `true`；为 `false` 时不继承父进程环境 |
| `provider` / `model` | `deepseek-official` / `deepseek-v4-flash` |
| `reasoningEffort` / `maxTokens` | 留空，使用适配器默认 |
| `initializeTimeout` | `30s` |
| `requestTimeout` | 默认不限时（仅限制单次 RPC 往返，不影响后续 Agent 运行） |
| `shutdownTimeout` / `eofGrace` / `terminateGrace` | `1s` / `6s` / `3s` |
| `notificationBufferCapacity` | `8192`（每个订阅独立） |

所有超时使用 `java.time.Duration`。用完后调用 `closeAsync()`（Kotlin）或 `close()` / `try-with-resources`（Java）：SDK 会先尝试优雅 `shutdown`，超时后自动回收整个子进程树并清理临时生成的 patch 文件。关闭是幂等且不可重启的。

## 数据类 patch 与供应商配置

无需手写 YAML，可直接用类型化数据类配置自定义模型供应商、MCP 服务或插件开关：

```kotlin
val config = HarnessConfig(
    provider = "gateway",
    model = "my-model",
    environment = mapOf("GATEWAY_API_KEY" to requireNotNull(System.getenv("GATEWAY_API_KEY"))),
    patches = listOf(
        HarnessPatch.providers(mapOf(
            "gateway" to LlmProviderConfig(
                api = LlmApi.OPENAI_COMPLETIONS, // 也支持 OPENAI_RESPONSES / ANTHROPIC_MESSAGES
                baseUrl = URI.create("https://gateway.example/v1"),
                apiKeyEnv = "GATEWAY_API_KEY",
                models = listOf(LlmModelConfig("my-model", contextWindow = 131072, maxTokens = 8192)),
            ),
        )),
        HarnessPatch.mcpServers(mapOf(
            "external" to McpServerConfig(URI.create("http://127.0.0.1:8080/mcp")),
        )),
        HarnessPatch(id = "terminal-bash", disabled = true),
    ),
)
```

- `apiKeyEnv` 只传环境变量名，不要把密钥明文写进 patch。
- 默认 `sdk` profile 已有 `llm-pi-ai`，`sdk-minimal` 需传入 `insertAdapter = true`。
- 如需叠加已有 YAML/JSON 文件，传给 `patchFiles`；它们在内联 `patches` 之后应用，优先级更高。

## DSH 命令与附件

### 运行任意 CLI profile

`harness.cli.execute(ProfileInvocation(...))` 复用当前运行时、环境变量与 `DSH_HOME`，以独立进程执行指定 profile（默认捕获最多 1 MiB UTF-8 stdout/stderr，超时 30 秒，支持 `input` / `output` 文件重定向）：

```kotlin
val result = harness.cli.execute(ProfileInvocation("headless", listOf("--help")))
check(result.exitCode == 0) { result.stderr }
println(result.stdout)
```

### 存取原生附件

在 `sdk` 或 `sdk-minimal` 下可通过 `AttachmentStore(harness)` 存取图片与普通文件，并将返回的引用直接传给模型（也支持传入 `InputStream` 流式上传，以及通过 `openImage` / `openFile` 流式下载）：

```kotlin
DeepSeekHarness(HarnessConfig(dshHome = Path.of("/data/dsh"))).use { harness ->
    val attachments = AttachmentStore(harness)
    val image = attachments.saveImage(Path.of("screenshot.png"), ImageMediaType.IMAGE_PNG)
    val file = attachments.saveFile(Path.of("data.csv"))
    harness.run(listOf(
        ContentBlock.Text("分析这些附件"),
        ContentBlock.Image(image),
        ContentBlock.File(file),
    ))
    attachments.readFile(file, Path.of("download.csv"))
}
```

在 HTTP 场景中，可直接流式上传和响应下载（流关闭时自动清理临时文件）：

```java
// 上传
try (var input = part.getInputStream()) {
    return attachments.saveFile(input, part.getSubmittedFileName());
}

// 按已鉴权记录下载（找不到时抛 AttachmentException，code = ATTACHMENT_NOT_FOUND）
try (var stream = attachments.openFile(attachmentId, fileLookup)) {
    response.setContentType("application/octet-stream");
    response.setContentLengthLong(stream.getAttachment().getBytes());
    stream.transferTo(response.getOutputStream());
}
```

## 本地 Office 操作

`HarnessOffice` 封装本地 LibreOffice Kit（`dsoffice`），用于能力检测、格式转换、工作簿公式重算和 PNG 渲染，无需启动 Agent 会话。既可**脱离 `dsh` 独立使用**（`HarnessOffice()`），也可绑定已有 `DeepSeekHarness`（`HarnessOffice(harness)`）共享配置与缓存。

```kotlin
HarnessOffice().use { office ->
    val caps = office.capabilities()
    val pdf = office.convert(Path.of("report.doc"), Path.of("report.pdf"))
    val csv = office.convert(Path.of("budget.xlsx"), Path.of("summary.csv"), sheet = "Summary")
    val book = office.recalculate(Path.of("budget.xls"), Path.of("budget.xlsx"))
    val images = office.renderImages(
        book.outputPath,
        Path.of("budget-preview"),
        OfficeRenderOptions(sheet = "Summary", range = "A1:D20", dpi = 144, maxPages = 10),
        OfficeOptions(timeout = Duration.ofSeconds(60), fontDirectories = listOf(Path.of("/usr/share/fonts"))),
    )
}
```

- **支持的操作**：
  - `capabilities()`：返回后端类型（`native` / `wasm`）及支持的转换矩阵；
  - `convert(...)`：支持 `doc/docx/odt` → `pdf/docx/odt/txt`、`xls/xlsx/ods` → `pdf/xlsx/ods/csv`、`ppt/pptx/odp` → `pdf/pptx/odp`；
  - `recalculate(...)`：重算工作簿公式（`xls/xlsx/ods` → `xlsx/ods`）；
  - `renderImages(...)`：渲染 Office/PDF 为 PNG 并生成 `manifest.json`，支持按页码（`pages`）或表格区域（`sheet` / `range`）过滤。
- **输出与超时**：输出写入新路径（绝不覆盖已有文件），默认超时 2 分钟；转换或校验失败抛出 `OfficeException`（含原生错误码与退出码）。
- **运行时查找顺序**：显式 `command` → `DSH_OFFICE_SIDECAR` 目录 → 随包运行时缓存（绑定 `dshjk-runtime` 时可调用一次 `office.downloadRuntime()` 拉取）→ 本地 PATH / npm 中的 `dsoffice`。

### 构建离线 Office 容器镜像

Linux 容器内 LibreOffice Kit 使用 WASM 引擎，依赖系统字体（缺少可用字体会报 `unavailable`）。构建阶段预装 Node 与 `@deepseek-ai/libreoffice-kit@0.2.3` 到 `/opt/office`，设置 `DSH_OFFICE_SIDECAR=/opt/office` 即可完全离线运行：

```dockerfile
FROM node:24.17.0-bookworm-slim AS office

RUN install -D /usr/local/bin/node /opt/office/node/bin/node \
 && npm install --prefix /opt/office \
      --omit=dev --include=optional --no-audit --no-fund \
      @deepseek-ai/libreoffice-kit@0.2.3

FROM eclipse-temurin:21-jre-noble

RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
      libatomic1 fonts-liberation fonts-crosextra-carlito fonts-crosextra-caladea fonts-noto-cjk \
 && rm -rf /var/lib/apt/lists/*

COPY --from=office /opt/office/ /opt/office/
ENV DSH_OFFICE_SIDECAR=/opt/office

WORKDIR /app
COPY app.jar /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

## 兼容与验证边界

- **验证基线**：`@deepseek-ai/dsh@0.2.2-rc.5`（[上游发布说明](https://github.com/deepseek-ai/deepseek-harness/releases/tag/dsh-v0.2.2-rc.5)）与 `@deepseek-ai/libreoffice-kit@0.2.3`，支持 JDK 17 / 21、Kotlin 2.2.0+。
- **版本替换**：可通过 `HarnessConfig.runtime` 或 `OfficeConfig.command` 指定其他运行时版本。
- **测试覆盖**：自动化测试基于真实未修改 `dsh` CLI、本地 HTTP 模型夹具与真实 Spring AI MCP Server 验证核心协议、实时流、审批/提问、附件与 Office 操作；生产云模型及特定平台工具请在目标环境验证。
