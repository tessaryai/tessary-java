// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

/** One entry of a chat prompt: a {@link ChatMessage}, or a {@link Placeholder} that a list of messages fills. */
public sealed interface ChatItem permits ChatMessage, Placeholder {}
