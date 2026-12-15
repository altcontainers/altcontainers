---
title: Configuration
description: Complete reference for all Altcontainers configuration keys, values, defaults, and precedence.
---

# Configuration

Altcontainers is highly configurable. This page documents every configuration key, its default value, type, purpose, and how to override it.

## Configuration precedence

Configuration values are resolved from multiple sources. For each value, the first source that supplies a value wins (an empty system property or environment variable counts as not set):

| Priority | Source | Description |
|---|---|---|
| 1 (highest) | System property | `-D` JVM flags |
| 2 | Environment variable | `ALTCONTAINERS_*` prefixed, derived from property key |
| 3 | User properties file | `~/.altcontainers.properties` |
| 4 | Classpath properties | Bundled `altcontainers.properties` in the JAR (internal defaults) |
| 5 (lowest) | Hardcoded default | Built into the code |

### Environment variable naming

Environment variables are derived from property keys by:

1. Uppercasing all characters
2. Replacing `.` with `_`
3. Prefixing with `ALTCONTAINERS_` if not already prefixed

| Property Key | Environment Variable |
|---|---|
| `altcontainers.docker.host` | `ALTCONTAINERS_DOCKER_HOST` |
| `altcontainers.reaper.disabled` | `ALTCONTAINERS_REAPER_DISABLED` |
| `altcontainers.reaper.connection.timeout.ms` | `ALTCONTAINERS_REAPER_CONNECTION_TIMEOUT_MS` |
| `altcontainers.container.startup.timeout.ms` | `ALTCONTAINERS_CONTAINER_STARTUP_TIMEOUT_MS` |
| `altcontainers.wait.http.probe.timeout.ms` | `ALTCONTAINERS_WAIT_HTTP_PROBE_TIMEOUT_MS` |
| `altcontainers.networks.parallelism` | `ALTCONTAINERS_NETWORKS_PARALLELISM` |
| `altcontainers.image.pull.timeout.ms` | `ALTCONTAINERS_IMAGE_PULL_TIMEOUT_MS` |

### Properties files

Properties files use the standard Java properties format (one `key=value` per line, `#` comments):

```properties
# ~/.altcontainers.properties
altcontainers.reaper.disabled=false
altcontainers.container.startup.timeout.ms=120000
altcontainers.wait.http.probe.timeout.ms=5000
```

---

## All configuration keys

### Docker host

| Property Key | Type | Default | Configuration Methods | Purpose |
|---|---|---|---|---|
| `altcontainers.docker.host` | String | empty (use Docker daemon defaults) | System property, Environment, Properties file | Docker daemon connection URI |

**Supported schemes:** `unix://`, `tcp://`, `http://`, `https://`, and `npipe://` (handled by
docker-java; Altcontainers is tested on Linux). The reaper's detached launch uses
`setsid`/`nohup`, which is not supported on Windows; on Windows, set
`altcontainers.reaper.disabled=true` and close resources explicitly.

**System property:** `-Daltcontainers.docker.host=tcp://localhost:2375`

**Environment variable:** `ALTCONTAINERS_DOCKER_HOST`

When unset, the value defaults to empty and Altcontainers delegates to the Docker client's
default configuration. In addition to `DOCKER_HOST`, docker-java reads `DOCKER_TLS_VERIFY`,
`DOCKER_CERT_PATH`, `DOCKER_CONFIG`, and `DOCKER_CONTEXT`, and falls back to
`unix:///var/run/docker.sock`. Registry credentials for image pulls come from the standard
Docker configuration (`~/.docker/config.json` or `DOCKER_CONFIG`). A resolved
`altcontainers.docker.host` value is forwarded to the reaper process automatically.

---

### Reaper

The reaper is a separate per-session process that cleans up Docker resources when the JVM exits. See [Cleanup](../core-concepts/cleanup) for architecture details.

| Property Key | Type | Default | Configuration Methods | Purpose |
|---|---|---|---|---|
| `altcontainers.reaper.disabled` | boolean | `false` | System property, Environment, Properties file | Disable the reaper process entirely |
| `altcontainers.reaper.connection.timeout.ms` | Duration (ms) | `10000` | System property, Environment, Properties file | TCP connection/handshake timeout between core and reaper |
| `altcontainers.reaper.startup.timeout.ms` | Duration (ms) | `10000` | System property, Environment, Properties file | How long the core module waits for the reaper process to bind its port |
| `altcontainers.reaper.stop.timeout.ms` | Duration (ms) | `30000` | System property, Environment, Properties file | Timeout for container stop and network removal during close/cleanup |

