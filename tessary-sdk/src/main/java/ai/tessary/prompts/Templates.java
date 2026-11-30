// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The one variable syntax, shared with the server and the Prompts page. */
final class Templates {

    // Any trimmed, non-blank text with no brace between double braces. The name starts and ends on a non-space, so a
    // long unclosed {{ scans in linear time. Unicode classes, so a non-breaking space trims as it does on the server.
    static final Pattern VARIABLE =
            Pattern.compile("\\{\\{\\s*([^{}\\s][^{}]*[^{}\\s]|[^{}\\s])\\s*}}", Pattern.UNICODE_CHARACTER_CLASS);

    private Templates() {}

    /** Replaces each known variable; an unknown one stays as written, and {@code null} becomes empty. */
    static String render(String template, Map<String, ? extends @Nullable Object> variables) {
        Matcher matcher = VARIABLE.matcher(template);
        StringBuilder out = new StringBuilder(template.length());
        while (matcher.find()) {
            String name = matcher.group(1);
            String replacement;
            if (!variables.containsKey(name)) {
                replacement = matcher.group(0);
            } else {
                Object value = variables.get(name);
                replacement = value == null ? "" : value.toString();
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    static void scan(String template, List<String> seen) {
        Matcher matcher = VARIABLE.matcher(template);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!seen.contains(name)) {
                seen.add(name);
            }
        }
    }
}
