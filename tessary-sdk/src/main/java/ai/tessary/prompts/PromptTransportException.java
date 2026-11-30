// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

/** No usable answer: a timeout, a connection failure, a redirect, or an unreadable body. */
public final class PromptTransportException extends PromptException {

    private static final long serialVersionUID = 1L;

    public PromptTransportException(String message) {
        super(message);
    }

    public PromptTransportException(String message, Throwable cause) {
        super(message, cause);
    }
}
