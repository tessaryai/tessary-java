# tessary-java

The Java SDK for [Tessary](https://tessary.ai). It sends your agent's traces to Tessary over OpenTelemetry and
fetches the prompts you manage there.

The SDK is a convenience layer over OpenTelemetry. Everything it sends, a hand-written OpenTelemetry setup could send
too, so you can drop it at any point and keep the same data. The core adds no OkHttp, Kotlin or JSON library to your
application: spans go out over the JDK's HTTP client.

Java 17 or newer. Apache-2.0.

## Install

Import the BOM, then add the modules you need. Keep every `tessary-*` artifact on the same version, which the BOM
does for you: the integration modules share internals with the core.

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>ai.tessary</groupId>
      <artifactId>tessary-bom</artifactId>
      <version>0.1.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
```

| Module | For |
|---|---|
| `tessary-sdk` | Any JVM application: tracing, context, privacy, flush, and prompts. |
| `tessary-spring-boot-starter` | Spring Boot 4 applications. |
| `tessary-spring-ai` | Spring AI 2.x, on top of the starter. |
| `tessary-langchain4j` | LangChain4j 1.x, with or without Spring. |

## Quick start

```sh
export TESSARY_ENDPOINT=https://app.tessary.ai   # or your own instance's origin
export TESSARY_TOKEN=...                          # a project ingest key
```

If your application has no OpenTelemetry SDK yet, let Tessary build one:

```java
Tessary tessary = Tessary.builder()
        .serviceName("support-agent")
        .buildAndRegisterGlobal();

try (Scope ignored = TessaryContext.builder()
        .sessionId(call.id())
        .userId(customer.id())
        .callSite("refund-triage")
        .makeCurrent()) {
    reply = agent.run(message);
}
```

If it already builds one, add Tessary's processor. Your other exporters are left alone:

```java
Tessary tessary = Tessary.builder().build();
SdkTracerProvider provider = SdkTracerProvider.builder()
        .addSpanProcessor(tessary.spanProcessor())
        .addSpanProcessor(yourOtherProcessor)
        .build();
```

With the OpenTelemetry Java agent or `opentelemetry-sdk-extension-autoconfigure`, put `tessary-sdk` on the classpath
(for the agent, as an extension) and set `TESSARY_TOKEN`: Tessary adds its processor itself.

The endpoint and token come from the builder, or else the system properties `tessary.endpoint` and `tessary.token`,
or else `TESSARY_ENDPOINT` and `TESSARY_TOKEN`. Spans go to `<origin>/v1/traces`, gzipped.

## What it does

| Feature | What it does |
|---|---|
| `Tessary` | Builds an SDK that exports to Tessary, or a span processor to add to yours, from the endpoint and an ingest token. |
| `TessaryContext` | Scopes `session.id`, `user.id`, `gen_ai.conversation.id`, a call site and a prompt to a block of code. Session, user and conversation go on every span started inside it; the call site, `tessary.call_site.id`, goes only on LLM-call spans; the prompt link goes on every span. The values are added to Tessary's copy of each span only, never overwrite a value the producer set, and live in the OpenTelemetry context rather than baggage, so user ids never travel in outgoing request headers. Work handed to another thread needs the context carried, with `Context.current().wrap(...)` or `Context.taskWrapping(executor)`. `excluded(true)` keeps every span started inside the block out of Tessary's copy while your other exporters still get them, for work Tessary should not see, such as a backend's own processing of the traces it sends. A span started with `setNoParent()` sees no scope; start a new trace with `setParent(Context.current().with(Span.getInvalid()))` instead. A span that sees no scope in its context takes the one its parent span started with while that parent is open, so a scope handed only to `setParent(...)` still reaches the children of a span made current with `span.makeCurrent()`. |
| Content capture | `captureContent(true)` or `(false)` sets the OpenTelemetry Java instrumentations' `otel.instrumentation.genai.capture-message-content` unless the deployment already set it. With capture off, Tessary's copy of every span also loses message, prompt, tool, retrieval and reranker content, and errors lose their message, stack trace and status text, whatever the instrumentations recorded. Left unset, Tessary changes nothing, and the Spring AI and LangChain4j integrations record no content, as the OpenTelemetry Java instrumentations default to. |
| `Redactor` | Called with each attribute's key and value on Tessary's copy of spans and span events. It returns the value to send, or `null` to drop it. A value whose redactor throws is dropped, never sent unredacted. |
| `SpanFilter` | Decides which spans reach Tessary, called with each span as it ends. `SpanFilter.instrumentationScopes("com.example.agents")` keeps only your own tracers' spans, for an application whose provider also carries HTTP and database spans. Your other exporters still get every span; a filter that throws keeps the span out. With Spring Boot, every `SpanFilter` bean must accept a span. |
| `flush` | Exports everything queued within a deadline and reports what happened since the previous flush: exported, failed, dropped, still pending, and whether it timed out. |
| `PromptClient` | Managed prompts: `get`, `list`, `create`, `updateLabels`, `delete`, `clearCache`. Reads use the ingest token; writes need an admin key from `TESSARY_ADMIN_TOKEN`. `get` caches for 60 seconds, refreshes stale prompts in the background, shares one fetch between concurrent cold reads, and returns a fallback you supply when the server cannot answer. Prompts compile `{{variables}}` and chat placeholders, and `prompt.linked()` links every span in a block to that version. |

### Privacy

```java
Pattern email = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.]+");

