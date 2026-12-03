# Spring Boot 4 and Spring AI

**English** | [中文](spring.zh.md)

`com.elonzh:dshjk-spring-boot-starter` provides auto-configuration for Spring Boot 4 applications (Java and Kotlin; tested with Spring Boot **4.1.2** / **4.0.9**, Spring AI **2.0.2**, JDK 17+). The core `dshjk` artifact has no Spring dependencies.

```mermaid
flowchart LR
    Caller[Application / HTTP / SSE] --> SDK[Spring-managed DeepSeekHarness]
    SDK -->|Native SDK RPC| DSH[dsh agent runtime]
    DSH --> Model[Model service]
    DSH -->|Streamable HTTP MCP| Server[Spring AI MCP server]
    Server --> Tools[ToolCallback / ToolCallbackProvider / @Tool]
    Tools --> Services[Spring services]
```

## Add the starter

```kotlin
implementation("com.elonzh:dshjk-spring-boot-starter:0.4.0")
```

Inject the Spring-managed `DeepSeekHarness` bean (starts lazily on first use and shuts down cleanly with the application context):

```kotlin
@Service
class AssistantService(private val harness: DeepSeekHarness) {
    suspend fun ask(input: String): RunResult = harness.run(input)
}
```

> `DeepSeekHarness` is a process-wide singleton. Use `harness.run(input)` for independent requests, and keep a `HarnessSession` handle or `sessionId` for multi-turn conversations.

## Configuration reference