#### `altcontainers.reaper.disabled`

Disables the reaper process. When `true`, no reaper is launched and cleanup depends entirely on explicit `close()` calls; no shutdown hook removes containers or networks that are still open when the JVM exits, so they remain on the Docker host.

**Values:** `true`, `false`

**Properties file:**
```properties
altcontainers.reaper.disabled=true
```

**Environment variable:**
```bash
ALTCONTAINERS_REAPER_DISABLED=true
```

#### `altcontainers.reaper.connection.timeout.ms`

Timeout for the TCP connection and session ID handshake between the core module and the reaper process. If the reaper times out waiting for the session ID, it treats that as a failed handshake rather than a disconnected session.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.reaper.connection.timeout.ms=15000
```

#### `altcontainers.reaper.startup.timeout.ms`

How long the core module waits for the reaper process to bind its server socket and write the port discovery file.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.reaper.startup.timeout.ms=15000
```

#### `altcontainers.reaper.stop.timeout.ms`

Timeout used for the bounded container stop and network removal performed by `close()`, and
passed to Docker's stop API during reaper cleanup. Controls how long Docker waits for the container
process to exit gracefully before killing it.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.reaper.stop.timeout.ms=10000
```

---

### Container lifecycle

| Property Key | Type | Default | Configuration Methods | Purpose |
|---|---|---|---|---|
| `altcontainers.container.startup.timeout.ms` | Duration (ms) | `60000` | System property, Environment, Properties file | Default timeout for the startup check and readiness wait |
| `altcontainers.container.startup.readiness.poll.initial.ms` | Duration (ms) | `10` | System property, Environment, Properties file | Initial readiness poll interval |
| `altcontainers.container.startup.readiness.poll.max.ms` | Duration (ms) | `500` | System property, Environment, Properties file | Maximum readiness poll interval |
| `altcontainers.container.startup.retry.backoff.multiplier.ms` | Duration (ms) | `1000` | System property, Environment, Properties file | Startup retry backoff multiplier |
| `altcontainers.container.startup.retry.backoff.max.ms` | Duration (ms) | `5000` | System property, Environment, Properties file | Startup retry backoff maximum |
| `altcontainers.container.put.archive.pipe.buffer.bytes` | int (bytes) | `65536` | System property, Environment, Properties file | Put-archive pipe buffer size for file copies |

#### `altcontainers.container.startup.timeout.ms`

Default timeout used for the startup check and for the readiness wait (each phase separately).
Can be overridden per-container via `GenericContainerSpec.Builder.startupTimeout()`.

**Values:** Positive integer (milliseconds)

**Per-container override:**
```java
ContainerSpec.builder("my-image")
    .startupTimeout(Duration.ofSeconds(30))
    .build();
```

**Properties file:**
```properties
altcontainers.container.startup.timeout.ms=120000
```

#### `altcontainers.container.startup.readiness.poll.initial.ms`

Initial interval between readiness strategy polls. The poll interval starts at this value and increases up to the maximum.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.container.startup.readiness.poll.initial.ms=25
```

#### `altcontainers.container.startup.readiness.poll.max.ms`

Maximum interval between readiness strategy polls. The poll interval increases from the initial value to this maximum.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.container.startup.readiness.poll.max.ms=1000
```

#### `altcontainers.container.startup.retry.backoff.multiplier.ms`

Multiplier for linear backoff between startup attempts. After failed attempt N, the sleep before attempt N+1 is `multiplier × N` milliseconds.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.container.startup.retry.backoff.multiplier.ms=2000
```

#### `altcontainers.container.startup.retry.backoff.max.ms`

