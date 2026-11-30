// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.util.Objects;

/**
 * A chat message: a role such as {@code system}, {@code user} or {@code assistant}, and its text.
 *
 * @param role the speaker
 * @param content the text, which may hold {@code {{variables}}}
 */
public record ChatMessage(String role, String content) implements ChatItem {

    public ChatMessage {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(content, "content");
    }

    public static ChatMessage system(String content) {
        return new ChatMessage("system", content);
    }

    public static ChatMessage user(String content) {
        return new ChatMessage("user", content);
    }

    public static ChatMessage assistant(String content) {
        return new ChatMessage("assistant", content);
    }
}
