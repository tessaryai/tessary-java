// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import org.jspecify.annotations.Nullable;

/** The server answered 404: no prompt with that name, version, or label. */
public final class PromptNotFoundException extends PromptException {

    private static final long serialVersionUID = 1L;

    private final String name;
    private final @Nullable Integer version;
    private final @Nullable String label;

    public PromptNotFoundException(String message, String name, @Nullable Integer version, @Nullable String label) {
        super(message);
        this.name = name;
        this.version = version;
        this.label = label;
    }

    public String name() {
        return name;
    }

    public @Nullable Integer version() {
        return version;
    }

    public @Nullable String label() {
        return label;
    }
}
