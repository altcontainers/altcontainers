# Altcontainers: guide for AI agents writing tests

Read this before writing a new Altcontainers test or porting a `testcontainers-java`
test to Altcontainers. It covers the public API you can use, the two test styles in this
repository, and the differences that break naive ports.

`website/docs/` is the authoritative user documentation and the Javadoc in `core/src/main/java`
is authoritative for method behavior. `AGENTS.md` governs how you make changes in this repository.
Consult those when this guide does not answer a question.

Altcontainers is **not** a drop-in replacement for Testcontainers. It exposes a small public API
in `org.altcontainers.api`; anything not listed there does not exist. Do not import or call
`nonapi.*` classes from new example or integration tests, and do not add production code to make
a port compile unless the user asks for that feature.

## The rules that matter most

1. **`Container.create(spec)` creates, starts, and waits for readiness in one call.** There is no
   separate `start()` or `stop()`.
2. **Expose a port before you map or wait on it.** `container.hostPort(port)` returns `null` unless
   the port was passed to `exposePorts(...)`.
3. **Every failure during startup throws `ContainerException`.** Builder validation throws
   `IllegalArgumentException` (and some methods throw `NullPointerException`). Invalid
   `startupTimeout` or `startupAttempts` values on a hand-written `ContainerSpec` are rejected by
   `Container.create` before any Docker work.
4. **All configured wait conditions must pass (AND).** Use `Wait.allOf(...)` / `Wait.anyOf(...)`
   only when you need explicit composition.
5. **Log wait regexes use whole-string matching on newline-terminated lines.** Use
   `.*pattern.*` for a substring match. A bare `started` will never match
   `Server started\n`.
6. **`environment(...)`, `network(...)`, and `portBindings(...)` replace the previous value.**
   `command(...)`, `exposePorts(...)`, `bindDirectory(...)`, `ulimit(...)`, and wait methods
   accumulate in call order.
7. **Only the public API listed in this guide is available.** Missing Testcontainers features are
   listed under "Not available" below. Rewrite tests that need them around host-mapped ports, a
   client library, or a `prepare` hook — or report that the port is blocked.
8. **Clean up deterministically.** Use try-with-resources; close containers before their network.
   The reaper is a safety net for abandoned resources, not the primary cleanup mechanism.

## Public API at a glance

```java
package org.altcontainers.api;

ContainerSpec spec = ContainerSpec.builder("nginx:1.27.5")
        .command("nginx", "-g", "daemon off;") // appends; replaces image CMD, keeps ENTRYPOINT
        .exposePorts(80)                       // 1..65535; duplicates ignored
        .network(network, "nginx")             // replaces previous network; aliases varargs
        .workingDirectory("/app")
        .environment(Map.of("TZ", "UTC"))      // replaces all environment variables
        .memory(256L * 1024 * 1024)            // bytes, >= 0
        .memorySwap(0)                         // bytes, >= 0
        .shmSize(64L * 1024 * 1024)            // bytes, >= 0
        .cpuShares(1024)                       // >= 0
        .cpuPeriod(100_000)                    // microseconds, >= 0
        .cpuQuota(50_000)                      // microseconds, >= 0
        .bindDirectory("/host/config", "/etc/app", true) // host, container, readOnly
        .ulimit("nofile", 65536, 65536)
        .portBindings(Map.of(80, 8080))        // exposePorts(80) must come first; host 0..65535
        .startupCheckStrategy(StartupCheckStrategy.isRunning()) // default
        .startupTimeout(Duration.ofSeconds(60)) // validated positive by Container.create
        .startupAttempts(3)                    // default 1; linear backoff between attempts
        .prepare(container -> {                // optional, after start and port mapping, before waits
            container.copyFileToContainer("/tmp", "config.json", bytes, 0644);
        })
        .outputListener(frame -> System.out.println(frame.safeUtf8StringWithoutLineEnding()))
        .waitForContainerPort(80)              // port must be exposed
        .waitForHttpResponse(80)               // HTTP GET /, status 200..399
        .waitForHttpsResponse(443)             // HTTPS trust-all
        .waitForLogMessage(".*ready.*", 1)     // whole-line regex, DOTALL
        .waitStrategy(HttpWaitStrategy.builder()
                .port(80).path("/health").statusRange(200, 200).build())
        .waitStrategy(Wait.allOf(
                Wait.forListeningPort(80),
                Wait.forLogMessage(".*started.*", 1)))
        .build();

try (Container container = Container.create(spec)) {
    String id = container.id();
    String image = container.image();
    boolean running = container.isRunning();      // live Docker query
    String host = container.host();               // e.g. "localhost"
    Integer port = container.hostPort(80);        // cached at startup, null if unmapped
    ContainerSpec original = container.spec();
    container.copyFileToContainer("/tmp", "a.txt", bytes, 0644);
} // stops and removes the container; idempotent; blocking with bounded fallback to reaper
```

