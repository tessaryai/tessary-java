// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Filters and paging for {@link PromptClient#list(ListOptions)}. Every field is optional. */
public final class ListOptions {

    private final Map<String, String> query;

    private ListOptions(Map<String, String> query) {
        this.query = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(query));
    }

    public static ListOptions defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    Map<String, String> query() {
        return query;
    }

    @Nullable
    String name() {
        return query.get("name");
    }

    @Nullable
    String label() {
        return query.get("label");
    }

    public static final class Builder {
        private final Map<String, String> query = new LinkedHashMap<>();

        private Builder() {}

        /** The prompt with exactly this name. */
        public Builder name(String name) {
            query.put("name", Objects.requireNonNull(name, "name"));
            return this;
        }

        /** Prompts with a version carrying this label. */
        public Builder label(String label) {
            query.put("label", Objects.requireNonNull(label, "label"));
            return this;
        }

        public Builder tag(String tag) {
            query.put("tag", Objects.requireNonNull(tag, "tag"));
            return this;
        }

        /** The page, from 1. */
        public Builder page(int page) {
            if (page < 1) {
                throw new IllegalArgumentException("page starts at 1");
            }
            query.put("page", Integer.toString(page));
            return this;
        }

        /** Prompts per page. */
        public Builder limit(int limit) {
            if (limit < 1) {
                throw new IllegalArgumentException("limit must be at least 1");
            }
            query.put("limit", Integer.toString(limit));
            return this;
        }

        public Builder fromUpdatedAt(Instant from) {
            query.put("fromUpdatedAt", Objects.requireNonNull(from, "from").toString());
            return this;
        }

        public Builder toUpdatedAt(Instant to) {
            query.put("toUpdatedAt", Objects.requireNonNull(to, "to").toString());
            return this;
        }

        public ListOptions build() {
            return new ListOptions(query);
        }
    }
}
