# dshjk: DeepSeek Harness for Java and Kotlin

![dshjk 的五个字母依次在项目全称中点亮](docs/assets/dshjk.gif)

[![English](https://img.shields.io/badge/English-4D6BFE?style=flat&logo=googletranslate&logoColor=white)](README.md)
[![Maven Central](https://img.shields.io/maven-central/v/com.elonzh/dshjk?style=flat&color=4D6BFE&label=Maven%20Central)](https://central.sonatype.com/artifact/com.elonzh/dshjk)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-4D6BFE?style=flat)](LICENSE)
[![更新说明](https://img.shields.io/badge/%E6%9B%B4%E6%96%B0%E8%AF%B4%E6%98%8E-4D6BFE?style=flat)](CHANGELOG.md)

DeepSeek Harness 的 JVM SDK 与集成套件，适用于 Java 17+ 和 Kotlin 2.2.0+ 应用。

## 特性

- **开箱即用的实时流式输出**：补齐官方 SDK 缺失的实时能力，默认流式推送模型思考与回复正文，无需修改官方 `dsh`。
- **零环境依赖的随包运行时**：可选引入 `dshjk-runtime`，内置 Node 与锁定版本的 `dsh`（覆盖 Linux / macOS / Windows），部署环境无需预装 Node。
- **强类型协议与开放扩展**：原生事件、内容块、状态与结束原因均提供类型化定义，同时完整保留插件扩展与原始 JSON。
- **生产级会话与生命周期管理**：支持多会话并发、持久化恢复、子 Agent 事件路由、双向审批与用户提问回调，以及可靠的子进程树回收。
- **Kotlin 与 Java 17+ 原生双 API**：共享同一套类型模型，Kotlin 提供 `suspend` / `Flow`，Java 提供阻塞 API、Builder 与 JDK `Flow.Publisher`。
- **Spring Boot 4 与 Spring AI 集成**：自动管理生命周期，可复用现有 Spring AI `ChatModel` 配置，并通过官方 MCP Server 将 Spring AI `@Tool` 接入 Agent。
- **CLI、原生附件与本地 Office**：除常驻 Agent 会话外，支持运行 DSH CLI profile、存取原生附件，以及本地 Office 文档转换、工作簿重算与 PNG 渲染。

## 模块

| 制品 | 定位 |
| --- | --- |
| `com.elonzh:dshjk` | 核心 JVM SDK（无 Spring 依赖），包含会话、实时流、CLI、附件与本地 Office 能力 |
| `com.elonzh:dshjk-runtime` | 可选随包原生运行时（按平台 classifier 发布），内置 Node 与 `dsh` |
| `com.elonzh:dshjk-spring-boot-starter` | 可选 Spring Boot 4 自动配置与 Spring AI 模型/MCP 工具集成 |

## 添加依赖

SDK 发布在 Maven Central，Gradle 和 Maven 使用相同坐标：

```kotlin
dependencies {
    implementation("com.elonzh:dshjk:0.4.0")
}
```

```xml
<dependency>
    <groupId>com.elonzh</groupId>
    <artifactId>dshjk</artifactId>
    <version>0.4.0</version>
</dependency>
```

## 随应用交付 dsh

SDK 默认按「显式配置 → 随包运行时 → PATH 上的 `dsh`」顺序启动；使用模型前请在 dsh 中配置模型和凭据。已验证版本见 [SDK 兼容性](docs/sdk.zh.md#兼容与验证边界)。

如需随应用打包 `dsh`，添加对应**部署平台**的 classifier：`linux-x64`、`linux-arm64`、`macos-x64`、`macos-arm64` 或 `windows-x64`（版本格式为 `<上游 dsh 版本>-<打包修订号>`）：

```kotlin
dependencies {
    runtimeOnly("com.elonzh:dshjk-runtime:0.2.2-rc.5-1:linux-x64")
}
```

```xml
<dependency>
    <groupId>com.elonzh</groupId>
    <artifactId>dshjk-runtime</artifactId>
    <version>0.2.2-rc.5-1</version>
    <classifier>linux-x64</classifier>
    <scope>runtime</scope>
</dependency>
```

首次启动时自动解压到 `~/.cache/dshjk/runtime/<平台>/<版本>`，可通过 JVM 属性 `dshjk.runtime.cacheDir` 覆盖。升级时只需更新依赖版本，新版本会解压到独立目录。

## Kotlin

```kotlin
val harness = DeepSeekHarness()
try {
    val session = harness.session()
    session.runStreaming("帮我分析这个项目", NotificationObserver { notification ->
        val stream = AssistantStreamUpdate.from(notification)
        if (stream != null && stream.sessionId == session.id) {
            when (val chunk = (stream.frame as? AssistantStreamFrame.Chunk)?.chunk) {
                is StreamChunk.ReasoningDelta -> { System.err.print(chunk.text); System.err.flush() }
                is StreamChunk.TextDelta -> { print(chunk.text); System.out.flush() }
                else -> Unit
            }
            return@NotificationObserver
        }
        if (notification is HarnessNotification.Event && notification.sessionId == session.id) {
            when (val data = notification.event.data) {
                is SessionEventData.ToolCalled -> System.err.println("\n工具：${data.name}")
                is SessionEventData.TurnEnded -> System.err.println("\n结束：${data.reason.kind.wireName}")
                else -> Unit
            }
        }
    })
} finally {
    harness.closeAsync()
}
```

完整 [Kotlin 示例](examples/kotlin/src/main/kotlin/example/KotlinExample.kt) 展示了协程 `Flow` 订阅、实时思考/正文流与结算回退，以及工具、命令和子 Agent 事件处理。

## Java

```java
try (var harness = new DeepSeekHarness()) {
    var session = harness.session();
    session.runStreaming("帮我分析这个项目", notification -> {
        var stream = AssistantStreamUpdate.from(notification);
        if (stream != null && stream.getSessionId().equals(session.getId())) {
            if (stream.getFrame() instanceof AssistantStreamFrame.Chunk frame) {
                if (frame.getChunk() instanceof StreamChunk.ReasoningDelta thinking) {
                    System.err.print(thinking.getText());
                    System.err.flush();
                } else if (frame.getChunk() instanceof StreamChunk.TextDelta reply) {
                    System.out.print(reply.getText());
                    System.out.flush();
                }
            }
            return;
        }
        if (notification instanceof HarnessNotification.Event event && event.getSessionId().equals(session.getId())) {
            var data = event.getEvent().getData();
            if (data instanceof SessionEventData.ToolCalled call) {
                System.err.println("\n工具：" + call.getName());
            } else if (data instanceof SessionEventData.TurnEnded turn) {
                System.err.println("\n结束：" + turn.getReason().getKind().getWireName());
            }
        }
    });
}
```

完整 [Java 示例](examples/java/src/main/java/example/JavaExample.java) 使用 JDK `Flow.Subscriber`，无需 `Continuation`、`runBlocking` 或额外适配包。

## 会话与配置

`harness.run(input)` 自动创建新会话；连续对话保留 `harness.session()` 句柄或用 `session(id)` / `resumeSession(id)` 恢复。按需通过 `HarnessConfig`（Java 用 `HarnessConfig.builder()`）覆盖目录、运行时或流式配置：

```kotlin
val harness = DeepSeekHarness(HarnessConfig(
    cwd = Path.of("/path/to/workspace"),
    dshHome = Path.of("/path/to/isolated-home"),
    runtime = RuntimeCommand.node(Path.of("/path/to/@deepseek-ai/dsh/lib/bin.js")),
    patches = listOf(HarnessPatch.assistantStream(true, setOf(AssistantStreamChunkKind.TEXT_DELTA))),
))
```

## Spring Boot 4 与 Spring AI

引入 [Spring Boot Starter](docs/spring.zh.md#使用-starter) 后即可直接注入 `DeepSeekHarness`：自动管理生命周期、支持声明式供应商与 patch 配置、复用现有 Spring AI OpenAI / Anthropic `ChatModel` 连接，并通过官方 MCP Server 接入 `@Tool` / `ToolCallbackProvider`。

完整用法见 [Spring 集成文档](docs/spring.zh.md) 与 [Spring Boot 示例](examples/spring-boot/src/main/kotlin/example/spring/HarnessApplication.kt)（含工具注册、同步 `/run` 与结构化 SSE `/run/events`）。

## 文档

- [SDK 完整指南](docs/sdk.zh.md)：会话恢复、[实时 assistant 输出与协议数据流](docs/sdk.zh.md#实时-assistant-输出)、事件订阅、审批/提问回调、[命令与附件](docs/sdk.zh.md#dsh-命令与附件)、[本地 Office 操作](docs/sdk.zh.md#本地-office-操作)
- [Spring Boot 4 与 Spring AI 指南](docs/spring.zh.md)：自动配置、ChatModel 连接发现与 MCP 工具接入

## 开发

使用 JDK 17 和 Node.js 24.9+。安装仓库锁定的 `dsh` 后运行完整构建与测试（模型测试使用本地 HTTP 夹具）：

```sh
npm ci --prefix libs/dshjk-runtime
DSHJK_TEST_CLI="$PWD/libs/dshjk-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js" ./gradlew build
```

单独运行核心 SDK 测试用 `./gradlew :dshjk:test`。运行时 JAR 由 [Build dsh runtime](.github/workflows/runtime.yml) 按平台构建。

项目使用 [Apache License 2.0](LICENSE)。第三方声明见 [NOTICE](NOTICE)。
