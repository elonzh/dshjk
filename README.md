# dshjk: DeepSeek Harness for Java and Kotlin

![The five letters in dshjk light up in the full project name](docs/assets/dshjk.gif)

[![中文](https://img.shields.io/badge/%E4%B8%AD%E6%96%87-4D6BFE?style=flat&logo=googletranslate&logoColor=white)](README.zh.md)
[![Maven Central](https://img.shields.io/maven-central/v/com.elonzh/dshjk?style=flat&color=4D6BFE&label=Maven%20Central)](https://central.sonatype.com/artifact/com.elonzh/dshjk)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-4D6BFE?style=flat)](LICENSE)
[![Changelog](https://img.shields.io/badge/Changelog-4D6BFE?style=flat)](CHANGELOG.md)

JVM SDK and integration suite for embedding DeepSeek Harness in Java 17+ and Kotlin 2.2.0+ applications.

## Features

- **Live streaming out of the box**: Fills the real-time streaming gap in the native SDK by streaming model thinking and reply deltas by default—without forking `dsh`.
- **Zero-prerequisite bundled runtime**: Optionally ship `dshjk-runtime` with embedded Node and a pinned `dsh` build for Linux, macOS, and Windows—no preinstalled Node required.
- **Strongly typed, extensible protocol**: Typed definitions for native events, content blocks, statuses, and finish reasons, while preserving plugin extensions and raw JSON.
- **Production session and lifecycle management**: Concurrent sessions, persistent recovery, subagent event routing, bidirectional approval and user-question callbacks, and reliable process-tree cleanup.
- **First-class Kotlin and Java 17+ APIs**: One shared type model—`suspend` / `Flow` in Kotlin, blocking methods, builders, and JDK `Flow.Publisher` in Java.
- **Spring Boot 4 and Spring AI integration**: Managed lifecycle auto-configuration, automatic reuse of existing Spring AI `ChatModel` settings, and Spring AI `@Tool` bridging through the official MCP server.
- **CLI, native attachments, and local Office**: Run DSH CLI profiles, store and read native attachments, and run local Office conversion, workbook recalculation, and PNG rendering.

## Modules

| Artifact | Purpose |
| --- | --- |
| `com.elonzh:dshjk` | Core JVM SDK (no Spring dependencies): sessions, live streaming, CLI, attachments, and local Office APIs |
| `com.elonzh:dshjk-runtime` | Optional platform-classified runtime JAR bundling Node and pinned `dsh` |
| `com.elonzh:dshjk-spring-boot-starter` | Optional Spring Boot 4 auto-configuration and Spring AI model/MCP tool integration |

## Add the dependency

The SDK is published on Maven Central. Gradle and Maven use the same coordinates:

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

## Bundle dsh with your application

The SDK launches an explicitly configured command first, then the bundled runtime, then `dsh` on PATH. Configure model credentials in `dsh` before making model requests. See [SDK compatibility](docs/sdk.md#compatibility-and-verification) for the tested version.

To ship `dsh` with your application, add the classifier for your **deployment platform**: `linux-x64`, `linux-arm64`, `macos-x64`, `macos-arm64`, or `windows-x64` (versions follow `<upstream dsh version>-<packaging revision>`):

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

On first launch, the bundled runtime extracts to `~/.cache/dshjk/runtime/<platform>/<version>` (overridable via `-Ddshjk.runtime.cacheDir=...`). Upgrading only requires bumping the dependency version.

## Kotlin

```kotlin
val harness = DeepSeekHarness()
try {
    val session = harness.session()
    session.runStreaming("Analyze this project", NotificationObserver { notification ->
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
                is SessionEventData.ToolCalled -> System.err.println("\nTool: ${data.name}")
                is SessionEventData.TurnEnded -> System.err.println("\nFinished: ${data.reason.kind.wireName}")
                else -> Unit
            }
        }
    })
} finally {
    harness.closeAsync()
}
```

The complete [Kotlin example](examples/kotlin/src/main/kotlin/example/KotlinExample.kt) collects a `Flow` in a separate coroutine, renders live thinking/reply streams with settled fallback, and handles tool, command, and subagent events.

## Java

```java
try (var harness = new DeepSeekHarness()) {
    var session = harness.session();
    session.runStreaming("Analyze this project", notification -> {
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
                System.err.println("\nTool: " + call.getName());
            } else if (data instanceof SessionEventData.TurnEnded turn) {
                System.err.println("\nFinished: " + turn.getReason().getKind().getWireName());
            }
        }
    });
}
```

The complete [Java example](examples/java/src/main/java/example/JavaExample.java) uses JDK `Flow.Subscriber` without `Continuation`, `runBlocking`, or a separate adapter.

## Sessions and configuration

`harness.run(input)` starts a fresh session; keep the handle from `harness.session()` for multi-turn conversations, or restore one with `session(id)` / `resumeSession(id)`. Override directories, runtime, or streaming options through `HarnessConfig` (`HarnessConfig.builder()` in Java):

```kotlin
val harness = DeepSeekHarness(HarnessConfig(
    cwd = Path.of("/path/to/workspace"),
    dshHome = Path.of("/path/to/isolated-home"),
    runtime = RuntimeCommand.node(Path.of("/path/to/@deepseek-ai/dsh/lib/bin.js")),
    patches = listOf(HarnessPatch.assistantStream(true, setOf(AssistantStreamChunkKind.TEXT_DELTA))),
))
```

## Spring Boot 4 and Spring AI

Add the optional [Spring Boot starter](docs/spring.md#add-the-starter) to inject a Spring-managed `DeepSeekHarness` with automatic lifecycle shutdown, declarative provider/patch configuration, automatic Spring AI OpenAI/Anthropic `ChatModel` discovery, and Spring AI `@Tool` / `ToolCallbackProvider` bridging via the official MCP server.

See the [Spring integration guide](docs/spring.md) and the [Spring Boot example](examples/spring-boot/src/main/kotlin/example/spring/HarnessApplication.kt) (tool registration, synchronous `/run`, and structured SSE `/run/events`).

## Documentation

- [SDK guide](docs/sdk.md): session recovery, [live assistant output and wire stream](docs/sdk.md#live-assistant-output), event subscriptions, approval/question callbacks, [commands and attachments](docs/sdk.md#dsh-commands-and-attachments), and [local Office operations](docs/sdk.md#local-office-operations)
- [Spring Boot 4 and Spring AI guide](docs/spring.md): auto-configuration, ChatModel discovery, and MCP tool integration

## Development

Use JDK 17 and Node.js 24.9+. Install the pinned `dsh` release, then build and test everything (model tests use local HTTP fixtures):

```sh
npm ci --prefix libs/dshjk-runtime
DSHJK_TEST_CLI="$PWD/libs/dshjk-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js" ./gradlew build
```

To run only core SDK tests, use `./gradlew :dshjk:test`. Runtime JARs are built per platform by the [Build dsh runtime](.github/workflows/runtime.yml) workflow.

This project uses the [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for third-party notices.
