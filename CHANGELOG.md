# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

- Add `CHANGELOG.md` and include the matching version's changelog section in GitHub Release notes automatically.

## [0.4.0] - 2026-12-03

### Added

- Default bundled `dshjk-assistant-stream` plugin for `sdk` and `sdk-minimal` profiles, streaming live thinking (`reasoning-delta`) and reply (`text-delta`) frames before step settlement (excluding `tool-call-delta` by default).
- Typed live stream decoder `AssistantStreamUpdate.from(notification)`, `AssistantStreamFrame`, `AssistantStreamOutcome`, `AssistantStreamChunkKind`, and `HarnessPatch.assistantStream(...)`.
- Separate bounded backpressure quota for transient live frames inside `NotificationSubscription`, preserving FIFO order ahead of settled messages without evicting durable native notifications.
- Comprehensive KDoc across core SDK and Spring Boot starter public APIs and configuration properties.
- `AGENTS.md` capturing repository architecture boundaries and engineering conventions.

### Changed

- Unified built-in DSH Cordis plugins (`assistant-stream.mjs` and `attachments.mjs`) under `com/elonzh/dshjk/plugins/` with centralized `BundledPlugin` loading.
- Updated Kotlin and Java examples to render live thinking and reply streams with settled-message fallback.
- Simplified `README*.md` and `docs/*.md`, adding a JSON-RPC 2.0 (NDJSON) wire stream example.

## [0.3.0] - 2026-11-24

### Added

- Local Office operations (`HarnessOffice`, `OfficeConfig`, `OfficeOptions`, `OfficeRenderOptions`) wrapping LibreOffice Kit (`dsoffice`) for capability inspection, document conversion, workbook formula recalculation, and PNG rendering.
- Standalone mode (no `DeepSeekHarness` or `dsh` runtime required) and harness-bound mode sharing config, lifecycle, and `dshjk-runtime` Office sidecar downloads.
- Offline Linux container image guide (`DSH_OFFICE_SIDECAR`) in bilingual SDK documentation.

## [0.2.2] - 2026-11-23

### Changed

- Upgraded pinned `@deepseek-ai/dsh` runtime baseline to `0.2.2-rc.5` (published as `dshjk-runtime:0.2.2-rc.5-1`).

## [0.2.1] - 2026-11-17

### Added

- Streaming `InputStream` overloads for `AttachmentStore.saveFile` and `AttachmentStore.saveImage` in Kotlin and Java, chunking uploads directly to DSH stdin without local temporary copies.

## [0.2.0] - 2026-11-16

### Added

- `HarnessCli` and `ProfileInvocation` for executing arbitrary DSH CLI profiles sharing runtime, `DSH_HOME`, and environment settings.
- `AttachmentStore` for saving and reading native DSH file and image attachments, including `openImage(ImageAttachment)` and authorized `openFile(attachmentId, lookup)` streaming downloads.

## [0.1.0] - 2026-11-11

### Added

- Core JVM SDK (`com.elonzh:dshjk`) for Java 17+ and Kotlin 2.2.0+ over bidirectional `dsh --profile sdk` JSON-RPC 2.0, including `DeepSeekHarness`, `HarnessSession`, `HarnessClient`, `runStreaming`, and independent `NotificationSubscription` (`Flow` / JDK `Flow.Publisher`).
- Strongly typed protocol models covering all 6 official SDK notifications, 63 built-in `SessionEvent` payloads, open `Builtin + Extension` types, and bidirectional `ApprovalHandler` / `UserQuestionHandler` callbacks.
- Typed startup patches (`HarnessPatch`, `LlmProviderConfig`, `McpServerConfig`) and process-tree lifecycle management.
- Optional platform-classified bundled runtime (`com.elonzh:dshjk-runtime`) with embedded Node and pinned `dsh` for Linux, macOS, and Windows.
- Optional Spring Boot 4 starter (`com.elonzh:dshjk-spring-boot-starter`) with auto-configuration, Spring AI `ChatModel` connection discovery, and Streamable HTTP MCP tool bridging.
- Runnable Kotlin, Java, and Spring Boot examples plus bilingual English/Chinese documentation.

[Unreleased]: https://github.com/elonzh/dshjk/compare/v0.4.0...HEAD
[0.4.0]: https://github.com/elonzh/dshjk/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/elonzh/dshjk/compare/v0.2.2...v0.3.0
[0.2.2]: https://github.com/elonzh/dshjk/compare/v0.2.1...v0.2.2
[0.2.1]: https://github.com/elonzh/dshjk/compare/v0.2.0...v0.2.1
[0.2.0]: https://github.com/elonzh/dshjk/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/elonzh/dshjk/releases/tag/v0.1.0
