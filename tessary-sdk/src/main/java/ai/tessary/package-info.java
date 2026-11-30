// SPDX-License-Identifier: Apache-2.0
/**
 * Send your agent's traces to Tessary over OpenTelemetry.
 *
 * <p>{@link ai.tessary.Tessary} exports spans to an instance's {@code /v1/traces}, either from an OpenTelemetry SDK it
 * builds or through a span processor you add to yours. {@link ai.tessary.TessaryContext} scopes a session, user,
 * conversation, call site or prompt to a block of code. Everything the SDK sends, a hand-written OpenTelemetry setup
 * could send too.
 */
@NullMarked
package ai.tessary;

import org.jspecify.annotations.NullMarked;
