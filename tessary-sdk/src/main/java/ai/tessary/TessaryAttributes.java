// SPDX-License-Identifier: Apache-2.0
package ai.tessary;

import io.opentelemetry.api.common.AttributeKey;

/**
 * The span attributes the SDK writes. Session, user and conversation use the OpenTelemetry semantic-convention names;
 * the call site and the prompt link have no convention, so Tessary defines them under {@code tessary.*}.
 */
public final class TessaryAttributes {

    /** {@code session.id}: the session a span belongs to. */
    public static final AttributeKey<String> SESSION_ID = AttributeKey.stringKey("session.id");

    /** {@code user.id}: the end user a span acted for. */
    public static final AttributeKey<String> USER_ID = AttributeKey.stringKey("user.id");

    /** {@code gen_ai.conversation.id}: the conversation, or thread, a span belongs to. */
    public static final AttributeKey<String> CONVERSATION_ID = AttributeKey.stringKey("gen_ai.conversation.id");

    /** {@code tessary.call_site.id}: the place in your code an LLM call comes from. Set on LLM-call spans only. */
    public static final AttributeKey<String> CALL_SITE_ID = AttributeKey.stringKey("tessary.call_site.id");

    /** {@code tessary.prompt.name}: the managed prompt a span was produced from. */
    public static final AttributeKey<String> PROMPT_NAME = AttributeKey.stringKey("tessary.prompt.name");

    /** {@code tessary.prompt.version}: the version of that prompt, as a string. */
    public static final AttributeKey<String> PROMPT_VERSION = AttributeKey.stringKey("tessary.prompt.version");

    private TessaryAttributes() {}
}
