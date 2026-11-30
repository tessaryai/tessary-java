// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JsonTest {

    @Test
    void readsEveryValueKindInDocumentOrder() {
        Object parsed = Json.parse(
                " {\"b\": [1, -2.5, 1e3, true, false, null], \"a\": {\"s\": \"x\\n\\u00e9\\\"\\\\\\/\\b\\f\\r\\t\"}, \"e\": {}, \"z\": []} ");
        assertThat(parsed).isInstanceOf(Map.class);
        Map<?, ?> map = (Map<?, ?>) parsed;
        assertThat(new java.util.ArrayList<Object>(map.keySet())).containsExactly("b", "a", "e", "z");
        assertThat(new java.util.ArrayList<Object>((List<?>) map.get("b")))
                .containsExactly(1L, -2.5, 1000.0, true, false, null);
        assertThat(((Map<?, ?>) map.get("a")).get("s")).isEqualTo("x\né\"\\/\b\f\r\t");
    }

    @Test
    void keepsNumbersTheJvmCannotHoldExactly() {
        assertThat(Json.parse("123456789012345678901234567890"))
                .isEqualTo(new BigInteger("123456789012345678901234567890"));
        assertThat(Json.parse("0.1000000000000000000001")).isEqualTo(new BigDecimal("0.1000000000000000000001"));
        assertThat(Json.parse("0")).isEqualTo(0L);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "{",
                "[1,]",
                "{\"a\" 1}",
                "{\"a\":1,}",
                "{1:2}",
                "\"unterminated",
                "\"bad \\x escape\"",
                "\"\\u12\"",
                "\"\\uZZZZ\"",
                "01",
                "-",
                "1.",
                "1e",
                "tru",
                "nul",
                "1 2",
                "@",
                "[1 2]",
                "\"tab\tinside\""
            })
    void refusesWhatIsNotJson(String text) {
        assertThatThrownBy(() -> Json.parse(text)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesDocumentsNestedPastTheLimit() {
        String deep = "[".repeat(300) + "]".repeat(300);
        assertThatThrownBy(() -> Json.parse(deep)).hasMessageContaining("nested too deeply");
    }

    @Test
    void writesWhatItReads() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("text", "line\nquote\"tab\tback\\ctl\u0001sep\u2028");
        value.put("list", Arrays.asList(1, 2.5, 3.5f, true, null));
        value.put("array", new Object[] {"a"});
        value.put("nested", Map.of("k", List.of()));
        String written = Json.write(value);
        assertThat(Json.parse(written))
                .isEqualTo(Map.of(
                        "text", "line\nquote\"tab\tback\\ctl\u0001sep\u2028",
                        "list", Arrays.asList(1L, 2.5, 3.5, true, null),
                        "array", List.of("a"),
                        "nested", Map.of("k", List.of())));
        assertThat(Json.write("\b\f\r")).isEqualTo("\"\\b\\f\\r\"");
    }

    @Test
    void refusesValuesJsonCannotHold() {
        assertThatThrownBy(() -> Json.write(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Json.write(Float.POSITIVE_INFINITY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Json.write(new Object())).isInstanceOf(IllegalArgumentException.class);
        Object deep = List.of();
        for (int i = 0; i < 300; i++) {
            deep = List.of(deep);
        }
        Object tooDeep = deep;
        assertThatThrownBy(() -> Json.write(tooDeep)).isInstanceOf(IllegalArgumentException.class);
    }
}
