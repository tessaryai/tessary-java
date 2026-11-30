// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

/** The server refused the request: any non-2xx answer other than 404 and a redirect. */
public final class PromptApiException extends PromptException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String code;
    private final String serverMessage;

    public PromptApiException(int status, String code, String serverMessage) {
        super(status + " " + code + ": " + serverMessage);
        this.status = status;
        this.code = code;
        this.serverMessage = serverMessage;
    }

    /** The HTTP status. */
    public int status() {
        return status;
    }

    /** The error code the server sent, such as {@code prompts.not_allowed}, or {@code http_<status>}. */
    public String code() {
        return code;
    }

    /** The server's message, without the status and code. */
    public String serverMessage() {
        return serverMessage;
    }
}