`Network` and `OutputFrame` are the other public types:

```java
try (Network network = Network.create()) {
    String name = network.name();
    String id = network.id();
} // removes the network; close containers first
```

`OutputFrame` carries raw output chunks (not lines): `type()` (`STDOUT`, `STDERR`, `RAW`,
`UNKNOWN`), `bytes()`, `string(Charset)`, `utf8String()`, `utf8StringWithoutLineEnding()`,
`safeUtf8String()`, and `safeUtf8StringWithoutLineEnding()`. Prefer the `safe*` variants for text
logs; frames may be partial lines and contain ANSI escapes.

Other public types: `BindMount`, `Ulimit`, `ContainerException`, `Wait`, `WaitStrategy`
(functional interface `boolean check(Container)`), `StartupCheckStrategy`
(`void waitUntilStartupSuccessful(Container, Duration)`), `PortWaitStrategy`,
`LogWaitStrategy`, `HttpWaitStrategy` (with `Protocol.HTTP`, `HTTPS_INSECURE`, `HTTPS_VERIFY`),
`CompositeWaitStrategy` is package-private — create composites with `Wait.allOf`/`Wait.anyOf`.

### Validation and defaults that surprise ports

- `startupAttempts` defaults to **1**, not 3. Testcontainers retries; Altcontainers does not.
- `startupTimeout` defaults to `altcontainers.container.startup.timeout.ms` (60 s). The timeout
  applies to the startup check and to the readiness wait **separately**, so one attempt can take
  about twice the value plus the prepare hook. Startup even when the image's `ENTRYPOINT`/`CMD`
  exits immediately fails the default `StartupCheckStrategy.isRunning()`; use a long-running
  command or a custom startup check.
- `command("sh", "-c", "...")` takes argv tokens. There is no single-string shell form.
- `environment(...)` replaces the map, and the `environment` map must not contain null values or
  blank keys. Merge prior entries yourself.
- `portBindings` validates at call time that every key was exposed first. Host port `0` asks Docker
  for an ephemeral port.
- `HttpWaitStrategy` path is a literal URI path and must be non-blank; it cannot express a query
  string. The default status range is `200..399`; explicit statuses must be `100..599`.
- `LogWaitStrategy` compiles the regex with `Pattern.DOTALL` and calls `Matcher.matches()` on each
  newline-terminated raw log line. Counters reset between startup attempts.
- `copyFileToContainer(containerPath, fileName, content, mode)` copies one regular file into an
  existing container (normally from a `prepare` hook, because it needs the container started);
  `fileName` must fit the POSIX ustar 100-byte name field. Mode is a POSIX mode such as `0644`.
- Bind mounts are resolved by the Docker daemon, not the JVM. With a remote/VM daemon the host
  path must exist there. Nothing is copied; use a read-only mount for fixtures.
- `Network.create()` and `Container.create(spec)` start the per-session reaper unless
  `altcontainers.reaper.disabled=true`. Reaper startup needs a Java temp directory and a Docker
  daemon. `Network` names look like `altcontainers-<session-prefix>-<random>`.
