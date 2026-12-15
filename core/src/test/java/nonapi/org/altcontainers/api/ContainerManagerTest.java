/*
 * Copyright (c) 2026-present Douglas Hoard
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nonapi.org.altcontainers.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.exception.DockerClientException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.Ports;
import java.io.IOException;
import java.nio.channels.ClosedByInterruptException;
import java.util.Map;
import org.altcontainers.api.BindMount;
import org.altcontainers.api.ContainerException;
import org.junit.jupiter.api.Test;

/**
 * Verifies the log stream error suppression guard used by the
 * {@code onError} callback in {@link ContainerManager#startLogStream}.
 */
class ContainerManagerTest {

    @Test
    void shouldClampDockerStopTimeoutToAtLeastOneSecond() {
        // A sub-second configured stop timeout must never produce a zero
        // timeout for the Docker stop API.
        assertThat(ContainerManager.dockerStopTimeoutSeconds(0)).isEqualTo(1);
        assertThat(ContainerManager.dockerStopTimeoutSeconds(1)).isEqualTo(1);
        assertThat(ContainerManager.dockerStopTimeoutSeconds(30)).isEqualTo(30);
    }

    @Test
    void shouldWrapLocalImageInspectDaemonErrorsInContainerException() {
        ContainerManager manager = ContainerManager.getInstance();
        DockerClientException daemonFailure = new DockerClientException("synthetic daemon failure");
        manager.setImageAvailabilityCheckerForTesting(image -> {
            throw daemonFailure;
        });
        try {
            assertThatThrownBy(() -> manager.checkImageAvailableLocally("missing-image:latest"))
                    .isInstanceOf(ContainerException.class)
                    .hasMessageContaining("Failed to inspect local image: missing-image:latest")
                    .hasCause(daemonFailure);
        } finally {
            manager.resetImageAvailabilityCheckerForTesting();
        }
    }

    @Test
    void shouldFailFastWhenPostStartInspectFails() {
        // A container id the daemon does not know: inspectAfterStart must not
        // swallow the failure and return empty port bindings (which would turn
        // into a full startup-timeout wait with a misleading diagnostic).
        assertThatThrownBy(() -> ContainerManager.getInstance().inspectAfterStart("definitely-missing-container-id"))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("definitely-missing-container-id");
    }

    @Test
    void shouldReturnTrueForDirectClosedByInterruptException() {
        ClosedByInterruptException ex = new ClosedByInterruptException();
        assertThat(ContainerManager.isClosedByInterrupt(ex)).isTrue();
    }

    @Test
    void shouldReturnTrueForWrappedClosedByInterruptException() {
        IOException ex = new IOException("wrapper", new ClosedByInterruptException());
        assertThat(ContainerManager.isClosedByInterrupt(ex)).isTrue();
    }

    @Test
    void shouldReturnTrueForDeeplyWrappedClosedByInterruptException() {
        RuntimeException ex = new RuntimeException(new IOException(new ClosedByInterruptException()));
        assertThat(ContainerManager.isClosedByInterrupt(ex)).isTrue();
    }

    @Test
    void shouldReturnFalseForUnrelatedException() {
        IOException ex = new IOException("some unrelated I/O error");
        assertThat(ContainerManager.isClosedByInterrupt(ex)).isFalse();
    }

    @Test
    void shouldReturnFalseForNull() {
        assertThat(ContainerManager.isClosedByInterrupt(null)).isFalse();
    }

    @Test
    void shouldSuppressErrorWhenLogHandleIsClosed() {
        ContainerManager.LogHandle handle = new ContainerManager.LogHandle();
        handle.close();
        assertThat(ContainerManager.shouldSuppressLogError(handle, new IOException("test")))
                .isTrue();
    }

    @Test
    void shouldSuppressErrorWhenExceptionIsClosedByInterrupt() {
        ContainerManager.LogHandle handle = new ContainerManager.LogHandle();
        assertThat(ContainerManager.shouldSuppressLogError(handle, new ClosedByInterruptException()))
                .isTrue();
    }

