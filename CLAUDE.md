# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

It also applies to any other contributor working on **hotshelf**.

## What this project is

hotshelf is a **learn-by-building** in-memory cache for Java 21, in a single Spring Boot project (ADR-009).
The author (Sayanth) is a backend developer who knows caching at the "check the cache, else hit the DB" level
and knows Redis keeps data in RAM. **The point of the project is understanding how caches work inside**, not just
shipping working code. So:

- **Teach as you build.** Every solution states which design pattern(s) and SOLID principle(s) it uses, **why** they
  fit here, and which alternative was rejected and why. That explanation goes in the iteration doc and the PR
  description. Keep code comments short and about the code itself.
- **Introduce one new concept at a time.** Follow the iteration plan in [`docs/iterations/`](docs/iterations/).
  One iteration is one branch and one PR. Don't jump ahead. Good ideas that belong to a later iteration go in that
  iteration's "Later" list.
- **Prefer composition over inheritance.** Prefer small interfaces and immutable value objects. See
  [`docs/design-principles.md`](docs/design-principles.md).
- Record significant decisions as short entries in [`docs/decisions.md`](docs/decisions.md).

## Docs map

| File | Purpose |
|---|---|
| `README.md` | Public pitch, planned API, roadmap checklist (tick boxes as iterations land) |
| `docs/README.md` | How the docs are organised |
| `docs/roadmap.md` | All iterations at a glance, v1 to v4 |
| `docs/design-principles.md` | SOLID and design patterns as applied in hotshelf |
| `docs/decisions.md` | Architecture decision log |
| `docs/iterations/NN-*.md` | Detailed plan, design rationale, definition of done and learning log per iteration |

## Build and test

- **Java 21 is required** (`<java.version>21</java.version>` in `pom.xml`). JDK 17 cannot build it.
  - JDK 21 lives at `%USERPROFILE%\.jdks\ms-21.0.7`. The user-level `JAVA_HOME` points there, and `mvnw` uses `JAVA_HOME`.
  - The **system** PATH still starts with Oracle's `javapath` (JDK 17), so a bare `java -version` may print 17. That doesn't affect Maven.
  - IntelliJ's project SDK (`ms-21`) applies only to IntelliJ's own runners. Its Terminal tab inherits Windows env vars
    from when IntelliJ was started.
  - If a shell still reports 17, set it for that shell: `$env:JAVA_HOME="$env:USERPROFILE\.jdks\ms-21.0.7"`.
- Build and run the tests: `.\mvnw.cmd verify` (PowerShell) or `./mvnw verify` (bash).
- Run a single test class: `.\mvnw.cmd test -Dtest=BuildSanityTest`. Run a single method: `-Dtest=BuildSanityTest#junitAndAssertjAreWired`.
- There is no linter or formatter configured. Source files use tabs for indentation (Initializr default).
- CI: `.github/workflows/ci.yml` runs `./mvnw verify` on JDK 21 and 25 for every push to `main` and every PR,
  then publishes per-test results (a "Test report" check on the PR, and a summary table on the run page) and
  uploads the raw Surefire XML as an artifact. Keep the build green on both JDKs.
- The build produces a plain library jar (`target/hotshelf-*.jar`), not an executable app.

## Current state vs target architecture

**Today** (iteration 05, ADR-009) hotshelf is a **library**: one Maven module whose parent is `spring-boot-starter-parent`
(Spring Boot 4.1), built as a plain jar with **zero runtime dependencies**. `spring-boot-starter` and `spring-boot-starter-test`
(JUnit 5, AssertJ) are test-scoped. No `module-info.java`, no `spring-boot-maven-plugin`.
`Cache`, `Hotshelf.builder()` (always returns a thread-safe `ConcurrentCache` around a `LocalCache`), the `EvictionPolicy` Strategy with LRU, lazy `expireAfterWrite` TTL
(`CacheEntry` record, `expiry.Ticker`, a public `ticker(Ticker)` on the builder, `FakeTicker` in test sources), opt-in stats
(`recordStats()`, `Cache.stats()`, the `stats` package; an expired entry counts as a miss and an eviction, ADR-012), and an
example `Cache` bean in the test-only `demo.DemoApplication` exist. Check `git log` and the README roadmap checkboxes to see which iterations have landed.

