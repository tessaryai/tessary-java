// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.boot;

import ai.tessary.Redactor;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Every {@link Redactor} bean, in order: each sees what the one before returned, and a {@code null} from any of them
 * drops the value. An exception propagates, so Tessary drops the value rather than sending it unredacted.
 */
final class RedactorChain implements Redactor {

    private final List<Redactor> redactors;

    RedactorChain(List<Redactor> redactors) {
        this.redactors = List.copyOf(redactors);
    }

    static @Nullable Redactor of(List<Redactor> redactors) {
        return switch (redactors.size()) {
            case 0 -> null;
            case 1 -> redactors.get(0);
            default -> new RedactorChain(redactors);
        };
    }

    @Override
    public @Nullable Object redact(String key, Object value) {
        Object current = value;
        for (Redactor redactor : redactors) {
            current = redactor.redact(key, current);
            if (current == null) {
                return null;
            }
        }
        return current;
    }
}
