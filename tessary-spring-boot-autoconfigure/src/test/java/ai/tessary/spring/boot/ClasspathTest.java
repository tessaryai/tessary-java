// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.common.export.HttpSenderProvider;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

class ClasspathTest {

    @Test
    void aSpringBootAppHasExactlyOneOtlpHttpSender() {
        // Bug: the SDK's JDK sender and Boot's OkHttp sender both register, and OpenTelemetry warns at every startup.
        assertThat(ServiceLoader.load(HttpSenderProvider.class).stream().count())
                .isEqualTo(1);
    }
}