- Output listener callbacks run on a background thread; exceptions are logged and do not fail
  startup. The log stream stays attached after startup only when an `outputListener` is set;
  otherwise it closes when startup completes. A log wait strategy attaches the stream only for
  startup.

## Where tests belong in this repository

| Location | Style | Docker required? |
| --- | --- | --- |
| `core/src/test/java/org/altcontainers/api/` | JUnit Jupiter + AssertJ tests of public API behavior | Only for tests guarded with `@EnabledIf` |
| `core/src/test/java/nonapi/org/altcontainers/api/` | Implementation and lifecycle tests; package-private access | Guarded; `@Tag("docker")` on classes that always need Docker |
| `examples/src/main/java/examples/altcontainers/<example>/` | Runnable Paramixel integration examples (`<Example>ContainerSpec`, `<Example>TestEnvironment`, `<Example>Test`, `Annotation<Example>Test`, `__ParamixelRunner__`) | Yes, when the Paramixel plugin runs `test` |
| `examples/src/test/java/examples/altcontainers/<example>/` | JUnit tests of the example `ContainerSpec` (no containers started) | No |
| `examples/src/main/resources/examples/altcontainers/<example>/docker-images.txt` | One image reference per line; `#` comments and blank lines ignored | No |

Add the Apache license header from `assets/license-header.txt` to every Java file. Run
`./mvnw spotless:apply` before finishing; `verify` enforces Spotless (Palantir format) and PMD.
Public classes and methods need Javadoc with `@param`, `@return`, and `@throws` where applicable.

### Test gating and isolation

Core tests that need Docker gate each test method with the existing helper pattern rather than
running unconditionally:

```java
class MyFeatureTest {
    static boolean dockerAndReaperAvailable() {
        return ContainerManagerPullTest.dockerAndReaperAvailable();
    }

    @Test
    @EnabledIf("dockerAndReaperAvailable")
    void startsAndServes() {
        ContainerSpec spec = ContainerSpec.builder("nginx:1.27.5")
                .exposePorts(80)
                .waitForHttpResponse(80)
                .startupAttempts(1)
                .build();
        try (Container container = Container.create(spec)) {
            assertThat(container.isRunning()).isTrue();
            assertThat(container.hostPort(80)).isNotNull();
        }
    }
}
```

- Pure configuration tests should not need Docker. For `Container`/`Network` stubs in tests, see
  `ConcreteContainer`, `ContainerMetadata`, and `ConcreteNetwork` under
  `nonapi.org.altcontainers.api` (the existing examples spec tests use these).
- Tests that change configuration via `System.setProperty(...)` must call
  `AltcontainersProperties.reset()` after the change and restore the property in `@AfterEach`.
  Configuration is process-wide and cached.
- Always clean up explicitly (`try`/`finally` around `Container.close`/`Network.close`) even in
  tests that expect a startup failure; do not rely on the reaper for assertions about cleanup.
- Do not add network-dependent tests to `core` without gating and an explicit reason. Examples are
  the place for runnable, image-based integration tests.

### Adding an example package

Follow the Nginx/Kafka/MongoDB packages. A minimal package has:

* `<Name>ContainerSpec.java` — a `final` class extending `GenericContainerSpec`. Copy the
  protected copy constructor, keep a private constructor taking `GenericContainerSpec`, and expose
  a `static Builder builder(String image)` whose builder holds a `GenericContainerSpec.Builder`
  delegate. Pre-fill image-specific command, ports, environment, waits, timeouts, and attempts.
  Keep builder options additive (image-specific settings in the delegate constructor; call
  `.environment(...)` last if you need an image-specific map).
* `<Name>TestEnvironment.java` — owns the `Container` lifecycle, accepts the image name, exposes
  `name()`, `initialize(Network)`, `isRunning()`, `getContainer()`, and `close()`; loads images
  with `Resource.load(<Env>.class, "/docker-images.txt")`.
