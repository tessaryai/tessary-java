// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import static org.assertj.core.api.Assertions.assertThat;

import ai.tessary.TessaryAttributes;
import ai.tessary.TessaryContext;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PromptLinkTest {

    private static TextPrompt fetched(String name, int version, String body) {
        return new TextPrompt(new PromptMetadata(name, version, Map.of(), List.of(), List.of(), null, false), body);
    }

    @Test
    void linkedPutsTheVersionInScopeAndAFallbackMasksAnOuterPrompt() {
        TextPrompt outer = fetched("outer", 4, "x");
        try (Scope a = outer.linked()) {
            assertThat(TessaryContext.current().promptAttributes())
                    .containsEntry("tessary.prompt.name", "outer")
                    .containsEntry("tessary.prompt.version", "4");
            // Bug: a fallback inherits the outer prompt's link, attributing its calls to a version it never used.
            try (Scope b = TextPrompt.fallback("inner", "y").linked()) {
                assertThat(TessaryContext.current().promptAttributes()).isEmpty();
            }
        }
    }

    @Test
    void linkSetsTheAttributesOnASpan() {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        Span span = provider.get("t").spanBuilder("s").startSpan();
        try (Scope ignored = span.makeCurrent()) {
            fetched("p", 2, "x").link();
        }
        span.end();
        SpanData data = exporter.getFinishedSpanItems().get(0);
        assertThat(data.getAttributes().get(TessaryAttributes.PROMPT_NAME)).isEqualTo("p");
        assertThat(data.getAttributes().get(TessaryAttributes.PROMPT_VERSION)).isEqualTo("2");
    }

    @Test
    void variablesAreListedOnceInOrderAndUnknownOnesStay() {
        TextPrompt prompt = fetched("p", 1, "{{ a }} and {{b}} and {{a}} and {{ }} and {{x y}} and {{c");
        assertThat(prompt.variables()).containsExactly("a", "b", "x y");
        assertThat(prompt.compile(java.util.Collections.singletonMap("a", null)))
                .startsWith(" and {{b}}");
        assertThat(prompt.compile(Map.of("a", "$1\\"))).startsWith("$1\\ and");
        assertThat(prompt.compile()).isEqualTo(prompt.body());
        assertThat(prompt.toString()).contains("p").doesNotContain("fallback");
        assertThat(TextPrompt.fallback("p", "x").toString()).contains("fallback");
        assertThat(prompt).isEqualTo(fetched("p", 1, prompt.body())).hasSameHashCodeAs(fetched("p", 1, prompt.body()));
        ChatPrompt chat = ChatPrompt.fallback("c", List.of(ChatMessage.user("{{q}}")));
        assertThat(chat.toString()).contains("fallback");
        assertThat(chat).isEqualTo(ChatPrompt.fallback("c", List.of(ChatMessage.user("{{q}}"))));
        assertThat(chat.hashCode())
                .isEqualTo(ChatPrompt.fallback("c", List.of(ChatMessage.user("{{q}}")))
                        .hashCode());
        assertThat(chat.labels()).isEmpty();
        assertThat(chat.tags()).isEmpty();
        assertThat(chat.config()).isEmpty();
        assertThat(chat.commitMessage()).isNull();
        assertThat(chat.type()).isEqualTo("chat");
    }
}
