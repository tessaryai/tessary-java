// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One prompt in a {@link PromptPage}.
 *
 * @param name the prompt's name
 * @param type {@code text} or {@code chat}
 * @param versions every version number, ascending
 * @param labels every label on any version, sorted, with {@code latest}
 * @param tags the prompt's tags
 * @param updatedAt when the prompt last changed
 * @param latestConfig the newest version's configuration
 */
public record PromptSummary(
        String name,
        String type,
        List<Integer> versions,
        List<String> labels,
        List<String> tags,
        Instant updatedAt,
        Map<String, @Nullable Object> latestConfig) {

    public PromptSummary {
        versions = List.copyOf(versions);
        labels = List.copyOf(labels);
        tags = List.copyOf(tags);
        // Map.copyOf refuses null values, which JSON config may hold.
        latestConfig = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(latestConfig));
    }
}