* `<Name>Test.java` — Paramixel action tree driven by `@Paramixel.Factory` returning an `Action`;
  create a `Network` in `setUp`, initialize the environment, assert, and in `tearDown` close the
  environment first and then the network. Keep the `main` method and `__ParamixelRunner__` entry
  point consistent with the other packages.
* `Annotation<Name>Test.java` — the same lifecycle using `@Paramixel.Id` methods and
  `AnnotationResolver.create(...)`.
* `src/main/resources/examples/altcontainers/<example>/docker-images.txt` — the image versions
  the example exercises.
* `examples/src/test/java/examples/altcontainers/<example>/<Name>ContainerSpecTest.java` — JUnit +
  AssertJ assertions on the built spec (image, ports, command, network, wait strategies, timeout,
  attempts, output listener). Do not start containers here.

Use `ContainerConsumer.of(prefix, imageName)` from `examples.altcontainers.support` for output
logging, and `examples.support.Logger` for test logs.

### Paramixel test shape

```java
public class ThingTest {
    private final ThingTestEnvironment environment;
    private Network network;

    public static void main(String[] args) throws Throwable {
        Runner.defaultRunner().runAndExit(factory());
    }

    @Paramixel.Factory
    public static Action factory() throws Throwable {
        var parallel = parallel(ThingTest.class.getName());
        for (ThingTestEnvironment env : ThingTestEnvironment.createTestEnvironments()) {
            parallel.child(instance(env.name(), () -> new ThingTest(env))
                    .body(scope("[scenario]")
                            .before(step("setUp()", withInstance(ThingTest.class, ThingTest::setUp)))
                            .body(step("testThing()", withInstance(ThingTest.class, ThingTest::testThing)))
                            .after(step("tearDown()", withInstance(ThingTest.class, ThingTest::tearDown)))));
        }
        return parallel.build();
    }

    public void setUp() {
        network = Network.create();
        environment.initialize(network);
    }

    public void testThing() {
        var container = environment.getContainer();
        int port = container.hostPort(ThingContainerSpec.PORT);
        // assert against host/port, usually with a client library or HTTP request
    }

    public void tearDown() {
        try {
            environment.close();
        } finally {
            if (network != null) {
                network.close();
            }
        }
    }
}
```

## Porting testcontainers-java tests

### API mapping