    @Test
    void shouldNotSuppressErrorForUnrelatedExceptionWithOpenHandle() {
        ContainerManager.LogHandle handle = new ContainerManager.LogHandle();
        assertThat(ContainerManager.shouldSuppressLogError(handle, new IOException("genuine stream error")))
                .isFalse();
    }

    @Test
    void parsePortBindingsShouldReturnEmptyMapWhenPortsIsNull() {
        assertThat(ContainerManager.parsePortBindings(null)).isEmpty();
    }

    @Test
    void parsePortBindingsShouldReturnEmptyMapWhenPortsHasNoBindings() {
        Ports ports = new Ports();
        assertThat(ContainerManager.parsePortBindings(ports)).isEmpty();
    }

    @Test
    void parsePortBindingsShouldReturnExpectedBindings() {
        Ports ports = new Ports();
        ports.bind(ExposedPort.tcp(80), Ports.Binding.bindPort(8080));
        ports.bind(ExposedPort.tcp(443), Ports.Binding.bindPort(8443));

        Map<Integer, Integer> result = ContainerManager.parsePortBindings(ports);
        assertThat(result).containsEntry(80, 8080).containsEntry(443, 8443).hasSize(2);
    }

    @Test
    void parsePortBindingsShouldThrowForNonNumericHostPortSpec() {
        Ports ports = new Ports();
        Ports.Binding badBinding = new Ports.Binding("0.0.0.0", "not-a-number");
        ports.bind(ExposedPort.tcp(80), badBinding);

        assertThatThrownBy(() -> ContainerManager.parsePortBindings(ports))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("not-a-number")
                .hasMessageContaining("80");
    }

    @Test
    void toBindShouldMapReadWriteBindMount() {
        Bind bind = ContainerManager.toBind(new BindMount("/host/dir", "/container/dir"));

        assertThat(bind.getPath()).isEqualTo("/host/dir");
        assertThat(bind.getVolume().getPath()).isEqualTo("/container/dir");
        assertThat(bind.getAccessMode()).isEqualTo(AccessMode.rw);
    }

    @Test
    void toBindShouldMapReadOnlyBindMount() {
        Bind bind = ContainerManager.toBind(new BindMount("/host/dir", "/container/dir", true));

        assertThat(bind.getPath()).isEqualTo("/host/dir");
        assertThat(bind.getVolume().getPath()).isEqualTo("/container/dir");
        assertThat(bind.getAccessMode()).isEqualTo(AccessMode.ro);
        assertThat(bind.toString()).isEqualTo("/host/dir:/container/dir:ro");
    }

    @Test
    void toBindShouldNotSplitHostPathContainingColon() {
        Bind bind = ContainerManager.toBind(new BindMount("/host/a:b", "/container"));

        assertThat(bind.getPath()).isEqualTo("/host/a:b");
        assertThat(bind.getVolume().getPath()).isEqualTo("/container");
    }

    @Test
    void pullTagShouldDefaultTaglessReferenceToLatest() {
        // The Docker pull API pulls every tag of a repository when the reference
        // has neither a tag nor a digest; container creation resolves it to latest.
        assertThat(ContainerManager.pullTag("busybox")).isEqualTo("latest");
        assertThat(ContainerManager.pullTag("library/busybox")).isEqualTo("latest");
        assertThat(ContainerManager.pullTag("docker.io/library/busybox")).isEqualTo("latest");
        assertThat(ContainerManager.pullTag("localhost:5000/busybox")).isEqualTo("latest");
    }

    @Test
    void pullTagShouldKeepExplicitTagOrDigest() {
        assertThat(ContainerManager.pullTag("busybox:1.36")).isNull();
        assertThat(ContainerManager.pullTag("library/busybox:1.36")).isNull();
        assertThat(ContainerManager.pullTag("localhost:5000/busybox:1.36")).isNull();
        assertThat(ContainerManager.pullTag("busybox@sha256:" + "0".repeat(64))).isNull();
        assertThat(ContainerManager.pullTag("busybox:1.36@sha256:" + "0".repeat(64)))
                .isNull();
    }
}
