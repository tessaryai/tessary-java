// SPDX-License-Identifier: Apache-2.0
package ai.tessary;

import org.jspecify.annotations.Nullable;

/**
 * Rewrites or drops attribute values on Tessary's copy of each span and span event. Your other exporters see the
 * original values.
 *
 * <p>The value is a {@code String}, {@code Boolean}, {@code Long}, {@code Double}, or a {@code List} of one of those.
 * Return the value to send, which may be of another of those types, or {@code null} to drop the attribute. A value
 * whose redactor throws is dropped, never sent unredacted.
 */
@FunctionalInterface
public interface Redactor {

    @Nullable
    Object redact(String key, Object value);
}