Maximum backoff sleep duration between startup attempts. The backoff is capped at this value regardless of the attempt number.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.container.startup.retry.backoff.max.ms=10000
```

#### `altcontainers.container.put.archive.pipe.buffer.bytes`

Buffer size in bytes for the pipe used when copying files into containers via `Container.copyFileToContainer()`. Increase this for large file copies.

**Values:** Positive integer (bytes)

**Properties file:**
```properties
altcontainers.container.put.archive.pipe.buffer.bytes=131072
```

---

### Image

| Property Key | Type | Default | Configuration Methods | Purpose |
|---|---|---|---|---|
| `altcontainers.image.pull.timeout.ms` | Duration (ms) | `300000` | System property, Environment, Properties file | Maximum time to wait for an image pull to complete |

#### `altcontainers.image.pull.timeout.ms`

Maximum time the library waits for a Docker image pull to complete. If the initiating caller's
pull exceeds this timeout, that caller receives a `ContainerException`. The pull continues in the
background and remains registered, so later callers still deduplicate against it.

Concurrent callers that request the same image while a pull is in progress wait for the in-flight
pull rather than starting a duplicate pull. Their wait is bounded by this timeout plus a small
slack (10 seconds).

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.image.pull.timeout.ms=600000
```

**Environment variable:**
```bash
ALTCONTAINERS_IMAGE_PULL_TIMEOUT_MS=600000
```

---

### Wait strategy probes

| Property Key | Type | Default | Configuration Methods | Purpose |
|---|---|---|---|---|
| `altcontainers.wait.port.probe.timeout.ms` | Duration (ms) | `500` | System property, Environment, Properties file | TCP port probe socket connect timeout |
| `altcontainers.wait.http.probe.timeout.ms` | Duration (ms) | `2000` | System property, Environment, Properties file | HTTP probe request timeout |

#### `altcontainers.wait.port.probe.timeout.ms`

Socket connect timeout for `PortWaitStrategy` TCP probes. Controls how long each probe waits for the port to accept a connection. Values above `2147483647` milliseconds are capped at that limit by the Java socket API.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.wait.port.probe.timeout.ms=1000
```

#### `altcontainers.wait.http.probe.timeout.ms`

Request timeout for `HttpWaitStrategy` HTTP/HTTPS probes. Controls how long each probe waits for the response status and headers; the probe does not wait for the response body.

**Values:** Positive integer (milliseconds)

**Properties file:**
```properties
altcontainers.wait.http.probe.timeout.ms=5000
```

---

### Network

| Property Key | Type | Default | Configuration Methods | Purpose |
|---|---|---|---|---|
| `altcontainers.networks.parallelism` | int | `0` (unlimited) | System property, Environment, Properties file | Maximum number of networks being created or awaiting close |

#### `altcontainers.networks.parallelism`

A network takes a slot when creation begins and holds it until creation fails or the network is closed. Closing a network that did not take a slot does not increase the available slots. Use try-with-resources to release slots even if a test fails. A value of `0` means no limit.

**Values:** Non-negative integer

**System property:**
```bash
-Daltcontainers.networks.parallelism=4
```

**Properties file:**
```properties
altcontainers.networks.parallelism=4
```

The legacy key `altcontainers.reaper.networks.parallelism` is resolved through the same precedence order when the primary key is absent from every layer. Because the bundled `altcontainers.properties` defines the primary key, the legacy key is normally not reached unless that bundled entry is absent or overridden in a custom classpath properties file.

---

### Reaper internal (advanced)

These properties are read by the reaper process. When set as system properties on the application
JVM, the core module forwards them to the reaper. They are not read from environment variables or
properties files. Override them only for advanced debugging.

| Property Key | Type | Default | Configuration Methods | Purpose |
|---|---|---|---|---|
| `altcontainers.reaper.cleanup.max.attempts` | int | `5` | System property (forwarded) | Maximum cleanup attempts per resource per sweep |
| `altcontainers.reaper.log.directory` | String | `java.io.tmpdir` | System property (forwarded) | Directory for reaper log files |
| `altcontainers.reaper.log.level` | String | `INFO` | System property (forwarded) | Reaper log level |

#### `altcontainers.reaper.cleanup.max.attempts`

Maximum cleanup attempts per resource per sweep before the reaper gives up on that resource for
the current sweep. A resource that is still unresolved is retried in the next sweep, so the
effective ceiling is `attempts × sweeps`, bounded by the drain deadline. See
[Cleanup](../core-concepts/cleanup#retry-behavior) for the escalation ladder.

**Values:** Integer greater than or equal to `1`

**System property (forwarded):**
```bash
-Daltcontainers.reaper.cleanup.max.attempts=10
```

#### `altcontainers.reaper.log.directory`

Directory where the reaper writes its log files. The reaper writes rolling log files named `altcontainers-reaper-<sessionId>.log` in this directory. When unset, defaults to the Java temp directory (`java.io.tmpdir`), which is the same directory as the extracted reaper JAR.

**Values:** Valid directory path

**System property (reaper process):**
```bash
-Daltcontainers.reaper.log.directory=/tmp/reaper-logs
```

**Note:** This property is forwarded to the reaper process. Set it on the application JVM command line and it will be passed through. Only needed to override the default temp-directory location.

#### `altcontainers.reaper.log.level`

Log level for the reaper process.

**Values:** `TRACE`, `DEBUG`, `INFO`, `WARN`, `ERROR`. Invalid values fall back to `INFO`.

**System property (reaper process):**
```bash
-Daltcontainers.reaper.log.level=DEBUG
```

**Note:** This property is forwarded to the reaper process. Set it on the application JVM command line and it will be passed through.

---

## Complete default configuration

The bundled `altcontainers.properties` file contains all core defaults (the reaper-only settings
above are read directly by the reaper process):

```properties
# Altcontainers default configuration (classpath). Lowest precedence.
# Override per-user in ~/.altcontainers.properties or via ALTCONTAINERS_* env vars.
# All time-oriented values are in milliseconds.

