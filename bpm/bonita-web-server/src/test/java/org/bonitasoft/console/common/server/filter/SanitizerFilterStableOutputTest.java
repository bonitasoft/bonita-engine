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
import java.util.List;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.slf4j.LoggerFactory;

/**
 * Checks that the value {@link SanitizerFilter} forwards is a value that the sanitizer leaves unchanged, whatever
 * the way the characters of the incoming value are written.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = LENIENT)
class SanitizerFilterStableOutputTest {

    @Spy
    SanitizerFilter sanitizerFilter;

    @BeforeEach
    void setUp() {
        doReturn(true).when(sanitizerFilter).isSanitizerEnabled();
        doReturn(Collections.emptyList()).when(sanitizerFilter).getAttributesExcluded();
    }

    @Test
    void sanitize_should_forward_a_value_that_it_leaves_unchanged() {
        //given
        var values = List.of(
                "hello &LT;script&GT;alert(1)&LT;/script&GT;",
                "hello &ltscript&gtalert(1)&lt/script&gt",
                "hello &#60script&#62alert(1)&#60/script&#62",
                "hello &AMP;LT;script&AMP;GT;alert(1)&AMP;LT;/script&AMP;GT;",
                "hello &LT;img src=x onerror=alert(1)&GT;",
                "hello <img alt=\"a&QUOT;&GT;&LT;script&GT;alert(1)&LT;/script&GT;\" src=\"x\">");

        //then
        assertThat(values).allSatisfy(value -> {
            var forwarded = sanitizerFilter.sanitize(new TextNode(value)).map(JsonNode::textValue).orElse(value);
            assertThat(forwarded).doesNotContain("<script", "onerror");
            assertThat(sanitizerFilter.sanitize(new TextNode(forwarded))).isEmpty();
        });
    }

    @Test
    void sanitize_should_apply_to_the_keys_of_an_object() {
        //given
        var body = new ObjectMapper().createObjectNode()
                .put("name&LT;script&GT;alert(1)&LT;/script&GT;", "value");

        //when
        var sanitized = sanitizerFilter.sanitize(body);

        //then
        assertThat(sanitized).hasValueSatisfying(
                node -> assertThat(node.fieldNames()).toIterable().containsExactly("name"));
    }

    @Test
    void sanitize_should_apply_to_the_key_and_the_value_of_the_same_field() {
        //given
        var mapper = new ObjectMapper();
        var body = mapper.createObjectNode()
                .put("name<script>alert(1)</script>", "value<script>alert(1)</script>");

        //when
        var sanitized = sanitizerFilter.sanitize(body);

        //then
        assertThat(sanitized).contains(mapper.createObjectNode().put("name", "value"));
    }

    @Test
    void sanitize_should_apply_to_every_field_of_an_object() {
        //given
        var mapper = new ObjectMapper();
        var body = mapper.createObjectNode()
                .put("first<script>alert(1)</script>", "one<script>alert(1)</script>")
                .put("second", "two<script>alert(1)</script>")
                .put("third<script>alert(1)</script>", "three");

        //when
        var sanitized = sanitizerFilter.sanitize(body);

        //then
        assertThat(sanitized).contains(
                mapper.createObjectNode().put("first", "one").put("second", "two").put("third", "three"));
    }

    @Test
    void sanitize_should_keep_an_allowed_tag() {
        //given
        var value = new TextNode("hello &LT;b&GT;world&LT;/b&GT;");

        //when
        var sanitized = sanitizerFilter.sanitize(value);

        //then
        assertThat(sanitized).map(JsonNode::textValue).contains("hello <b>world</b>");
    }

    @Test
    void sanitize_should_keep_the_value_escaped_when_it_still_changes_after_the_last_pass() {
        //given
        var value = new TextNode(
                "hello " + escapeInUpperCase("<script>alert(1)</script>", SanitizerFilter.MAX_UNESCAPING_PASSES + 2));

        //when
        var sanitized = sanitizerFilter.sanitize(value);

        //then
        assertThat(sanitized).map(JsonNode::textValue).contains("hello &lt;script&gt;alert(1)&lt;/script&gt;");
    }

    @Test
    void sanitize_should_log_a_warning_when_the_value_still_changes_after_the_last_pass() {
        //given
        var value = new TextNode(
                "hello " + escapeInUpperCase("<script>alert(1)</script>", SanitizerFilter.MAX_UNESCAPING_PASSES + 2));
        var filterLogger = (Logger) LoggerFactory.getLogger(SanitizerFilter.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        filterLogger.addAppender(logs);

        //when
        try {
            sanitizerFilter.sanitize(value);
        } finally {
            filterLogger.detachAppender(logs);
        }

        //then
        assertThat(logs.list)
                .filteredOn(event -> event.getLevel() == Level.WARN)
                .extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(message -> message.contains("still changes after"));
    }

    private static String escapeInUpperCase(String value, int times) {
        var escaped = value;
        for (int i = 0; i < times; i++) {
            escaped = escaped.replace("&", "&AMP;").replace("<", "&LT;").replace(">", "&GT;");
        }
        return escaped;
    }

}