| testcontainers-java | Altcontainers | Notes |
| --- | --- | --- |
| `@Testcontainers`, `@Container` | `try (Container c = Container.create(spec))` | No annotation-managed lifecycle. Close containers in reverse order. |
| `GenericContainer<?>`, `DockerImageName` | `ContainerSpec` via `ContainerSpec.builder(String)` | Image is a `String` such as `"nginx:1.27.5"`; no tag defaults are added beyond Docker's own. |
| `withExposedPorts(8080)` | `.exposePorts(8080)` | Required before `hostPort(8080)` works. |
| `getMappedPort(8080)`, `getHost()`, `getContainerId()` | `container.hostPort(8080)` (`Integer`), `container.host()`, `container.id()` | `hostPort` returns `null` when unmapped; check it. Port is cached at startup. |
| `withCommand(...)` | `.command(...)` | Varargs, no single-string shell form. Repeated calls append. |
| `withEnv(k, v)` / `withEnv(Map)` | `.environment(Map)` | Replaces all variables; additive calls are not supported. |
| `withWorkingDirectory(...)` | `.workingDirectory(...)` | |
| `withFileSystemBind(host, container[, mode])` | `.bindDirectory(host, container[, readOnly])` | Daemon-side path; no copy. Prefer read-only. |
| `withCopyToContainer(...)`, `withClasspathResourceMapping(...)` | `prepare(c -> c.copyFileToContainer(dir, name, bytes, mode))` or `bindDirectory(...)` | One regular file per call; no directory/file-tree copy API; filename <= 100 bytes. |
| `waitingFor(Wait.forListeningPort())` | `.waitForContainerPort(port)` or `.waitStrategy(Wait.forListeningPort(port))` | Port must be exposed. |
| `waitingFor(Wait.forHttp("/health"))` | `HttpWaitStrategy.builder().port(p).path("/health")...build()` | Path is literal, no query string; status range validated 100..599. |
| `waitingFor(Wait.forLogMessage(regex, times))` | `.waitForLogMessage(regex, times)` | Whole-line `Matcher.matches()` on newline-terminated lines; use `.*regex.*`. Counters reset per attempt. |
| `waitingFor(custom WaitStrategy)` | `.waitStrategy(container -> ...)` or `.waitStrategy(new MyStrategy())` | `WaitStrategy.check(Container)`; exceptions fail the current attempt. |
| `withStartupTimeout(Duration)` | `.startupTimeout(Duration)` | Applies separately to startup check and readiness wait. |
| `withStartupAttempts(int)` | `.startupAttempts(int)` | Default 1. Only startup is retried; pulls are not. |
| `withStartupCheckStrategy(...)` | `.startupCheckStrategy(StartupCheckStrategy)` | Default requires the container to stay running. |
| `withNetwork(Network.SHARED)`, `withNetworkAliases(...)` | `Network network = Network.create(); .network(network, "alias1", "alias2")` | Explicit network lifecycle; close containers before the network. |
| `withSharedMemorySize(bytes)` | `.shmSize(bytes)` | |
| `withMemory(...)` / CPU settings | `.memory(...)`, `.memorySwap(...)`, `.cpuShares(...)`, `.cpuPeriod(...)`, `.cpuQuota(...)` | Values in bytes/microseconds; 0 means Docker default. |
| `withUlimit(name, soft, hard)` | `.ulimit(name, soft, hard)` | `clearUlimits()` removes all. |
| `withFixedPort` / port bindings | `.portBindings(Map.of(containerPort, hostPort))` | Call `exposePorts` first; host port 0 = ephemeral. |
| `withLogConsumer(...)` / `followOutput()` / `getLogs()` | `.outputListener(Consumer<OutputFrame>)` | Raw chunks, not lines; background thread; use `safeUtf8StringWithoutLineEnding()`. No on-demand log fetch API. |
| `copyFileToContainer` | `container.copyFileToContainer(...)` | On a running container (or in `prepare`). |
| `Stop` / `Start` / `withReuse` | none | `Container.create` starts; `close()` stops and removes. Reuse is not supported. |
| `execInContainer(...)` | none | Do not emulate via internals. Exercise the service through its exposed host port with a client library/HTTP, or seed state via container command / `prepare` copy / bind mount. If the test's purpose is shell command execution, report that it cannot be ported with the public API. |
| `Dockerfile`, `GenericContainer` build support | none | Use a prebuilt image; no image build API. |
| `withCreateContainerCmdModifier`, `withHostConfig`, `withTmpFs`, `withPrivileged`, `withCapAdd`, `withSecurityOpts`, `withNetworkMode`, named volumes | none | Not part of the public API; report the limitation rather than reaching into `nonapi` or adding options. |
| `DockerComposeContainer` | none | Start each service as its own `Container` on a shared `Network` and connect by alias. |
| Ryuk | integrated reaper | Automatic per-session cleanup; explicit `close()` remains required practice. |

### Porting procedure

1. Read the original test and list every Testcontainers feature it uses. Check the mapping table
   before writing code. If a required feature is not available, decide whether the test's intent
   can be preserved through a host port, a client library, a container command, a bind mount, or
   a `prepare` copy. If not, stop and report the gap; do not weaken the test or add unsupported
   APIs.
2. Translate the container definition. Use a reusable `<Name>ContainerSpec` subclass when the image
   has non-trivial defaults, otherwise inline `ContainerSpec.builder(image)`. Keep all assertions
   about container behavior (ports, environment, waits, limits) equivalent.
