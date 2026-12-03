package com.elonzh.dshjk

import com.elonzh.dshjk.client.DeepSeekHarness
import com.elonzh.dshjk.configuration.*
import com.elonzh.dshjk.error.CliException
import com.elonzh.dshjk.error.RequestTimeoutException
import com.elonzh.dshjk.protocol.*
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIf
import org.junit.jupiter.api.io.TempDir
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Upstream CLI, local Messages endpoint, disposable home, no external credentials. */
@EnabledIf("hasNativeRuntime")
@Timeout(90)
class NativeRuntimeTest {
    companion object {
        private val cli = System.getenv("DSHJK_TEST_CLI")?.takeIf(String::isNotBlank)
        private val bundled = java.lang.Boolean.getBoolean("dshjk.test.bundledRuntime")
        @JvmStatic fun hasNativeRuntime() = cli != null || bundled
    }

    @TempDir lateinit var root: Path
    private val runtime = cli?.let { RuntimeCommand.node(Path.of(it)) } ?: RuntimeCommand.automatic
    private fun response(text: String, stopReason: String = "end_turn") = listOf(
        """{"type":"message_start","message":{"id":"native-fixture","model":"deepseek-v4-flash","usage":{"input_tokens":3,"output_tokens":0}}}""",
        """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"$text"}}""",
        """{"type":"content_block_stop","index":0}""",
        """{"type":"message_delta","delta":{"stop_reason":"$stopReason"},"usage":{"output_tokens":1}}""",
        """{"type":"message_stop"}""",
    ).joinToString("") { "data: $it\n\n" }
    @Test fun `minimal profile runs concurrent sessions restores history and forwards model settings`(): Unit = runBlocking {
        val requests = CopyOnWriteArrayList<JsonObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.add(HarnessProtocol.json.parseToJsonElement(exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)).jsonObject)
            val bytes = response("native hello").toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val config = nativeConfig("sdk-minimal", server.address.port)
        try {
            val h = DeepSeekHarness(config)
            val session = h.session()
            try {
                assertEquals("deepseek-harness-sdk-runtime", h.start().serverInfo.name)
                if (bundled) {
                    val executable = ProcessHandle.of(checkNotNull(h.client.pid)).orElseThrow().info().command().orElseThrow()
                    assertTrue(Path.of(executable).toRealPath()
                        .startsWith(Path.of(System.getProperty("dshjk.runtime.cacheDir")).toRealPath()))
                }
                assertTrue(session.id.matches(Regex("session-[0-9a-f]{32}")))
                assertEquals(root.toRealPath(), Path.of(session.getWorkingDirectory()).toRealPath())
                val subdir = Files.createDirectory(root.resolve("subdir"))
                assertEquals(subdir.toRealPath(), Path.of(session.setWorkingDirectory("subdir")).toRealPath())
                val results = listOf(async { session.run("First") }, async { h.session("second").run("Second") }).awaitAll()
                assertTrue(results.all { it.finalResponse == "native hello" && it.finishReason == FinishReason.Builtin.COMPLETED })
                assertTrue(results.all { it.events.any { e -> e.type == SessionEventType.Builtin.AGENT_INBOX_SPLICED } })
                assertEquals(2, requests.size)
                assertEquals("deepseek-v4-flash", requests.first()["model"]?.jsonPrimitive?.content)
                assertEquals(1234, requests.first()["max_tokens"]?.jsonPrimitive?.int)
            } finally { h.closeAsync() }
            DeepSeekHarness(config).use { restored ->
                val restoredSession = restored.resumeSession(session.id)
                assertEquals(root.resolve("subdir").toRealPath(), Path.of(restoredSession.getWorkingDirectory()).toRealPath())
                assertEquals("native hello", restoredSession.run("Continue").finalResponse)
                assertTrue(requests.last()["messages"]!!.jsonArray.size > requests.first()["messages"]!!.jsonArray.size)
            }
        } finally { server.stop(0) }
    }
    @Test fun `full profile routes state commands and returns max token outcome`(): Unit = runBlocking {
        var requests = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.requestBody.readAllBytes(); requests++
            val bytes = response("bounded", if (requests == 1) "max_tokens" else "end_turn").toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            DeepSeekHarness(nativeConfig("sdk", server.address.port)).use { h ->
                val s = h.session("full")
                val command = s.run("/permission danger-full-access")
                assertTrue(command.events.any { it.data is SessionEventData.CommandRun })
                assertTrue(command.events.any { it.data is SessionEventData.CommandDone })
                assertEquals(FinishReason.Builtin.COMPLETED, command.finishReason)
                assertTrue(command.events.any { (it.data as? SessionEventData.CommandDone)?.kind == CommandStatus.SUCCESS })
                assertEquals(0, requests)
                val r = s.run("One turn")
                assertEquals("bounded", r.finalResponse)
                assertEquals(FinishReason.Builtin.MAX_TOKENS, r.finishReason)
                val compact = s.run("/compact")
                assertTrue(compact.events.any { (it.data as? SessionEventData.CommandDone)?.kind == CommandStatus.SUCCESS }, compact.toString())
                assertEquals(FinishReason.Builtin.COMPLETED, compact.finishReason)
            }
        } finally { server.stop(0) }
    }

    @Test fun `bundled plugin streams before settlement and honors chunk selection and disable patches`(): Unit = runBlocking {
        val finishFirstResponse = CountDownLatch(1)
        val firstText = CompletableDeferred<String>()
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.requestBody.readAllBytes()
            val first = requests.incrementAndGet() == 1
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { output ->
                fun send(event: String) {
                    output.write("data: $event\n\n".toByteArray())
                    output.flush()
                }
                send("""{"type":"message_start","message":{"id":"live-fixture","model":"deepseek-v4-flash","usage":{"input_tokens":3,"output_tokens":0}}}""")
                send("""{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""")
                send("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"thought"}}""")
                send("""{"type":"content_block_stop","index":0}""")
                send("""{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""")
                send("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"first"}}""")
                if (first) finishFirstResponse.await(15, TimeUnit.SECONDS)
                send("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":" second"}}""")
                send("""{"type":"content_block_stop","index":1}""")
                send("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":3}}""")
                send("""{"type":"message_stop"}""")
            }
        }
        server.start()
        try {
            val port = server.address.port
            DeepSeekHarness(nativeConfig("sdk", port)).use { harness ->
                val session = harness.session()
                val observed = mutableListOf<HarnessNotification>()
                val run = async {
                    session.run("Stream") { notification ->
                        observed.add(notification)
                        val frame = AssistantStreamUpdate.from(notification)?.frame as? AssistantStreamFrame.Chunk
                        (frame?.chunk as? StreamChunk.TextDelta)?.let { firstText.complete(it.text) }
                    }
                }
                try {
                    assertEquals("first", withTimeout(10_000) { firstText.await() })
                    assertFalse(run.isCompleted)
                } finally { finishFirstResponse.countDown() }
                val result = run.await()
                assertEquals("first second", result.finalResponse)
                val updates = observed.mapNotNull(AssistantStreamUpdate::from)
                assertTrue(updates.all { it.sessionId == session.id })
                val frames = updates.map { it.frame }
                assertIs<AssistantStreamFrame.Start>(frames.first())
                val chunks = frames.filterIsInstance<AssistantStreamFrame.Chunk>().map { it.chunk }
                assertEquals(
                    listOf(
                        StreamChunk.ReasoningDelta(0, "thought"),
                        StreamChunk.TextDelta(1, "first"),
                        StreamChunk.TextDelta(1, " second"),
                    ),
                    chunks,
                )
                val end = assertIs<AssistantStreamFrame.End>(frames.last())
                val commit = assertIs<AssistantStreamOutcome.Committed>(end.outcome)
                assertEquals(result.events.single { it.type == SessionEventType.Builtin.ASSISTANT_MESSAGE }.seq, commit.seq)
                val recordedIndex = observed.indexOfFirst {
                    (it as? HarnessNotification.Event)?.event?.type == SessionEventType.Builtin.ASSISTANT_MESSAGE
                }
                assertTrue(observed.indexOfLast { AssistantStreamUpdate.from(it)?.frame is AssistantStreamFrame.Chunk } in 0 until recordedIndex)
                assertTrue(observed.indexOfFirst { AssistantStreamUpdate.from(it)?.frame is AssistantStreamFrame.End } > recordedIndex)
                assertTrue(result.notifications.none { AssistantStreamUpdate.from(it) != null })
            }

            suspend fun configured(patch: HarnessPatch): List<AssistantStreamFrame> {
                val frames = mutableListOf<AssistantStreamFrame>()
                DeepSeekHarness(nativeConfig("sdk-minimal", port, patches = listOf(patch))).use { harness ->
                    val result = harness.session().runStreaming("Stream") {
                        AssistantStreamUpdate.from(it)?.let { update -> frames.add(update.frame) }
                    }
                    assertEquals("first second", result.finalResponse)
                }
                return frames
            }
            val selected = configured(HarnessPatch.assistantStream(true, setOf(AssistantStreamChunkKind.TEXT_DELTA)))
            val selectedChunks = selected.filterIsInstance<AssistantStreamFrame.Chunk>().map { it.chunk }
            assertEquals(listOf("first", " second"), selectedChunks.map { assertIs<StreamChunk.TextDelta>(it).text })
            assertTrue(configured(HarnessPatch.assistantStream(false)).isEmpty())
        } finally { server.stop(0) }
    }

    @Test fun `native user question reaches host and its answer returns to model`(): Unit = runBlocking {
        val requests = CopyOnWriteArrayList<JsonObject>()
        val questions = CopyOnWriteArrayList<UserQuestionRequest>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.add(HarnessProtocol.json.parseToJsonElement(exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)).jsonObject)
            val body = if (requests.size == 1) listOf(
                """{"type":"message_start","message":{"id":"question","model":"deepseek-v4-flash","usage":{"input_tokens":3,"output_tokens":0}}}""",
                """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"q-call","name":"ask_user_question","input":{"questions":[{"id":"format","question":"Which format?","options":[{"label":"CSV"},{"label":"JSON"}]}]}}}""",
                """{"type":"content_block_stop","index":0}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":1}}""",
                """{"type":"message_stop"}""",
            ).joinToString("") { "data: $it\n\n" } else response("answer received")
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            DeepSeekHarness(nativeConfig("sdk", server.address.port, UserQuestionHandler { request, _ ->
                questions.add(request)
                UserQuestionResult.Answer(listOf(AnswerItem("format", listOf("CSV"))))
            })).use { h ->
                val r = h.run("Ask which format", "native-question")
                assertEquals("answer received", r.finalResponse)
                assertEquals("native-question", questions.single().sessionId)
                assertEquals("format", questions.single().questions.single().id)
                assertEquals(2, requests.size)
                assertTrue(requests.last()["messages"].toString().contains("CSV"))
                assertTrue(r.events.any { it.type == SessionEventType.Builtin.TOOL_RESULT })
            }
        } finally { server.stop(0) }
    }
    @Test fun `native home discovery honors environment default and explicit override`(): Unit = runBlocking {
        data class HomeCase(val name: String, val environmentHome: String?, val explicit: Boolean)
        val cases = listOf(HomeCase("default", null, false), HomeCase("blank", "  ", false),
            HomeCase("environment", "environment-home", false), HomeCase("explicit", "environment-home", true))
        for (case in cases) {
            val workspace = Files.createDirectories(root.resolve(case.name))
            val userHome = Files.createDirectories(workspace.resolve("user"))
            val environmentHome = workspace.resolve("environment-home")
            val explicitHome = workspace.resolve("explicit-home")
            val env = System.getenv().toMutableMap().apply {
                remove("DSH_HOME")
                put("HOME", userHome.toString()); put("USERPROFILE", userHome.toString())
                put("DSH_AGENTS_HOME", workspace.resolve("agents").toString())
                put("DEEPSEEK_API_KEY", "local-fixture"); put("DSH_TELEMETRY_DISABLED", "1")
                case.environmentHome?.let { put("DSH_HOME", if (it.isBlank()) it else environmentHome.toString()) }
            }
            val config = HarnessConfig(
                dshHome = if (case.explicit) explicitHome else null,
                cwd = workspace, runtime = runtime,
                profile = "sdk-minimal", environment = env, inheritEnvironment = false,
            )
            val expectedHome = when {
                case.explicit -> explicitHome
                !case.environmentHome.isNullOrBlank() -> environmentHome
                else -> userHome.resolve(".dsh")
            }
            DeepSeekHarness(config).use { h ->
                val session = h.session()
                assertTrue(session.id.matches(Regex("session-[0-9a-f]{32}")))
                assertEquals(workspace.toRealPath(), Path.of(session.getWorkingDirectory()).toRealPath())
            }
            assertTrue(Files.isDirectory(expectedHome.resolve("profiles/sdk-minimal")), case.name)
            if (case.explicit) assertFalse(Files.exists(environmentHome))
        }
    }
    @Test fun `CLI uses the configured launch context and native patch order`(): Unit = runBlocking {
        val config = cliConfig()
        val input = Files.writeString(root.resolve("input"), "stdin payload")
        val output = root.resolve("output")
        val patchFile = Files.writeString(root.resolve("command.json"),
            JsonArray(listOf(HarnessPatch(id = "fixture", config = mapOf("layer" to "file")).toJson())).toString())
        DeepSeekHarness(config).use { harness ->
            val reply = harness.cli.execute(
                ProfileInvocation("fixture", listOf("echo", "--from JVM"),
                    patches = listOf(HarnessPatch(id = "fixture", config = mapOf("layer" to "inline"))),
                    patchFiles = listOf(patchFile)),
                input = input, output = output,
            )
            assertEquals(0, reply.exitCode, reply.stderr)
            assertNull(reply.stdout)
            val payload = HarnessProtocol.json.parseToJsonElement(Files.readString(output)).jsonObject
            assertEquals("--from JVM", payload["value"]?.jsonPrimitive?.content)
            assertEquals("stdin payload", payload["input"]?.jsonPrimitive?.content)
            assertEquals("configured", payload["token"]?.jsonPrimitive?.content)
            assertEquals("file", payload["layer"]?.jsonPrimitive?.content)
            assertEquals(config.processCwd.toRealPath(), Path.of(payload["cwd"]!!.jsonPrimitive.content).toRealPath())
            assertEquals(config.dshHome.toString(), payload["home"]?.jsonPrimitive?.content)
            assertNull(harness.client.pid)

            val failed = harness.cli.execute(ProfileInvocation("fixture", listOf("missing")))
            assertEquals(2, failed.exitCode)
            assertContains(failed.stderr, "Unknown fixture command")
            assertFailsWith<CliException> { harness.cli.execute(ProfileInvocation("fixture", listOf("flood"))) }
        }
    }

    @Test fun `timeout cancellation and harness close stop CLI processes and their children`(): Unit = runBlocking {
        val harness = DeepSeekHarness(cliConfig())
        val cli = harness.cli
        try {
            val timedOut = root.resolve("timed-out-child")
            assertFailsWith<RequestTimeoutException> {
                cli.execute(ProfileInvocation("fixture", listOf("hang", timedOut.toString())),
                    timeout = Duration.ofSeconds(5))
            }
            assertChildExited(timedOut)

            val cancelled = root.resolve("cancelled-child")
            val reading = CompletableDeferred<Unit>()
            val interrupted = CompletableDeferred<Unit>()
            val input = object : InputStream() {
                override fun read(): Int {
                    reading.complete(Unit)
                    try {
                        Thread.sleep(Long.MAX_VALUE)
                        return -1
                    } catch (_: InterruptedException) {
                        interrupted.complete(Unit)
                        throw InterruptedIOException("Upload read cancelled")
                    }
                }
            }
            val command = async {
                val invocation = ProfileInvocation("fixture", listOf("hang", cancelled.toString()))
                cli.executeWithOverlays(invocation, invocation.arguments, emptyList(), stdin = input)
            }
            awaitChildPid(cancelled)
            withTimeout(5_000) { reading.await() }
            command.cancelAndJoin()
            assertTrue(interrupted.isCompleted)
            assertChildExited(cancelled)

            val closing = root.resolve("closing-child")
            val running = async { cli.execute(ProfileInvocation("fixture", listOf("hang", closing.toString()))) }
            awaitChildPid(closing)
            harness.closeAsync()
            assertFailsWith<CancellationException> { running.await() }
            assertChildExited(closing)
            assertFailsWith<IllegalStateException> { cli.execute(ProfileInvocation("fixture")) }
        } finally {
            harness.closeAsync()
        }
    }

    private suspend fun awaitChildPid(path: Path) = withTimeout(10_000) {
        while (!Files.exists(path) || Files.size(path) == 0L) delay(20)
    }

    private fun assertChildExited(pidFile: Path) {
        val pid = Files.readString(pidFile).toLong()
        val child = ProcessHandle.of(pid).orElse(null)
        try {
            assertFalse(child?.isAlive == true, "CLI child $pid is still alive")
        } finally {
            if (child?.isAlive == true) child.destroyForcibly()
        }
    }

    private fun cliConfig(): HarnessConfig {
        val home = root.resolve("cli-home")
        val dir = Files.createDirectories(home.resolve("profiles/fixture"))
        Files.writeString(dir.resolve("package.json"), """{"private":true,"dsh":{"profile":{"bundles":[]}}}""")
        val module = root.resolve("cli-fixture.mjs")
        checkNotNull(javaClass.getResourceAsStream("/cli-fixture.mjs")).use { Files.copy(it, module) }
        val plugin = HarnessPlugin("fixture", module.toUri().toString(), mapOf("layer" to "home"))
        Files.writeString(home.resolve("cordis.patch.yml"),
            JsonArray(listOf(HarnessPatch(insert = listOf(plugin)).toJson())).toString())
        return HarnessConfig(
            dshHome = home, cwd = root, processCwd = Files.createDirectory(root.resolve("process")),
            runtime = runtime,
            environment = mapOf("DSHJK_TEST_TOKEN" to "configured", "DSH_TELEMETRY_DISABLED" to "1"),
        )
    }

    private fun nativeConfig(profile: String, port: Int, question: UserQuestionHandler? = null,
        patches: List<HarnessPatch> = emptyList()) = HarnessConfig(
        dshHome = root.resolve("home-$profile"), cwd = root,
        runtime = runtime, profile = profile,
        environment = mapOf("DEEPSEEK_API_KEY" to "local-fixture", "DEEPSEEK_BASE_URL" to "http://127.0.0.1:$port",
            "DSH_TELEMETRY_DISABLED" to "1", "DSH_MAX_TOKENS_AS_SUCCESS" to "false", "DSH_PERMISSION_MODE" to "danger-full-access"),
        userQuestionHandler = question, reasoningEffort = "max", maxTokens = 1234, patches = patches,
        initializeTimeout = Duration.ofSeconds(30), requestTimeout = Duration.ofSeconds(30),
    )
}
