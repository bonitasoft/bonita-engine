/**
 * Copyright (C) 2026 Bonitasoft S.A.
 * Bonitasoft, 32 rue Gustave Eiffel - 38000 Grenoble
 * This library is free software; you can redistribute it and/or modify it under the terms
 * of the GNU Lesser General Public License as published by the Free Software Foundation
 * version 2.1 of the License.
 * This library is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 * You should have received a copy of the GNU Lesser General Public License along with this
 * program; if not, write to the Free Software Foundation, Inc., 51 Franklin Street, Fifth
 * Floor, Boston, MA 02110-1301, USA.
 **/
package org.bonitasoft.console.common.server.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.quality.Strictness.LENIENT;

import java.util.Collections;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;

/**
 * Checks the unescaping that {@link SanitizerFilter} applies before it sanitizes a value, on values escaped
 * several times.
 * <p>
 * The time is compared with the time of an input of the same size that is escaped only once, on the same machine
 * and in the same run, so the assertion does not depend on how fast the machine is.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = LENIENT)
class SanitizerFilterNestedEscapingTest {

    private static final int NESTING_LEVELS = 64_000;

    /**
     * Accepted ratio between the two processing times.
     */
    private static final int MAX_SLOWDOWN_FACTOR = 10;

    private static final String SCRIPT = "<script>alert(1)</script>";

    @Spy
    SanitizerFilter sanitizerFilter;

    @BeforeEach
    void setUp() {
        doReturn(true).when(sanitizerFilter).isSanitizerEnabled();
        doReturn(Collections.emptyList()).when(sanitizerFilter).getAttributesExcluded();
    }

    @Test
    void sanitize_should_take_a_similar_time_for_a_value_escaped_once_or_many_times() {
        //given
        var nestedInput = "&" + "amp;".repeat(NESTING_LEVELS);
        var flatInput = "&amp;".repeat(nestedInput.length() / "&amp;".length());
        // warm up, so that class loading and JIT compilation are not measured
        fastestSanitizationInNanos("&" + "amp;".repeat(500));
        fastestSanitizationInNanos("&amp;".repeat(500));

        //when
        var nestedTime = fastestSanitizationInNanos(nestedInput);
        var flatTime = fastestSanitizationInNanos(flatInput);

        //then
        assertThat(nestedTime).isLessThan(flatTime * MAX_SLOWDOWN_FACTOR);
    }

    @Test
    void sanitize_should_still_fully_unescape_a_value_escaped_a_few_times() {
        //given
        var escapedThreeTimes = new TextNode("Tom &amp;amp;amp; Jerry");

        //when
        var sanitized = sanitizerFilter.sanitize(escapedThreeTimes);

        //then
        assertThat(sanitized).map(JsonNode::textValue).contains("Tom & Jerry");
    }

    @Test
    void sanitize_should_fully_unescape_a_value_escaped_as_many_times_as_the_number_of_passes() {
        //given
        var value = new TextNode(escape("Tom & Jerry", SanitizerFilter.MAX_UNESCAPING_PASSES));

        //when
        var sanitized = sanitizerFilter.sanitize(value);

        //then
        assertThat(sanitized).map(JsonNode::textValue).contains("Tom & Jerry");
    }

    @Test
    void sanitize_should_remove_a_script_escaped_a_few_times() {
        //given
        var value = new TextNode("hello " + escape(SCRIPT, 3));

        //when
        var sanitized = sanitizerFilter.sanitize(value);

        //then
        assertThat(sanitized).map(JsonNode::textValue).contains("hello ");
    }

    @Test
    void sanitize_should_not_bring_back_a_script_escaped_one_time_more_than_the_number_of_passes() {
        //given
        var value = new TextNode("hello " + escape(SCRIPT, SanitizerFilter.MAX_UNESCAPING_PASSES + 1));

        //when
        var sanitized = sanitizerFilter.sanitize(value);

        //then
        assertThat(sanitized).map(JsonNode::textValue).contains("hello ");
    }

    @Test
    void sanitize_should_not_bring_back_a_script_still_escaped_after_the_last_pass() {
        //given
        var value = new TextNode("hello " + escape(SCRIPT, SanitizerFilter.MAX_UNESCAPING_PASSES + 2));

        //when
        var sanitized = sanitizerFilter.sanitize(value);

        //then
        assertThat(sanitized).map(JsonNode::textValue)
                .contains("hello &lt;script&gt;alert(1)&lt;/script&gt;");
    }

    @Test
    void sanitize_should_not_bring_back_a_script_escaped_many_times() {
        //given
        var value = new TextNode("hello " + escape(SCRIPT, 50));

        //when
        var sanitized = sanitizerFilter.sanitize(value);

        //then
        // the loop runs one pass more than the limit, each pass removes one level of escaping
        assertThat(sanitized).map(JsonNode::textValue)
                .contains("hello " + escape(SCRIPT, 50 - SanitizerFilter.MAX_UNESCAPING_PASSES - 1));
    }

    private static String escape(String value, int times) {
        var escaped = value;
        for (int i = 0; i < times; i++) {
            escaped = escaped.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
        return escaped;
    }

    private long fastestSanitizationInNanos(String input) {
        long fastest = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            sanitizerFilter.sanitize(new TextNode(input));
            fastest = Math.min(fastest, System.nanoTime() - start);
        }
        return fastest;
    }
}
