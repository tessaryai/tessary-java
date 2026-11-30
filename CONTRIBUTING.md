# Contributing

Thanks for helping. Issues and pull requests are welcome.

## Rules the SDK keeps

1. **OpenTelemetry is the only transport.** The SDK sends spans over OTLP/HTTP to `/v1/traces` and reads prompts from
   `/v1/prompts`. It emits nothing a hand-written OpenTelemetry setup could not emit.
2. **Standard names first.** Spans use the OpenTelemetry GenAI and core semantic conventions. A `tessary.*` name is
   added only where no standard one exists, and it is documented before the SDK emits it.
3. **No translation between vocabularies.** Normalising OpenInference, OpenLLMetry and other dialects is the ingest
   pipeline's job. Tessary's span processor changes spans only to add Tessary's context or to remove what the
   application asked to keep private, and only on Tessary's copy. A framework module writes standard attributes from
   the framework's own objects (its prompt, response and tool call), never by renaming another vocabulary's attributes.
4. **No vendor's proprietary fields.** The SDK reads and writes standard OpenTelemetry attributes and `tessary.*`
   ones, never another product's own attributes or API shapes.
5. **Only what the product receives.** A feature ships here only once the Tessary server route that takes it exists.
6. **Nothing extra in the application's dependency tree.** The core depends on the OpenTelemetry API, SDK and OTLP
   exporter (with the JDK's HTTP client) and JSpecify. Framework modules declare their framework `optional`, so the
   application's own version is the one that runs.

## Working on it

```sh
mvn verify            # tests, coverage floors (90% line, 80% branch per module), formatting, -Werror
mvn spotless:apply    # format
```

CI also builds on Java 17, 21 and 25, packages sources and javadoc, and scans for secrets.

Every test names the bug it guards against in a `// Bug:` comment where the name alone does not. Keep that up for new
tests. Prefer the real thing over mocks: the prompt tests run against a local HTTP server, the Spring tests boot a real
Spring Boot application, and the LangChain4j tests drive a real AI Service.

Classes under `ai.tessary.internal` are not public API and may change in any release. Every package is
`@NullMarked`; mark what may be null with JSpecify's `@Nullable`.

New source files start with `// SPDX-License-Identifier: Apache-2.0`; `mvn spotless:apply` adds it.

## Releasing

Push a `v<major>.<minor>.<patch>` tag on a commit that is already on `main`. The release workflow checks that, runs
the tests on Java 17, 21 and 25, then, after a reviewer approves the `maven-central` environment, sets the version,
signs every artifact and uploads it to Maven Central. The upload stops at validation: press **Publish** on
central.sonatype.com (Deployments) to release it. A Central release can never be deleted or reused, so a tag whose
release failed after upload is never re-run; bump the patch and tag again. The poms stay on the next `-SNAPSHOT`
between releases.

Repository settings the workflow relies on: the `maven-central` environment with required reviewers, restricted to
`v*` tags, holding `CENTRAL_TOKEN_USERNAME`, `CENTRAL_TOKEN_PASSWORD`, `GPG_PRIVATE_KEY` and `GPG_PASSPHRASE`; and a
tag ruleset so only maintainers can push `v*` tags. Report security issues as `SECURITY.md` describes.

## License

By contributing you agree that your contributions are licensed under the [Apache License 2.0](LICENSE).
