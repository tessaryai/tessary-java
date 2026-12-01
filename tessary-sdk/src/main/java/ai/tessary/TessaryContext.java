// SPDX-License-Identifier: Apache-2.0
package ai.tessary;

import ai.tessary.prompts.Prompt;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.ImplicitContextKeyed;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A session, user, conversation, call site and prompt scoped to a block of code.
 *
 * <pre>{@code
 * try (Scope ignored = TessaryContext.builder()
 *         .sessionId(call.id())
 *         .userId(customer.id())
 *         .callSite("refund-triage")
 *         .makeCurrent()) {
 *     agent.run(message);
 * }
 * }</pre>
 *
 * <p>Session, user and conversation go on every span started inside the block; the call site goes only on spans that
 * are LLM calls; the prompt link goes on every span. The values are added to Tessary's copy of each span only and never
 * overwrite a value the producer set. They live in the OpenTelemetry {@link Context}, never in baggage, so user ids
 * never travel in outgoing request headers. A nested block keeps the outer values it does not set.
 *
 * <p>{@link Builder#excluded(boolean) excluded(true)} keeps every span started inside the block out of Tessary's copy,
 * for work Tessary should not see: the application's other exporters still receive those spans.
 *
 * <p>The context follows OpenTelemetry's propagation: work you hand to another thread needs the context carried
 * along, with {@code Context.current().wrap(runnable)} or {@code Context.taskWrapping(executor)}.
 */
public final class TessaryContext implements ImplicitContextKeyed {

    private static final ContextKey<TessaryContext> KEY = ContextKey.named("tessary.context");
    private static final TessaryContext EMPTY = new TessaryContext(null, null, null, null, null, false);

    private final @Nullable String sessionId;
    private final @Nullable String userId;
    private final @Nullable String conversationId;
    private final @Nullable String callSite;
    // null: no prompt set here; empty: a fallback prompt that links nothing and masks an outer prompt.
    private final @Nullable Map<String, String> promptAttributes;
    private final boolean excluded;

    private TessaryContext(
            @Nullable String sessionId,
            @Nullable String userId,
            @Nullable String conversationId,
            @Nullable String callSite,
            @Nullable Map<String, String> promptAttributes,
            boolean excluded) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.conversationId = conversationId;
        this.callSite = callSite;
        this.promptAttributes = promptAttributes;
        this.excluded = excluded;
    }

    /** The values in scope on the current thread; empty when none are. */
    public static TessaryContext current() {
        return fromContext(Context.current());
    }

    /** The values stored in {@code context}; empty when none are. */
    public static TessaryContext fromContext(Context context) {
        TessaryContext found = context.get(KEY);
        return found == null ? EMPTY : found;
    }

    /** A builder that starts from the values in scope, so a nested block keeps what it does not set. */
    public static Builder builder() {
        return current().toBuilder();
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    @Override
    public Context storeInContext(Context context) {
        return context.with(KEY, this);
    }

    public @Nullable String sessionId() {
        return sessionId;
    }

    public @Nullable String userId() {
        return userId;
    }

    public @Nullable String conversationId() {
        return conversationId;
    }

    public @Nullable String callSite() {
        return callSite;
    }

    /** The prompt link for spans in scope: empty when none applies. */
    public Map<String, String> promptAttributes() {
        return promptAttributes == null ? Map.of() : promptAttributes;
    }

    /** Whether spans started in scope stay out of Tessary's copy. */
    public boolean isExcluded() {
        return excluded;
    }

    public boolean isEmpty() {
        return !excluded
                && sessionId == null
                && userId == null
                && conversationId == null
                && callSite == null
                && (promptAttributes == null || promptAttributes.isEmpty());
    }

    @Override
    public boolean equals(@Nullable Object o) {
        return o instanceof TessaryContext other
                && Objects.equals(sessionId, other.sessionId)
                && Objects.equals(userId, other.userId)
                && Objects.equals(conversationId, other.conversationId)
                && Objects.equals(callSite, other.callSite)
                && Objects.equals(promptAttributes, other.promptAttributes)
                && excluded == other.excluded;
    }

    @Override
    public int hashCode() {
        return Objects.hash(sessionId, userId, conversationId, callSite, promptAttributes, excluded);
    }

    @Override
    public String toString() {
        // User and session ids are identifiers of people; they stay out of logs.
        return "TessaryContext{callSite=" + callSite + ", prompt=" + promptAttributes() + ", excluded=" + excluded
                + "}";
    }

    /** Builds a {@link TessaryContext}. A {@code null} argument keeps the value the builder started from. */
    public static final class Builder {
        private @Nullable String sessionId;
        private @Nullable String userId;
        private @Nullable String conversationId;
        private @Nullable String callSite;
        private @Nullable Map<String, String> promptAttributes;
        private boolean excluded;

        private Builder(TessaryContext from) {
            this.sessionId = from.sessionId;
            this.userId = from.userId;
            this.conversationId = from.conversationId;
            this.callSite = from.callSite;
            this.promptAttributes = from.promptAttributes;
            this.excluded = from.excluded;
        }

        /** {@code session.id} on every span in scope. */
        public Builder sessionId(@Nullable String sessionId) {
            if (sessionId != null) {
                this.sessionId = sessionId;
            }
            return this;
        }

        /** {@code user.id} on every span in scope. */
        public Builder userId(@Nullable String userId) {
            if (userId != null) {
                this.userId = userId;
            }
            return this;
        }

        /** {@code gen_ai.conversation.id} on every span in scope. */
        public Builder conversationId(@Nullable String conversationId) {
            if (conversationId != null) {
                this.conversationId = conversationId;
            }
            return this;
        }

        /** {@code tessary.call_site.id} on the LLM-call spans in scope. */
        public Builder callSite(@Nullable String callSite) {
            if (callSite != null) {
                this.callSite = callSite;
            }
            return this;
        }

        /**
         * Links every span in scope to {@code prompt}. A fallback prompt links nothing and masks a prompt set by an
         * outer block.
         */
        public Builder prompt(@Nullable Prompt prompt) {
            if (prompt != null) {
                this.promptAttributes = Map.copyOf(prompt.spanAttributes());
            }
            return this;
        }

        /** Links every span in scope to a prompt kept outside Tessary. {@code version} may be {@code null}. */
        public Builder prompt(String name, @Nullable String version) {
            Objects.requireNonNull(name, "name");
            if (name.isBlank()) {
                throw new IllegalArgumentException("name must not be blank");
            }
            Map<String, String> attributes = new LinkedHashMap<>();
            attributes.put(TessaryAttributes.PROMPT_NAME.getKey(), name);
            if (version != null) {
                attributes.put(TessaryAttributes.PROMPT_VERSION.getKey(), version);
            }
            this.promptAttributes = Map.copyOf(attributes);
            return this;
        }

        /**
         * {@code true} keeps every span started in scope out of Tessary's copy; the application's other exporters still
         * receive them. {@code false} sends them again inside an excluded block. A span started with
         * {@code setNoParent()} does not see the scope, so start a new trace with
         * {@code setParent(Context.current().with(Span.getInvalid()))} instead.
         */
        public Builder excluded(boolean excluded) {
            this.excluded = excluded;
            return this;
        }

        public TessaryContext build() {
            return new TessaryContext(sessionId, userId, conversationId, callSite, promptAttributes, excluded);
        }

        /** Shorthand for {@code build().makeCurrent()}. */
        public io.opentelemetry.context.Scope makeCurrent() {
            return build().makeCurrent();
        }
    }
}
