// SPDX-License-Identifier: Apache-2.0
package ai.tessary.langchain4j;

import ai.tessary.internal.GenAiMessages;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** LangChain4j messages in the OpenTelemetry GenAI conventions' shape. */
final class Messages {

    private Messages() {}

    static void add(GenAiMessages messages, List<String> system, ChatMessage message) {
        if (message instanceof SystemMessage s) {
            system.add(s.text());
        } else if (message instanceof UserMessage u) {
            GenAiMessages.Message user = messages.message("user");
            for (Content content : u.contents()) {
                if (content instanceof TextContent text) {
                    user.text(text.text());
                }
            }
        } else if (message instanceof AiMessage ai) {
            assistant(messages.message("assistant"), ai);
        } else if (message instanceof ToolExecutionResultMessage tool) {
            messages.message("tool").toolCallResponse(tool.id(), tool.text());
        }
        // Custom messages have no conventional shape and are left out.
    }

    static void assistant(GenAiMessages.Message message, @Nullable AiMessage ai) {
        if (ai == null) {
            return;
        }
        message.reasoning(ai.thinking());
        message.text(ai.text());
        if (ai.hasToolExecutionRequests()) {
            for (ToolExecutionRequest request : ai.toolExecutionRequests()) {
                message.toolCall(request.id(), request.name(), request.arguments());
            }
        }
    }
}