# --- Reaper (resource-cleanup watchdog) ---
altcontainers.reaper.disabled=false
altcontainers.reaper.connection.timeout.ms=10000
altcontainers.reaper.startup.timeout.ms=10000
altcontainers.reaper.stop.timeout.ms=30000

# --- Container lifecycle defaults ---
altcontainers.container.startup.timeout.ms=60000
altcontainers.container.startup.readiness.poll.initial.ms=10
altcontainers.container.startup.readiness.poll.max.ms=500
altcontainers.container.startup.retry.backoff.multiplier.ms=1000
altcontainers.container.startup.retry.backoff.max.ms=5000
altcontainers.container.put.archive.pipe.buffer.bytes=65536

# --- Wait strategy probes ---
altcontainers.wait.port.probe.timeout.ms=500
altcontainers.wait.http.probe.timeout.ms=2000

# --- Image pull ---
altcontainers.image.pull.timeout.ms=300000

# --- Docker host ---
# Docker host URI (optional). Empty = use the Docker daemon defaults via docker-java.
# altcontainers.docker.host=

# --- Network creation parallelism ---
altcontainers.networks.parallelism=0
```

---

## Configuration methods summary

| Method | Scope | When to use |
|---|---|---|
| **System property** | Per-JVM | `-D` flags for any core key; Docker host, network parallelism |
| **Environment variable** | Process-wide | CI/CD pipelines, Docker environments, shell scripts |
| **User properties file** | Per-user | Developer workstation defaults (`~/.altcontainers.properties`) |
| **Classpath properties** | Altcontainers JAR | Bundled defaults; not intended for application overrides |
| **Reaper system property** | Per-JVM (forwarded) | `altcontainers.reaper.cleanup.max.attempts` and reaper log settings |

---

## Validation

All `AltcontainersProperties` keys are validated eagerly the first time
`AltcontainersProperties.instance()` is used (for example, when the first spec is built). Invalid
values fail with a `ContainerException`:

- **Duration values** must be positive (greater than zero)
- **Boolean values** must be `true` or `false`
- **Integer values** must be positive (greater than zero), with the exception of `altcontainers.networks.parallelism`, which must be zero or greater
- **Docker host** must be a valid URI with a supported scheme (validated when the Docker client is created)

Malformed properties files or invalid values (other than the Docker host, which is validated when
the Docker client is created) throw `ContainerException` on first access, not mid-startup. Reaper-only settings are validated by the reaper process at startup; an invalid
`altcontainers.reaper.cleanup.max.attempts` makes the reaper exit with status `1`, while an
unrecognized `altcontainers.reaper.log.level` falls back to `INFO`.

---

## Learn next

- [Retry and Backoff](retry-and-backoff)
- [Troubleshooting](troubleshooting)
- [API Overview](../api/intro)
