// SPDX-License-Identifier: Apache-2.0
/**
 * Managed prompts: fetch, cache, compile, and link them to traces.
 *
 * <p>{@link ai.tessary.prompts.PromptClient} reads prompts with a project ingest key and writes them with an admin key.
 * Reads are cached for 60 seconds by default; a stale prompt is served at once and refreshed in the background, and a
 * fallback you supply is returned when the server cannot answer.
 */
@NullMarked
package ai.tessary.prompts;

import org.jspecify.annotations.NullMarked;