3. Preserve test intent, including negative and edge cases. Do not drop assertions or retry logic
   merely because the API differs. Remember `startupAttempts` defaults to 1 and logs need
   `.*...*` regex wrapping.
4. Replace `execInContainer` based setup/assertions with operations through the published host
   port or a `prepare` hook. Container-internal checks usually become HTTP/TCP/client calls from
   the test JVM; state setup usually becomes environment variables, a command, a bind mount, or
   `copyFileToContainer` in `prepare`.
5. Add a network only when containers must talk to each other by alias or the original test uses
   one. Create it before containers, pass it to `.network(...)`, and close containers before the
   network.
6. Ensure the test class is placed according to the table above, with the license header, proper
   gating if it lives in `core`, and no Docker requirement in pure spec unit tests.
7. Run the focused test, then the applicable module checks (below), and report what ran.

## Commands

Docker must be reachable for container-starting tests (`docker info`). Examples also need the
shared `core` module built first.

```bash
# Format (required)
./mvnw spotless:apply
./mvnw spotless:check

# Core tests only (Docker-gated tests skip when Docker/reaper is unavailable)
./mvnw -pl core test

# Build core and run the examples module: JUnit spec tests plus Paramixel examples
./mvnw -pl examples -am test

# All tests
./mvnw test

# Full gate: tests, Spotless check, PMD, JaCoCo
./mvnw verify

# Compile/install without running tests (Paramixel needs its own skip flag)
./mvnw clean install -DskipTests -Dparamixel.skipTests=true

# Flakiness check
./scripts/stress-test.sh 5
```

To run one example in isolation from an IDE, run that package's `__ParamixelRunner__.main` or the
test class's `main`. The top-level `examples.altcontainers.__ParamixelRunner__` runs every example
package. Never claim a Docker test passed if Docker was unavailable — the empty test class is
reported as skipped, not passed.

## Before you finish

1. Use only `org.altcontainers.api` in new tests and examples (internal `nonapi` classes are
   acceptable only in `core` internals tests and existing stub patterns in spec unit tests).
2. Check every port used with `hostPort(...)` was passed to `exposePorts(...)`.
3. Check regex wait conditions use whole-line matching (`.*pattern.*`) and that test containers
   stay running long enough for the default startup check (or configure a startup check).
4. Check cleanup: containers closed before networks; `try`/`finally` or try-with-resources around
   every created resource, including failed startups.
5. Check pure config tests do not touch Docker and Docker tests are gated where required.
6. Run `./mvnw spotless:apply`, then the focused test, and state exactly which checks ran and
   their results. Report any Testcontainers feature that could not be ported and why.

### Common mistakes

| Mistake | Result | Fix |
| --- | --- | --- |
| `waitForLogMessage("ready")` | Never matches `ready\n` | `waitForLogMessage(".*ready.*")` |
| `hostPort(8080)` without `exposePorts(8080)` | `null` | Call `exposePorts(8080)` on the builder |
| `.portBindings(Map.of(8080, 9000)).exposePorts(8080)` | `IllegalArgumentException` at `portBindings` | Expose the port first |
| `.environment(Map.of("A", "1")).environment(Map.of("B", "2"))` | Only `B` remains | Build one complete map |
| Expecting retries by default | Single attempt fails fast | Set `.startupAttempts(n)` |
| One-shot container (`hello-world`) | Startup check fails | Use a long-running command or custom check |
| Closing a network while containers are attached | Removal delegated to reaper instead of immediate | Close containers first |
| Assuming `outputListener` gets one line per frame | Split/merged chunks | Accumulate or format per frame with `safeUtf8StringWithoutLineEnding()` |
| Copying a directory or >100-byte filename | Unsupported/exception | Bind-mount a host directory instead |
| `execInContainer` replacement using `nonapi` classes | Breaks public API boundary | Use host port/client library or `prepare`; report if impossible |