Tessary tessary = Tessary.builder()
        .captureContent(false)
        .redactor((key, value) -> {
            if (key.equals("enduser.phone")) {
                return null;
            }
            return value instanceof String s ? email.matcher(s).replaceAll("[email]") : value;
        })
        .build();
```

### Flushing in short-lived processes

```java
FlushResult result = tessary.flush(Duration.ofSeconds(5));
if (!result.ok()) {
    log.warn("tessary: {}", result);
}
```

### Prompts

```java
PromptClient prompts = tessary.prompts();

TextPrompt prompt = prompts.getText("refund-triage",
        GetOptions.builder().fallback("You handle refunds for {{store}}.").build());
try (Scope ignored = prompt.linked()) {
    reply = model.chat(prompt.compile(Map.of("store", "Acme")));
}

prompts.create(CreatePromptRequest.text("refund-triage",
                "You handle refunds for {{store}}. Ask for the order number first.")
        .labels(List.of("staging"))
        .commitMessage("Ask for the order number first")
        .build());
prompts.updateLabels("refund-triage", 8, List.of("production"), List.of());
```

A prompt kept in your own code can still be linked to traces:
`TessaryContext.builder().prompt("refund-triage", "v12").makeCurrent()`.

## Spring Boot

Add `tessary-spring-boot-starter` and set `tessary.token` (or `TESSARY_TOKEN`) and `tessary.endpoint`. Tessary joins
the OpenTelemetry SDK Spring Boot configures through an `SdkTracerProviderBuilderCustomizer`, so your own exporters
keep running, and a `PromptClient` bean is available.

| Property | Default | What it does |
|---|---|---|
| `tessary.enabled` | `true` | Turns Tessary off without removing the dependency. |
| `tessary.endpoint`, `tessary.token`, `tessary.admin-token` | | As above. Nothing is configured until a token is set. |
| `tessary.capture-content` | unset | As `captureContent` above. |
| `tessary.export-timeout` | `10s` | How long one export request may take. |

In a Spring Boot application the starter uses Spring Boot's own OTLP sender (OkHttp). If you also add
`tessary-langchain4j`, or `tessary-sdk` directly, exclude the core's JDK sender from it, or OpenTelemetry finds two
senders, warns "Multiple HttpSenderProvider found" and picks one at random:

```xml
<dependency>
  <groupId>ai.tessary</groupId>
  <artifactId>tessary-langchain4j</artifactId>
  <exclusions>
    <exclusion>
      <groupId>io.opentelemetry</groupId>
      <artifactId>opentelemetry-exporter-sender-jdk</artifactId>
    </exclusion>
  </exclusions>
</dependency>
```

Every `Redactor` bean applies, in bean order: each sees what the one before returned, and `null` from any of them
drops the value. Tessary stays off while `tessary.token` is unset or blank.

**Sampling.** Tessary receives only the traces your sampler keeps, and Spring Boot keeps one trace in ten by default.
To send every agent run to Tessary, raise the probability in your own configuration:

```yaml
management:
  tracing:
    sampling:
      probability: 1.0