**Target v1 design.** Each piece arrives in the iteration shown and is described in `docs/iterations/`:
- `Cache<K, V>` is the public interface (01). `cache.LocalCache` is the single-threaded implementation.
  A shared abstract **contract test** suite runs against every implementation.
- `Hotshelf.builder()` is the fluent **Builder** and the way to get a cache (02).
- `EvictionPolicy` is a **Strategy** (02). LRU is O(1), backed by `LinkedHashMap` in access order (ADR-008).
  FIFO and LFU are added in v2 without changing `LocalCache`, which is the OCP test.
- TTL is lazy, checked on read, and uses an injected `Ticker` that reads `System.nanoTime` (03, ADR-004).
- Thread safety is a `ConcurrentCache` **Decorator** around the single-threaded cache, holding one `ReentrantLock` (04).
  A read/write lock is deliberately not used, because an LRU `get` mutates the list (ADR-003).
  Segmented locking comes in v2 (iteration 11).
- Stats use a **Null Object** recorder when stats are disabled, and `CacheStats` is an immutable snapshot (05).
- `get(key, loader)` does single-flight loading to prevent stampedes (06).
- v3 adapts hotshelf to Spring's `CacheManager` so `@Cacheable` works. v4 adds an L1 + Redis L2 layer.

## Code conventions

- Root package: `io.github.sayanth_ranjith.hotshelf`. Packages are grouped by concern (ADR-009):
  - root: the API (`Cache`, `Hotshelf`, `HotshelfBuilder`)
  - `cache`: cache implementations (`LocalCache`, `ConcurrentCache`)
  - `eviction`: `EvictionPolicy`, its implementations, `EvictionPolicyType`, `EvictionPolicyFactory`
  - `expiry`: `Ticker`
  - `stats`: `CacheStats` (read by users), `StatsCounter` (written to by the cache)
  - new concerns get their own package when they arrive
  - Package names are all lowercase; the hyphen in the GitHub name becomes `_` (`sayanth_ranjith`).
- **It is a library**: no `main` class, no `@Configuration` or `@Component` in `src/main`, and no runtime dependency.
  Spring stays test-scoped until v3 adds auto-configuration with Spring as an `<optional>` dependency (ADR-009).
  Spring-based examples go in `src/test` (see `demo.DemoApplication`).
- Application code gets caches from `Hotshelf.builder()` and depends on the `Cache` interface, not on `LocalCache`.
- `null` keys and values are rejected with `NullPointerException`. "Absent" is expressed with `Optional`.
- Time is never read directly. Use the `Ticker` abstraction so tests can control time. **No `Thread.sleep` in tests.**
- Tests: JUnit 5 and AssertJ. Every behaviour in an iteration's definition of done has a test. Cache logic is tested
  with plain unit tests; `@SpringBootTest` is only for checking the wiring.
- Concurrency code must say in a comment which lock guards which state.

## Git workflow

- **Never commit to `main`.** Create a branch (`iteration/NN-short-name`, or `docs/...` and `chore/...` for non-feature work),
  commit, push, and give the author the PR link. The author reviews and merges.
- Commits are authored as `ranjithsayanth@gmail.com` (set in the repo-local git config). Add a Claude co-author line when Claude contributed.
- The `gh` CLI is not installed. The PR link format is `https://github.com/sayanth-ranjith/hotshelf/pull/new/<branch>`.
- If `git push` fails with "terminal prompts disabled", rerun it with the credential manager allowed to prompt:
  `$env:GIT_TERMINAL_PROMPT='1'; $env:GCM_INTERACTIVE='always'; git push -u origin <branch>`.
