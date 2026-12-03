# AGENTS.md

- **No `dsh` fork**: Extend runtime behavior via Cordis patches/plugins, not by modifying upstream `dsh`.
- **Keep core Spring-free**: `libs/dshjk` must not depend on Spring.
- **Keep official protocol pure**: `HarnessNotification`, `NotificationMethod.Builtin`, and `SessionEventType.Builtin` stay 1:1 with official `dsh --profile sdk`. Custom notifications must use a `dshjk.*` method, arrive as `HarnessNotification.Extension`, and expose a typed extractor.
- **Protect durable notifications**: High-frequency transient frames must keep FIFO order ahead of settled events without starving or triggering `SlowConsumerException` on durable notifications.
- **No secrets in patch JSON**: Pass API keys via environment variable references (`apiKeyEnv`) and child-process environment overrides.
- **Centralize bundled plugins**: Place all built-in `.mjs` plugins under `libs/dshjk/src/main/resources/com/elonzh/dshjk/plugins/` and register them in `com.elonzh.dshjk.plugins.BundledPlugin`.
- **Kotlin & Java 17+ parity**: Share one set of types; never leak Kotlin `Continuation` or `runBlocking` into Java signatures.
- **KDoc on public APIs**: Document public classes, builders, methods, and properties—especially non-obvious parameters (defaults, units, edge cases, failure behavior such as `notificationBufferCapacity`, `requestTimeout`, `eofGrace`, `insertAdapter`).
- **Keep docs concise & bilingual**: Update English and Chinese docs together (`README*.md`, `docs/*.md`). Write for users/developers (no internal implementation walkthroughs or test laundry lists) and keep cross-doc `#anchor` links valid.
- **Maintain `CHANGELOG.md`**: Record user-facing changes under `## [Unreleased]`, and move them into `## [<version>] - YYYY-MM-DD` before running the Release workflow (which extracts that section into GitHub Release notes).
- **Structured backend examples**: Keep server API examples returning structured JSON/SSE events rather than presentation-formatted text streams.
- **Native & Boot 4.0 test commands**:
  - Full suite with native CLI: `DSHJK_TEST_CLI="$PWD/libs/dshjk-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js" ./gradlew build`
  - Spring Boot 4.0 regression: `./gradlew :dshjk-spring-boot-starter:test -PspringBootVersion=4.0.9`
