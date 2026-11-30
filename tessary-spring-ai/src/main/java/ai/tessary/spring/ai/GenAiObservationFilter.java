// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.ai;

import ai.tessary.internal.GenAi;
import ai.tessary.internal.GenAiMessages;
import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.observation.ModelObservationContext;
import org.springframework.ai.observation.AiOperationMetadata;
import org.springframework.ai.tool.observation.ToolCallingObservationContext;

/**
 * Completes Spring AI's observations in the OpenTelemetry GenAI conventions as they stop, just before Micrometer copies
 * their key values onto the span. Spring AI records message content only in logs, writes the deprecated
 * {@code gen_ai.system}, and names tool attributes {@code spring.ai.tool.*}; this adds
 * {@code gen_ai.provider.name}, {@code gen_ai.conversation.id}, the {@code gen_ai.tool.*} attributes, and, when content
 * is recorded, {@code gen_ai.input.messages}, {@code gen_ai.output.messages}, {@code gen_ai.system_instructions},
 * {@code gen_ai.tool.call.arguments} and {@code gen_ai.tool.call.result}. Spring AI's own key values stay as they are.
 */
public final class GenAiObservationFilter implements ObservationFilter {

    /** Spring AI's advisor-context key for a chat memory's conversation id. */
    static final String CONVERSATION_ID_KEY = "chat_memory_conversation_id";

    private static final boolean CHAT_CLIENT_PRESENT =
            isPresent("org.springframework.ai.chat.client.observation.ChatClientObservationContext");

    private final BooleanSupplier recordsContent;

    /** {@code recordsContent} is read at each observation, so a change to the deployment's switch takes effect. */
    public GenAiObservationFilter(BooleanSupplier recordsContent) {
        this.recordsContent = recordsContent;
    }

    @Override
    public Observation.Context map(Observation.Context context) {
        try {
            if (context instanceof ChatModelObservationContext chat) {
                chat(chat);
            } else if (context instanceof ToolCallingObservationContext tool) {
                tool(tool);
            } else if (context instanceof ModelObservationContext<?, ?> model) {
                provider(context, model.getOperationMetadata());
            } else if (CHAT_CLIENT_PRESENT) {
                ChatClientSupport.map(context);
            }
        } catch (RuntimeException e) {
            // Telemetry never breaks the call it describes.
            java.util.logging.Logger.getLogger("ai.tessary")
                    .fine(() -> "tessary could not complete a Spring AI observation: " + e);
        }
        return context;
    }

    private void chat(ChatModelObservationContext context) {
        provider(context, context.getOperationMetadata());
        conversation(context);
        if (!recordsContent.getAsBoolean()) {
            return;
        }
        Prompt prompt = context.getRequest();
        List<String> system = new ArrayList<>();
        GenAiMessages input = GenAiMessages.create();
        for (Message message : prompt.getInstructions()) {
            if (message.getMessageType() == MessageType.SYSTEM) {
                if (message.getText() != null) {
                    system.add(message.getText());
                }
                continue;
            }
            addMessage(input, message);
        }
        if (!system.isEmpty()) {
            put(context, GenAi.SYSTEM_INSTRUCTIONS.getKey(), GenAiMessages.systemInstructions(system));
        }
        if (!input.isEmpty()) {
            put(context, GenAi.INPUT_MESSAGES.getKey(), input.toJson());
        }
        ChatResponse response = context.getResponse();
        if (response != null && !response.getResults().isEmpty()) {
            GenAiMessages output = GenAiMessages.create();
            for (Generation generation : response.getResults()) {
                GenAiMessages.Message message = output.message("assistant");
                assistantParts(message, generation.getOutput());
                if (generation.getMetadata().getFinishReason() != null) {
                    message.finishReason(
                            GenAi.finishReason(generation.getMetadata().getFinishReason()));
                }
            }
            put(context, GenAi.OUTPUT_MESSAGES.getKey(), output.toJson());
        }
    }

    private static void addMessage(GenAiMessages messages, Message message) {
        switch (message.getMessageType()) {
            case ASSISTANT -> assistantParts(messages.message("assistant"), (AssistantMessage) message);
            case TOOL -> {
                GenAiMessages.Message tool = messages.message("tool");
                for (ToolResponseMessage.ToolResponse response : ((ToolResponseMessage) message).getResponses()) {
                    tool.toolCallResponse(response.id(), response.responseData());
                }
            }
            default -> messages.message("user").text(message.getText());
        }
    }

    private static void assistantParts(GenAiMessages.Message message, AssistantMessage assistant) {
        message.text(assistant.getText());
        for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
            message.toolCall(call.id(), call.name(), call.arguments());
        }
    }

    private void tool(ToolCallingObservationContext context) {
        provider(context, context.getOperationMetadata());
        conversation(context);
        putIfAbsent(
                context, GenAi.TOOL_NAME.getKey(), context.getToolDefinition().name());
        putIfAbsent(
                context,
                GenAi.TOOL_DESCRIPTION.getKey(),
                context.getToolDefinition().description());
        putIfAbsent(context, GenAi.TOOL_CALL_ID.getKey(), context.getToolCallId());
        putIfAbsent(context, GenAi.TOOL_TYPE.getKey(), "function");
        if (recordsContent.getAsBoolean()) {
            putIfAbsent(context, GenAi.TOOL_CALL_ARGUMENTS.getKey(), context.getToolCallArguments());
            putIfAbsent(context, GenAi.TOOL_CALL_RESULT.getKey(), context.getToolCallResult());
        }
    }

    private static void provider(Observation.Context context, AiOperationMetadata metadata) {
        putIfAbsent(context, GenAi.PROVIDER_NAME.getKey(), GenAi.providerName(metadata.provider()));
    }

    /** A model or tool call inside a ChatClient call carries the ChatClient's conversation id. */
    private static void conversation(Observation.Context context) {
        if (!CHAT_CLIENT_PRESENT) {
            return;
        }
        ObservationView parent = context.getParentObservation();
        for (int depth = 0; parent != null && depth < 32; depth++) {
            String id = ChatClientSupport.conversationId(parent.getContextView());
            if (id != null) {
                putIfAbsent(context, GenAi.CONVERSATION_ID.getKey(), id);
                return;
            }
            parent = parent.getContextView() instanceof Observation.Context c ? c.getParentObservation() : null;
        }
    }

    static void putIfAbsent(Observation.Context context, String key, @Nullable String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        if (context.getLowCardinalityKeyValue(key) != null || context.getHighCardinalityKeyValue(key) != null) {
            return;
        }
        context.addHighCardinalityKeyValue(KeyValue.of(key, value));
    }

    private static void put(Observation.Context context, String key, String value) {
        context.addHighCardinalityKeyValue(KeyValue.of(key, value));
    }

    private static boolean isPresent(String className) {
        try {
            Class.forName(className, false, GenAiObservationFilter.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
