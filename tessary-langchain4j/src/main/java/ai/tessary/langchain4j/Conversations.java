// SPDX-License-Identifier: Apache-2.0
package ai.tessary.langchain4j;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The chat memory id of each AI Service invocation in flight, keyed by invocation id. Chat-model listener contexts carry
 * only the invocation id, so this is how a model call learns its conversation. Bounded, so an invocation whose
 * completion event never arrives cannot grow it forever.
 */
final class Conversations {

    private static final int MAX = 10_000;

    private final Map<UUID, String> byInvocation = new LinkedHashMap<>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, String> eldest) {
            return size() > MAX;
        }
    };

    /** LangChain4j's id when an AI Service method has no {@code @MemoryId}; it names no conversation. */
    static final String DEFAULT_MEMORY_ID = "default";

    static @Nullable String conversationId(@Nullable Object memoryId) {
        if (memoryId == null) {
            return null;
        }
        String id = memoryId.toString();
        return id.isBlank() || id.equals(DEFAULT_MEMORY_ID) ? null : id;
    }

    synchronized void started(@Nullable UUID invocationId, @Nullable Object memoryId) {
        String id = conversationId(memoryId);
        if (invocationId != null && id != null) {
            byInvocation.put(invocationId, id);
        }
    }

    synchronized void finished(@Nullable UUID invocationId) {
        if (invocationId != null) {
            byInvocation.remove(invocationId);
        }
    }

    synchronized @Nullable String get(@Nullable UUID invocationId) {
        return invocationId == null ? null : byInvocation.get(invocationId);
    }

    synchronized int size() {
        return byInvocation.size();
    }
}
