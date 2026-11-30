// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.boot;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/**
 * Matches when {@code tessary.token} has text. A blank value, as {@code TESSARY_TOKEN=""} or
 * {@code tessary.token=${TESSARY_TOKEN:}} in a deployment template produces, leaves Tessary off rather than failing
 * startup.
 */
class OnTessaryToken extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String token = context.getEnvironment().getProperty("tessary.token");
        return StringUtils.hasText(token)
                ? ConditionOutcome.match("tessary.token is set")
                : ConditionOutcome.noMatch("tessary.token is not set or blank");
    }
}