```

The setting applies to every exporter in the application, not only Tessary's, so choose the rate with your other
tracing backends in mind.

## Spring AI

Add `tessary-spring-ai` next to the starter. Spring AI's observations become spans already, but Spring AI writes
message content only to logs, uses the deprecated `gen_ai.system`, names its tool attributes `spring.ai.tool.*`, and
keeps the conversation id on the ChatClient span. This module adds, as each observation stops:

- `gen_ai.provider.name` on model and tool spans;
- `gen_ai.conversation.id` from the ChatClient's chat memory, on the ChatClient span and on every model and tool span
  under it;
- `gen_ai.tool.name`, `gen_ai.tool.call.id`, `gen_ai.tool.type` and `gen_ai.tool.description` on tool spans;
- when content is recorded, `gen_ai.input.messages`, `gen_ai.output.messages`, `gen_ai.system_instructions`,
  `gen_ai.tool.call.arguments` and `gen_ai.tool.call.result`, in the GenAI conventions' role-and-parts shape.

Spring AI's own attributes stay as they are. `tessary.spring-ai.enabled=false` turns it off.

**Content is off by default.** These attributes go on the application's own spans, so every tracing backend the
application has receives them, not only Tessary. They are added only with `tessary.capture-content=true`, or when the
deployment turns on OpenTelemetry's `otel.instrumentation.genai.capture-message-content` (as a system property, an
environment variable, or in Spring configuration). This differs from the Python
SDK, where content is recorded unless turned off, because OpenTelemetry's Java instrumentations keep it off by
default.

## LangChain4j

```java
TessaryLangChain4j lc4j = TessaryLangChain4j.create(tessary);   // Tessary built the SDK, or the Java agent did

ChatModel model = OpenAiChatModel.builder()
        .apiKey(key)
        .modelName("gpt-5")
        .listeners(List.of(lc4j.chatModelListener()))
        .build();

Assistant assistant = lc4j.instrument(AiServices.builder(Assistant.class))
        .chatModel(model)
        .tools(new OrderTools())
        .chatMemoryProvider(id -> MessageWindowChatMemory.withMaxMessages(20))
        .build();
```

The chat-model listener makes a `chat {model}` span per model call, with the request parameters, response id and
model, finish reason, token usage, and, when content is recorded, the messages. Streaming calls that finish on another
thread end the right span. `instrument` adds an `execute_tool {name}` span per tool call and gives every span of an AI
Service invocation its `@MemoryId` as `gen_ai.conversation.id`. Message content follows the same default as Spring
AI's: off unless `captureContent(true)` or the OpenTelemetry switch turns it on. The spans are not made current, so
work done inside a tool does not nest under its `execute_tool` span.

In a Spring Boot application, build it from Spring's `OpenTelemetry` bean, which runs Tessary's processor, and expose
the listener as a `ChatModelListener` bean; the LangChain4j model auto-configuration picks it up:

```java
@Bean
TessaryLangChain4j tessaryLangChain4j(OpenTelemetry openTelemetry, Tessary tessary) {
    return TessaryLangChain4j.create(openTelemetry, tessary);
}

@Bean
ChatModelListener tessaryChatModelListener(TessaryLangChain4j tessaryLangChain4j) {
    return tessaryLangChain4j.chatModelListener();
}
```

`TessaryLangChain4j.create(tessary)` there would fail: Spring Boot registers no global OpenTelemetry, and spans would
otherwise go nowhere.

LangChain4j keeps one before-tool and one after-tool hook per AI Service builder. If you set your own, pass them to
`instrument(builder, yourBefore, yourAfter)` so both run; setting a hook after `instrument(builder)` replaces
Tessary's.

## What goes on the wire

Spans use the OpenTelemetry GenAI and core semantic conventions. Where those have no name, Tessary defines one under
`tessary.*`: `tessary.call_site.id`, and the `tessary.prompt.name` and `tessary.prompt.version` pair that links a span
to a managed prompt. The SDK never translates one instrumentation's vocabulary into another; Tessary's ingest reads
the common ones as they are. See the [ingestion contract](https://docs.tessary.ai/reference/ingestion-contract) and
the [instrumentation guide](https://docs.tessary.ai/instrument/overview).

## Development

```sh
mvn verify            # tests, coverage floors, formatting
mvn spotless:apply    # format
```

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[Apache License 2.0](LICENSE).
