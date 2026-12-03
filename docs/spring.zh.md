# Spring Boot 4 与 Spring AI

[English](spring.md) | **中文**

`com.elonzh:dshjk-spring-boot-starter` 为 Spring Boot 4 应用提供开箱即用的自动配置（兼容 Java 与 Kotlin；验证基线：Spring Boot **4.1.2** / **4.0.9**、Spring AI **2.0.2**、JDK 17+）。核心 `dshjk` 无 Spring 依赖。

```mermaid
flowchart LR
    Caller[应用 / HTTP / SSE] --> SDK[Spring 管理的 DeepSeekHarness]
    SDK -->|原生 SDK RPC| DSH[dsh Agent 运行时]
    DSH --> Model[模型服务]
    DSH -->|Streamable HTTP MCP| Server[Spring AI MCP Server]
    Server --> Tools[ToolCallback / ToolCallbackProvider / @Tool]
    Tools --> Services[Spring 服务]
```

## 使用 starter

```kotlin
implementation("com.elonzh:dshjk-spring-boot-starter:0.3.0")
```

直接注入由 Spring 管理生命周期的 `DeepSeekHarness`（首次调用时启动运行时，容器关闭时自动回收子进程）：

```kotlin
@Service
class AssistantService(private val harness: DeepSeekHarness) {
    suspend fun ask(input: String): RunResult = harness.run(input)
}
```

> `DeepSeekHarness` 是进程级单例。独立请求使用 `harness.run(input)`；多轮对话请保存 `HarnessSession` 句柄或 `sessionId`。

## 配置参考

所有配置均可选，省略时沿用 [SDK 默认行为](sdk.zh.md#配置与资源生命周期)：

| 配置 | 说明 |
| --- | --- |
| `dshjk.enabled` | 默认 `true`；`false` 关闭自动配置 |
| `dshjk.dsh-home` | 覆盖 `DSH_HOME` |
| `dshjk.cwd` / `process-cwd` | Agent 工作目录 / 子进程工作目录 |
| `dshjk.runtime.executable` | 自定义可执行文件（与 `cli` 互斥） |
| `dshjk.runtime.cli` / `runtime.node` | JS CLI 入口及可选 Node 路径 |
| `dshjk.profile` | 原生 profile（默认 `sdk`） |
| `dshjk.provider` / `model` / `reasoning-effort` / `max-tokens` | 初始模型路由与生成参数 |
| `dshjk.providers` | 类型化自定义模型供应商配置 |
| `dshjk.patches` / `patch-files` | 内联 patch 操作 / 随后应用的原始 patch 文件 |
| `dshjk.mcp` | 按名称索引的 MCP Server 连接配置 |
| `dshjk.spring-ai.enabled` | 默认 `true`；允许从现有 `ChatModel` 自动发现模型连接 |
| `dshjk.environment` / `inherit-environment` | 子进程环境变量及是否继承父进程环境 |
| `dshjk.initialize-timeout` / `request-timeout` | 握手 / RPC 超时 |
| `dshjk.shutdown-timeout` / `eof-grace` / `terminate-grace` | 进程关闭阶段超时 |
| `dshjk.notification-buffer-capacity` | 每个通知订阅的缓冲容量 |

### 声明式供应商与 patch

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

生效顺序：`providers` → `mcp` → 内联 `patches` → 原始 `patch-files`。详细覆盖规则见 [SDK patch 说明](sdk.zh.md#数据类-patch-与供应商配置)。

### 复用 Spring AI `ChatModel`

当应用中已存在 Spring AI 的 `OpenAiChatModel` 或 `AnthropicChatModel` Bean，且未显式配置 `dshjk.provider` / `model` / `providers` 等项时，starter 会自动复用其模型名、API 地址、API Key、请求头与输出上限（API Key 通过隔离环境变量传给 `dsh`，不会暴露给工具子进程）。多个 `ChatModel` 共存时通过 `@Primary` 指定。

如需支持其他 `ChatModel` 实现，可注册 `SpringAiModelConfigurationExtractor` Bean：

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

### 回调与自定义覆盖

- **宿主回调**：直接声明 `ApprovalHandler` 或 `UserQuestionHandler` Bean，starter 会自动接入并在握手时声明对应 capability。
- **细粒度定制**：声明 `HarnessConfigCustomizer` Bean，在属性和回调绑定后调整 builder。
- **完全接管**：声明自定义 `HarnessConfig` 或 `DeepSeekHarness` Bean 时，自动配置自动退让。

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

## 接入 Spring AI 工具（MCP）

通过官方 Streamable HTTP MCP Server 将 Spring AI 的 `@Tool` / `ToolCallbackProvider` 暴露给 Harness：

```kotlin
implementation(platform("org.springframework.ai:spring-ai-bom:2.0.2"))
implementation("org.springframework.ai:spring-ai-starter-mcp-server-webmvc")
```

注册工具（Kotlin 开启 `compilerOptions.javaParameters.set(true)`，Java 开启 `-parameters` 以保留参数名；完整代码见 [CalculatorToolsConfiguration](../examples/spring-boot/src/main/kotlin/example/spring/CalculatorToolsConfiguration.kt)）：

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

在 `application.yml` 中开启 MCP Server 并配置 `dshjk.mcp`（模型会看到 `mcp__application__add`）：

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
      # 可选：headers、startup-timeout、tool-call-timeout
```

工具也可部署在独立的 Spring Boot 服务中，只需将 `url` 指向对应地址即可。

## 运行示例与验证

准备好 `dsh`（见[随应用交付 dsh](../README.zh.md#随应用交付-dsh)）和模型凭据后启动示例：

```sh
./gradlew :examples:spring-boot:run
```

调用同步接口与结构化事件 SSE 接口（`/run/events` 会逐条推送原生通知与 `dshjk.assistant-stream` 实时帧，最后发送 `result`）：

```sh
curl -H 'Content-Type: application/json' \
  -d '{"text":"请用 add 工具计算 20 加 22。"}' \
  http://127.0.0.1:8080/run

curl -N -H 'Content-Type: application/json' \
  -d '{"text":"请用 add 工具计算 20 加 22。"}' \
  http://127.0.0.1:8080/run/events
```

集成测试运行方式见 [开发说明](../README.zh.md#开发)。如需针对 Spring Boot 4.0 单独回归 starter：

```sh
./gradlew :dshjk-spring-boot-starter:test -PspringBootVersion=4.0.9
```
