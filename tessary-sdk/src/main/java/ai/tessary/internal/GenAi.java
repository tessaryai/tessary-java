// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import io.opentelemetry.api.common.AttributeKey;
import java.util.List;
import java.util.Locale;

/**
 * OpenTelemetry GenAI semantic-convention attribute names the integrations write, kept here rather than taken from the
 * incubating semconv artifact, whose names change between releases. Not part of the public API.
 */
public final class GenAi {

    public static final AttributeKey<String> OPERATION_NAME = AttributeKey.stringKey("gen_ai.operation.name");
    public static final AttributeKey<String> PROVIDER_NAME = AttributeKey.stringKey("gen_ai.provider.name");
    public static final AttributeKey<String> REQUEST_MODEL = AttributeKey.stringKey("gen_ai.request.model");
    public static final AttributeKey<Double> REQUEST_TEMPERATURE = AttributeKey.doubleKey("gen_ai.request.temperature");
    public static final AttributeKey<Double> REQUEST_TOP_P = AttributeKey.doubleKey("gen_ai.request.top_p");
    public static final AttributeKey<Double> REQUEST_TOP_K = AttributeKey.doubleKey("gen_ai.request.top_k");
    public static final AttributeKey<Long> REQUEST_MAX_TOKENS = AttributeKey.longKey("gen_ai.request.max_tokens");
    public static final AttributeKey<Double> REQUEST_FREQUENCY_PENALTY =
            AttributeKey.doubleKey("gen_ai.request.frequency_penalty");
    public static final AttributeKey<Double> REQUEST_PRESENCE_PENALTY =
            AttributeKey.doubleKey("gen_ai.request.presence_penalty");
    public static final AttributeKey<List<String>> REQUEST_STOP_SEQUENCES =
            AttributeKey.stringArrayKey("gen_ai.request.stop_sequences");
    public static final AttributeKey<String> RESPONSE_ID = AttributeKey.stringKey("gen_ai.response.id");
    public static final AttributeKey<String> RESPONSE_MODEL = AttributeKey.stringKey("gen_ai.response.model");
    public static final AttributeKey<List<String>> RESPONSE_FINISH_REASONS =
            AttributeKey.stringArrayKey("gen_ai.response.finish_reasons");
    public static final AttributeKey<Long> USAGE_INPUT_TOKENS = AttributeKey.longKey("gen_ai.usage.input_tokens");
    public static final AttributeKey<Long> USAGE_OUTPUT_TOKENS = AttributeKey.longKey("gen_ai.usage.output_tokens");
    public static final AttributeKey<String> INPUT_MESSAGES = AttributeKey.stringKey("gen_ai.input.messages");
    public static final AttributeKey<String> OUTPUT_MESSAGES = AttributeKey.stringKey("gen_ai.output.messages");
    public static final AttributeKey<String> SYSTEM_INSTRUCTIONS = AttributeKey.stringKey("gen_ai.system_instructions");
    public static final AttributeKey<String> CONVERSATION_ID = AttributeKey.stringKey("gen_ai.conversation.id");
    public static final AttributeKey<String> TOOL_NAME = AttributeKey.stringKey("gen_ai.tool.name");
    public static final AttributeKey<String> TOOL_CALL_ID = AttributeKey.stringKey("gen_ai.tool.call.id");
    public static final AttributeKey<String> TOOL_TYPE = AttributeKey.stringKey("gen_ai.tool.type");
    public static final AttributeKey<String> TOOL_DESCRIPTION = AttributeKey.stringKey("gen_ai.tool.description");
    public static final AttributeKey<String> TOOL_CALL_ARGUMENTS = AttributeKey.stringKey("gen_ai.tool.call.arguments");
    public static final AttributeKey<String> TOOL_CALL_RESULT = AttributeKey.stringKey("gen_ai.tool.call.result");
    public static final AttributeKey<String> ERROR_TYPE = AttributeKey.stringKey("error.type");

    private GenAi() {}

    /**
     * A provider name in the conventions' well-known values ({@code openai}, {@code anthropic}, {@code aws.bedrock},
     * ...), from a framework's own spelling of it. Unknown names are lower-cased with separators as underscores.
     */
    public static String providerName(String framework) {
        String key =
                framework.strip().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (key) {
            case "open_ai", "openai" -> "openai";
            case "azure_open_ai", "azure_openai", "azure" -> "azure.ai.openai";
            case "anthropic" -> "anthropic";
            case "amazon_bedrock", "bedrock", "bedrock_converse", "aws_bedrock" -> "aws.bedrock";
            case "google_ai_gemini", "google_genai", "gemini" -> "gcp.gemini";
            case "google_vertex_ai_gemini", "google_vertex_ai_anthropic", "vertex_ai", "vertexai" -> "gcp.vertex_ai";
            case "mistral_ai", "mistralai", "mistral" -> "mistral_ai";
            case "ollama" -> "ollama";
            case "watsonx", "watsonx_ai" -> "ibm.watsonx.ai";
            case "cohere" -> "cohere";
            case "deepseek" -> "deepseek";
            case "groq" -> "groq";
            case "perplexity" -> "perplexity";
            case "microsoft_foundry", "azure_ai_inference" -> "azure.ai.inference";
            case "github_models" -> "github_models";
            default -> key;
        };
    }

    /** A finish reason in the conventions' spelling: {@code stop}, {@code length}, {@code tool_call}, ... */
    public static String finishReason(String framework) {
        String key = framework.strip().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "tool_execution", "tool_calls", "tool_use", "function_call" -> "tool_call";
            case "max_tokens" -> "length";
            case "end_turn", "stop_sequence" -> "stop";
            default -> key;
        };
    }
}
