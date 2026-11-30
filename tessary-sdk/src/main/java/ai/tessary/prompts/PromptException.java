// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

/** Base class of every prompt failure: catch this to handle them all. */
public class PromptException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PromptException(String message) {
        super(message);
    }

    public PromptException(String message, Throwable cause) {
        super(message, cause);
    }
}
