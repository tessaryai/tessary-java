// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class TessaryPropertiesTest {

    @Test
    void defaultsAreOnWithContentLeftAlone() {
        TessaryProperties properties = new TessaryProperties();
        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.getCaptureContent()).isNull();
        assertThat(properties.getExportTimeout()).isEqualTo(Duration.ofSeconds(10));

        properties.setEnabled(false);
        properties.setEndpoint("https://t.example");
        properties.setToken("t");
        properties.setAdminToken("a");
        properties.setCaptureContent(true);
        properties.setExportTimeout(Duration.ofSeconds(3));
        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.getEndpoint()).isEqualTo("https://t.example");
        assertThat(properties.getToken()).isEqualTo("t");
        assertThat(properties.getAdminToken()).isEqualTo("a");
        assertThat(properties.getCaptureContent()).isTrue();
        assertThat(properties.getExportTimeout()).isEqualTo(Duration.ofSeconds(3));
    }
}
