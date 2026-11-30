// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.ai;

import ai.tessary.internal.GenAi;
import io.micrometer.observation.Observation;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.observation.ChatClientObservationContext;

/** ChatClient handling, in its own class so the filter loads without spring-ai-client-chat on the classpath. */
final class ChatClientSupport {

    private ChatClientSupport() {}

    static void map(Observation.Context context) {
        String id = conversationId(context);
        if (id != null) {
            GenAiObservationFilter.putIfAbsent(context, GenAi.CONVERSATION_ID.getKey(), id);
        }
    }

    static @Nullable String conversationId(Observation.ContextView context) {
        if (context instanceof ChatClientObservationContext chatClient
                && chatClient.getRequest().context().get(GenAiObservationFilter.CONVERSATION_ID_KEY)
                        instanceof String id
                && !id.isBlank()) {
            return id;
        }
        return null;
    }
}
