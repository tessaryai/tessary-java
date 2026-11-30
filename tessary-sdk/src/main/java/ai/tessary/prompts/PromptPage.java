// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.util.List;

/**
 * One page of a project's prompts, ordered by name.
 *
 * @param items the prompts on this page
 * @param page the page number, from 1
 * @param limit prompts per page
 * @param total every prompt matching the filters, across pages
 */
public record PromptPage(List<PromptSummary> items, int page, int limit, long total) {

    public PromptPage {
        items = List.copyOf(items);
    }
}
