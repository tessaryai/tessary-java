// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** What every prompt carries besides its body. */
record PromptMetadata(
        String name,
        int version,
        Map<String, @Nullable Object> config,
        List<String> labels,
        List<String> tags,
        @Nullable String commitMessage,
        boolean fallback) {

    PromptMetadata {
        // Map.copyOf refuses null values, which JSON config may hold.
        config = Collections.unmodifiableMap(new LinkedHashMap<>(config));
        labels = List.copyOf(labels);
        tags = List.copyOf(tags);
    }

    static PromptMetadata fallback(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        return new PromptMetadata(name.strip(), 0, Map.of(), List.of(), List.of(), null, true);
    }
}
