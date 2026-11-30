// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** The SDK's own version, for the User-Agent, from a resource Maven fills in at build time. */
final class Version {

    static final String VALUE = read();

    private Version() {}

    private static String read() {
        try (InputStream in = Version.class.getResourceAsStream("/ai/tessary/version.properties")) {
            if (in == null) {
                return "unknown";
            }
            Properties properties = new Properties();
            properties.load(in);
            String version = properties.getProperty("version");
            return version == null || version.startsWith("${") ? "unknown" : version;
        } catch (IOException e) {
            return "unknown";
        }
    }
}
