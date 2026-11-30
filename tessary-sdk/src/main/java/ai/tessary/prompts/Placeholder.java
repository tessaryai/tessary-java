// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.util.Objects;

/**
 * A slot in a chat prompt that a list of messages fills at compile time, such as a conversation's history.
 *
 * @param name the variable whose value, a {@code List<ChatMessage>}, takes its place
 */
public record Placeholder(String name) implements ChatItem {

    public Placeholder {
        Objects.requireNonNull(name, "name");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("A placeholder needs a name");
        }
    }
}