All properties are optional; omitted values follow the [SDK defaults](sdk.md#configuration-and-lifecycle):

| Setting | Purpose |
| --- | --- |
| `dshjk.enabled` | Defaults to `true`; set `false` to disable auto-configuration |
| `dshjk.dsh-home` | Override `DSH_HOME` |
| `dshjk.cwd` / `process-cwd` | Agent workspace / child process working directory |
| `dshjk.runtime.executable` | Custom executable (mutually exclusive with `cli`) |
| `dshjk.runtime.cli` / `runtime.node` | JS CLI entrypoint and optional Node binary |
| `dshjk.profile` | Native profile (default `sdk`) |
| `dshjk.provider` / `model` / `reasoning-effort` / `max-tokens` | Initial model routing and generation settings |
| `dshjk.providers` | Typed custom model provider definitions |
| `dshjk.patches` / `patch-files` | Inline typed patches / raw patch files applied afterward |
| `dshjk.mcp` | Named MCP server connections |
| `dshjk.spring-ai.enabled` | Defaults to `true`; discovers connection settings from existing `ChatModel` beans |
| `dshjk.environment` / `inherit-environment` | Child process environment and parent inheritance toggle |
| `dshjk.initialize-timeout` / `request-timeout` | Handshake / RPC timeouts |
| `dshjk.shutdown-timeout` / `eof-grace` / `terminate-grace` | Shutdown stage timeouts |
| `dshjk.notification-buffer-capacity` | Buffer size per notification subscription |

### Declarative providers and patches

```yaml
dshjk:
  provider: gateway
  model: my-model
  providers:
    gateway:
      api: openai-completions
      base-url: https://gateway.example/v1
      api-key-env: GATEWAY_API_KEY
      models:
        - id: my-model
          context-window: 131072
          max-tokens: 8192
  environment:
    GATEWAY_API_KEY: ${GATEWAY_API_KEY}
  patches:
    - id: terminal-bash
      disabled: true
  # patch-files:
  #   - /absolute/path/last.patch.yml
```

Application order: `providers` → `mcp` → inline `patches` → raw `patch-files`. See [typed patches and provider configuration](sdk.md#typed-patches-and-provider-configuration) for override rules.

### Reusing Spring AI `ChatModel`

When a Spring AI `OpenAiChatModel` or `AnthropicChatModel` bean is present and no explicit `dshjk.provider` / `model` / `providers` settings override it, the starter reuses its model, endpoint, API key, headers, and max token limit (passing the key to `dsh` in an isolated env var filtered out of tool subprocesses). Use `@Primary` when multiple `ChatModel` beans exist.

To support other `ChatModel` types, register a `SpringAiModelConfigurationExtractor` bean:

```kotlin
@Bean
@Order(0)
fun customModelExtractor(): SpringAiModelConfigurationExtractor =
    SpringAiModelConfigurationExtractor { model ->
        if (model is MyChatModel) {
            SpringAiModelConfiguration(
                provider = "company",
                model = model.modelId,
                connection = LlmProviderConfig(
                    api = LlmApi.OPENAI_COMPLETIONS,
                    baseUrl = model.endpoint,
                    models = listOf(LlmModelConfig(model.modelId, 131072, 8192)),
                ),
                apiKey = model.apiKey,
            )
        } else null
    }
```

### Callbacks and customization

- **Host callbacks**: declare `ApprovalHandler` or `UserQuestionHandler` beans and the starter wires them automatically.
- **Fine-grained tuning**: register a `HarnessConfigCustomizer` bean to adjust the builder after property and callback binding.
- **Full override**: provide your own `HarnessConfig` or `DeepSeekHarness` bean to take over configuration or lifecycle.

```kotlin
@Bean
fun approvals(): ApprovalHandler = ApprovalHandler { _, _ ->
    ApprovalResult(ApprovalOutcome.REJECTED)
}

@Bean
fun runtimeCustomization(): HarnessConfigCustomizer = HarnessConfigCustomizer { builder ->
    builder.maxTokens(8192)
}
```

## Connecting Spring AI tools (MCP)

Expose Spring AI `@Tool` / `ToolCallbackProvider` beans to Harness through the official Streamable HTTP MCP server:

```kotlin
implementation(platform("org.springframework.ai:spring-ai-bom:2.0.2"))
implementation("org.springframework.ai:spring-ai-starter-mcp-server-webmvc")
```

Register tools (enable `compilerOptions.javaParameters.set(true)` in Kotlin or `-parameters` in Java; see [CalculatorToolsConfiguration](../examples/spring-boot/src/main/kotlin/example/spring/CalculatorToolsConfiguration.kt)):

```kotlin
class CalculatorTools {
    @Tool(name = "add", description = "Add two integers")
    fun add(left: Int, right: Int): Int = Math.addExact(left, right)
}

@Configuration(proxyBeanMethods = false)
class ToolsConfiguration {
    @Bean fun calculatorTools(): CalculatorTools = CalculatorTools()
    @Bean fun calculatorCallbacks(calculator: CalculatorTools): ToolCallbackProvider =
        MethodToolCallbackProvider.builder().toolObjects(calculator).build()
}
```

Enable the MCP server and point `dshjk.mcp` at it in `application.yml` (the model sees `mcp__application__add`):

```yaml
server:
  address: 127.0.0.1
  port: 8080
spring:
  ai:
    mcp:
      server:
        name: application-tools
        version: 0.1.0
        type: SYNC
        protocol: STREAMABLE
dshjk:
  mcp:
    application:
      url: http://127.0.0.1:${server.port}/mcp
      # Optional: headers, startup-timeout, tool-call-timeout
```

Tools can also live in a separate Spring Boot service—simply point `url` to that service.

## Running the example and verification

Make `dsh` available (see [bundle dsh with your application](../README.md#bundle-dsh-with-your-application)), configure model credentials, and run:

```sh
./gradlew :examples:spring-boot:run
```

Call the synchronous endpoint or the structured SSE endpoint (`/run/events` streams native notifications and live `dshjk.assistant-stream` frames, ending with `result`):

```sh
curl -H 'Content-Type: application/json' \
  -d '{"text":"Use the add tool to calculate 20 plus 22."}' \
  http://127.0.0.1:8080/run

curl -N -H 'Content-Type: application/json' \
  -d '{"text":"Use the add tool to calculate 20 plus 22."}' \
  http://127.0.0.1:8080/run/events
```

See [development](../README.md#development) for running the integration tests. To test the starter against Spring Boot 4.0:

```sh
./gradlew :dshjk-spring-boot-starter:test -PspringBootVersion=4.0.9
```
