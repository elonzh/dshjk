# SDK Guide

**English** | [中文](sdk.zh.md)

`com.elonzh:dshjk` is the core JVM SDK for DeepSeek Harness (Java 17+ and Kotlin 2.2.0+, no Spring dependencies). See the [README](../README.md#add-the-dependency) for Maven/Gradle coordinates and the [Spring guide](spring.md) for Spring Boot / Spring AI integration.

```mermaid
flowchart LR
  App["Java / Kotlin application"] --> Harness["DeepSeekHarness"]
  Harness --> Client["HarnessClient / HarnessSession"]
  Harness --> Cli["HarnessCli"]
  App --> Attachments["AttachmentStore"]
  Attachments --> Cli
  App --> Office["HarnessOffice (standalone or harness-bound)"]
  Office --> Runtime
  Client --> Runtime["Shared process layer"]
  Cli --> Runtime
  Runtime --> SDK["dsh · SDK profile"]
  Runtime --> Command["dsh · command profile"]
  Runtime --> Kit["dsoffice · LibreOffice Kit CLI"]
```

## Sessions and core operations

One `DeepSeekHarness` shares a single `dsh --profile sdk` child process across multiple concurrent sessions. The native runtime owns the agent loop, session history, tools, and persistence.

- `harness.run(input)`: starts a fresh session (`session-<32 hex UUID digits>`).
- `harness.session()` / `harness.session(id)`: creates or reuses a session handle across multiple turns.
- `harness.resumeSession(id)`: restores a persisted session from the original `dshHome` (does not restore previous shell/browser subprocesses).

High-level methods initialize the runtime automatically on first use. For low-level JSON-RPC control, use `harness.client`:

| Native method | Java / Kotlin API | Behavior |
| --- | --- | --- |
| `initialize` | `HarnessClient.initialize` | Performs handshake and checks server identity |
| `session/prompt` | `prompt` | Queues input directly (bypasses slash-command routing) |
| `session/query` | `query` | Sends ordinary input or native slash commands |
| `session/resume` | `resumeSession` | Restores a persisted session |
| `session/wait` | `waitForSession` | Waits for a session and its subagents to become idle |
| `session/working-directory/get` | `getWorkingDirectory` | Gets the effective working directory |
| `session/working-directory/set` | `setWorkingDirectory` | Changes the effective working directory |
| `shutdown` | `shutdown` | Graceful protocol shutdown (`close` also reaps the process) |

Use `HarnessClient.request(SdkRequestMethod, ...)` or the string overload for extension methods. Key exceptions: `RpcException` (remote code/data), `ProtocolException` (invalid protocol payload), `RequestTimeoutException` (local wait timeout), and `TransportClosedException` (process closed, includes stderr tail).

## Sending input and native commands

`session.run(...)` and `session.runStreaming(...)` accept plain text or `List<ContentBlock>` (text, base64 images, persisted image/file references, etc.):

```kotlin
val input = listOf(
    ContentBlock.Text("Analyze this image"),
    ContentBlock.EncodedImage(base64, ImageMediaType.IMAGE_PNG, "screenshot.png"),
)
val result = session.run(input)
```

- **`runStreaming(input, observer)`**: delivers notifications as they arrive and returns a lightweight `RunSummary` (`sessionId`, `finalResponse`, `finishReason`).
- **`run(input, observer)`**: additionally retains the turn's events and native notifications in `RunResult` (excluding transient stream deltas).
- **Native commands**: slash commands (`/permission`, `/compact`, `/plan`, `/goal`, etc.) are routed natively and waited through command completion.
- **Concurrency**: calls across different sessions or on the same session can overlap, each with its own subscription. Throwing from an observer stops collection without rolling back runtime work.

## Event subscriptions

The native SDK emits durable `session.event` records (tool calls, tool results, settled `assistant/message` per model step) and `session.status` notifications.

### Live assistant output

When launching `sdk` or `sdk-minimal`, dshjk enables its bundled `dshjk-assistant-stream` plugin by default. It streams `start`, `end`, thinking deltas (`reasoning-delta`), and reply deltas (`text-delta`) as `dshjk.assistant-stream` extension notifications, excluding `tool-call-delta` by default.

Decode live frames in any subscription or observer via `AssistantStreamUpdate.from(notification)` (returns `null` for other notifications):
- Group previews by `sessionId` and `frame.attemptId`.
- Replace previews with settled text on `assistant/message`, and clear them on `Abandoned`.
- Committed `End` frames carry `seq` matching the durable `assistant/message` or `assistant/attempt` event.

Customize chunk types or disable the plugin via `HarnessPatch.assistantStream(...)`:

```kotlin
// Reply text deltas only
val textOnly = HarnessConfig(patches = listOf(
    HarnessPatch.assistantStream(true, setOf(AssistantStreamChunkKind.TEXT_DELTA)),
))

// Thinking, reply, and tool-call argument deltas
val allChunks = HarnessConfig(patches = listOf(
    HarnessPatch.assistantStream(true, setOf(
        AssistantStreamChunkKind.REASONING_DELTA,
        AssistantStreamChunkKind.TEXT_DELTA,
        AssistantStreamChunkKind.TOOL_CALL_DELTA,
    )),
))

// Disable live streaming
val disabled = HarnessConfig(patches = listOf(HarnessPatch.assistantStream(false)))
```

In raw patch files, target plugin ID `dshjk-assistant-stream` with `disabled: true` or `config.chunks` (`text-delta`, `reasoning-delta`, `tool-call-delta`; default: `["text-delta", "reasoning-delta"]`).

Example JSON-RPC 2.0 (NDJSON) wire stream for a single turn with thinking and reply text (`-->` JVM to `dsh` stdin, `<--` `dsh` stdout to JVM):

```jsonc
// 1. Send prompt
--> {"jsonrpc":"2.0","id":"req_01","method":"session/query","params":{"sessionId":"session-8f3c...","contentBlocks":[{"type":"text","text":"What is 20 + 22?"}]}}

// 2. Queue receipt and turn start
<-- {"jsonrpc":"2.0","method":"session.event","params":{"sessionId":"session-8f3c...","event":{"type":"agent/inbox/spliced","seq":1,"time":1796277000000,"data":{"target":"next-turn","start":0,"inserted":[{"id":"msg_1","role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"What is 20 + 22?"}]}]}}}}
<-- {"jsonrpc":"2.0","id":"req_01","result":{"kind":"prompt","messageId":"msg_1"}}
<-- {"jsonrpc":"2.0","method":"session.status","params":{"sessionId":"session-8f3c...","status":"running"}}
<-- {"jsonrpc":"2.0","method":"session.event","params":{"sessionId":"session-8f3c...","event":{"type":"turn/start","seq":2,"time":1796277000010,"data":{"turn":1}}}}

// 3. Live thinking and reply deltas (tool-call-delta excluded by default)
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"start","attemptId":"att_1","revision":1,"turn":1,"step":1}}}
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"chunk","attemptId":"att_1","revision":1,"index":0,"time":1796277000120,"chunk":{"type":"reasoning-delta","index":0,"text":"20 + 22 equals 42."}}}}
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"chunk","attemptId":"att_1","revision":1,"index":1,"time":1796277000350,"chunk":{"type":"text-delta","index":1,"text":"The answer is "}}}}
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"chunk","attemptId":"att_1","revision":1,"index":2,"time":1796277000430,"chunk":{"type":"text-delta","index":1,"text":"42."}}}}

// 4. Step settlement: durable assistant/message (seq=3) followed by committed end frame
<-- {"jsonrpc":"2.0","method":"session.event","params":{"sessionId":"session-8f3c...","event":{"type":"assistant/message","seq":3,"time":1796277000500,"data":{"turn":1,"step":1,"stream":[],"message":{"id":"ast_1","role":"assistant","source":{"kind":"model"},"content":[{"type":"reasoning","text":"20 + 22 equals 42."},{"type":"text","text":"The answer is 42."}]}}}}}
<-- {"jsonrpc":"2.0","method":"dshjk.assistant-stream","params":{"sessionId":"session-8f3c...","frame":{"type":"end","attemptId":"att_1","revision":1,"index":3,"outcome":{"kind":"committed","eventType":"assistant/message","seq":3}}}}

// 5. Turn end and idle status
<-- {"jsonrpc":"2.0","method":"session.event","params":{"sessionId":"session-8f3c...","event":{"type":"turn/end","seq":4,"time":1796277000510,"data":{"turn":1,"reason":{"kind":"completed"}}}}}
<-- {"jsonrpc":"2.0","method":"session.status","params":{"sessionId":"session-8f3c...","status":"idle"}}
```

### Consuming notifications and types

`HarnessNotification` mirrors the six built-in SDK notifications (`Event`, `Status`, `QueryCompleted`, `SubagentStarted`, `SubagentFinished`, `QuestionCancelled`), with `Extension(name, params)` for custom or future notifications.

`SessionEvent.data` is a sealed `SessionEventData` covering all built-in event payloads, while `event.raw` preserves the full JSON envelope. Plugin events are exposed through `SessionEventData.Extension` or `event.decodeData(serializer)`. Extensible wire names provide `.wireName`.

```kotlin
val subscription = harness.client.subscribe(session.id) // Includes root session and subagents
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

- **Java consumption**: use `subscription.events().subscribe(Flow.Subscriber)` or blocking `subscription.next()`. Use one consumer per subscription and close it when done.
- **Buffering and backpressure**: each subscription has an independent buffer (default 8,192 native notifications). Live stream frames share FIFO order with a separate quota (up to 256) that drops excess transient frames without evicting durable events; overflowing the native quota raises `SlowConsumerException` on that subscription only.
- **Full examples**: see the [Kotlin example](../examples/kotlin/src/main/kotlin/example/KotlinExample.kt) and [Java example](../examples/java/src/main/java/example/JavaExample.java).

## Approvals and user questions

Register callbacks in `HarnessConfig`; high-level initialization advertises their capabilities automatically. When omitted, the runtime's native policy stays in control.

```kotlin
val config = HarnessConfig(
    approvalHandler = ApprovalHandler { request, cancellation ->
        // Present request.toolName and reason; return ALLOWED_ONCE only after explicit approval
        ApprovalResult(ApprovalOutcome.REJECTED)
    },
    userQuestionHandler = UserQuestionHandler { request, cancellation ->
        UserQuestionResult.Answer(listOf(AnswerItem(request.questions.single().id, listOf("CSV"))))
    },
)
```

- In Java, use the same builder methods and functional interfaces; cancel a question with `UserQuestionResult.Cancelled.INSTANCE`.
- Callbacks run concurrently on worker threads and can issue nested SDK requests. Runtime cancellation or shutdown sets `cancellation.isCancelled` and interrupts the callback thread.

## Configuration and lifecycle

| Setting | Default / purpose |
| --- | --- |
| `dshHome` | Optional; discovered via `DSH_HOME` → `~/.dsh` when omitted |
| `runtime` | Explicit command first, then the [bundled runtime](../README.md#bundle-dsh-with-your-application), then `dsh` on PATH |
| `profile` | `sdk` |
| `patches` / `patchFiles` | Empty; inline typed patches followed by raw patch files |
| `cwd` / `processCwd` | JVM working directory / same as `cwd`; agent workspace and child process directory |
| `environment` / `inheritEnvironment` | Empty / `true`; `false` disables inheriting parent env vars |
| `provider` / `model` | `deepseek-official` / `deepseek-v4-flash` |
| `reasoningEffort` / `maxTokens` | Unset (adapter defaults) |
| `initializeTimeout` | `30s` |
| `requestTimeout` | Unbounded by default (bounds RPC round-trip only, not agent turn duration) |
| `shutdownTimeout` / `eofGrace` / `terminateGrace` | `1s` / `6s` / `3s` |
| `notificationBufferCapacity` | `8192` per subscription |

All timeouts use `java.time.Duration`. Close every harness with `closeAsync()` (Kotlin) or `close()` / try-with-resources (Java): the SDK attempts graceful `shutdown`, reaps any remaining descendant processes, and removes generated patch files. Closing is idempotent and terminal.

## Typed patches and provider configuration

Configure custom model providers, MCP servers, or plugin overrides directly in Kotlin/Java without writing YAML files:

```kotlin
val config = HarnessConfig(
    provider = "gateway",
    model = "my-model",
    environment = mapOf("GATEWAY_API_KEY" to requireNotNull(System.getenv("GATEWAY_API_KEY"))),
    patches = listOf(
        HarnessPatch.providers(mapOf(
            "gateway" to LlmProviderConfig(
                api = LlmApi.OPENAI_COMPLETIONS, // Also OPENAI_RESPONSES / ANTHROPIC_MESSAGES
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

- Pass only the environment variable name in `apiKeyEnv`; keep secrets out of patch payloads.
- The default `sdk` profile already includes `llm-pi-ai`; pass `insertAdapter = true` for `sdk-minimal`.
- Existing YAML/JSON files passed via `patchFiles` run after inline `patches` and can override them.

## DSH commands and attachments

### Running CLI profiles

`harness.cli.execute(ProfileInvocation(...))` reuses the runtime, environment, and `DSH_HOME` to run any DSH profile in a dedicated process (captures up to 1 MiB UTF-8 stdout/stderr, 30s default timeout, supports `input` / `output` file redirection):

```kotlin
val result = harness.cli.execute(ProfileInvocation("headless", listOf("--help")))
check(result.exitCode == 0) { result.stderr }
println(result.stdout)
```

### Storing and reading attachments

Create `AttachmentStore(harness)` on `sdk` or `sdk-minimal` to store images and files and pass native references to the model (also supports `InputStream` uploads and streaming `openImage` / `openFile` downloads):

```kotlin
DeepSeekHarness(HarnessConfig(dshHome = Path.of("/data/dsh"))).use { harness ->
    val attachments = AttachmentStore(harness)
    val image = attachments.saveImage(Path.of("screenshot.png"), ImageMediaType.IMAGE_PNG)
    val file = attachments.saveFile(Path.of("data.csv"))
    harness.run(listOf(
        ContentBlock.Text("Inspect these attachments"),
        ContentBlock.Image(image),
        ContentBlock.File(file),
    ))
    attachments.readFile(file, Path.of("download.csv"))
}
```

In HTTP handlers, stream uploads and downloads directly (closing the returned stream removes its temporary file):

```java
// Upload
try (var input = part.getInputStream()) {
    return attachments.saveFile(input, part.getSubmittedFileName());
}

// Authorized download (throws AttachmentException with code ATTACHMENT_NOT_FOUND when absent)
try (var stream = attachments.openFile(attachmentId, fileLookup)) {
    response.setContentType("application/octet-stream");
    response.setContentLengthLong(stream.getAttachment().getBytes());
    stream.transferTo(response.getOutputStream());
}
```

## Local Office operations

`HarnessOffice` wraps the local LibreOffice Kit (`dsoffice`) CLI for capability inspection, document conversion, workbook recalculation, and PNG rendering without starting an agent session. Use it **standalone** (`HarnessOffice()`) without `dsh`, or bound to an existing harness (`HarnessOffice(harness)`) to share config and caches.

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

- **Operations**:
  - `capabilities()`: reports backend (`native` / `wasm`) and supported conversion matrix.
  - `convert(...)`: converts `doc/docx/odt` → `pdf/docx/odt/txt`, `xls/xlsx/ods` → `pdf/xlsx/ods/csv`, `ppt/pptx/odp` → `pdf/pptx/odp`.
  - `recalculate(...)`: recalculates workbook formulas (`xls/xlsx/ods` → `xlsx/ods`).
  - `renderImages(...)`: renders Office/PDF inputs to PNG + `manifest.json`, with optional `pages` or spreadsheet `sheet` / `range` selection.
- **Outputs and timeouts**: writes to fresh target paths atomically (never overwrites existing files), 2-minute default timeout; failures raise `OfficeException` with native error code and exit code.
- **CLI resolution order**: explicit `command` → `DSH_OFFICE_SIDECAR` directory → bundled runtime cache (call `office.downloadRuntime()` once when bound to `dshjk-runtime`) → local `dsoffice` on PATH / npm.

### Building an offline Office container image

On Linux, LibreOffice Kit runs its WASM engine and requires installed system fonts (otherwise returning `unavailable`). Pre-install Node and `@deepseek-ai/libreoffice-kit@0.2.3` into `/opt/office` and set `DSH_OFFICE_SIDECAR=/opt/office` for fully offline operation:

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

## Compatibility and verification

- **Tested baseline**: `@deepseek-ai/dsh@0.2.2-rc.5` ([upstream release](https://github.com/deepseek-ai/deepseek-harness/releases/tag/dsh-v0.2.2-rc.5)) and `@deepseek-ai/libreoffice-kit@0.2.3`, on JDK 17 / 21 and Kotlin 2.2.0+.
- **Other versions**: override via `HarnessConfig.runtime` or `OfficeConfig.command`.
- **Verification scope**: automated suites verify the unmodified `dsh` CLI, live streaming, approvals/questions, attachments, local Office CLI, and Spring AI MCP integration using local HTTP fixtures; cloud model endpoints and target-platform tools should be verified in their deployment environment.
