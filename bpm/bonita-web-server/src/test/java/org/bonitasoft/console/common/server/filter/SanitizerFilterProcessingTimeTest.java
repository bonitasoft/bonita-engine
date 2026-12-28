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

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;

/**
 * Guards the processing time of the sanitizer on the input described by GHSA-3473-5gxv-83qc (CVE-1090): unclosed
 * {@code <svg>} or {@code <math>} tags followed by {@code <li>} tags, with a policy that allows {@code li} but not
 * the foreign element, which is the policy of {@link SanitizerFilter}.
 * <p>
 * The time is compared with the time of an ordinary input of the same size, on the same machine and in the same
 * run, so the assertion does not depend on how fast the machine is.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = LENIENT)
class SanitizerFilterProcessingTimeTest {

    private static final int TAG_COUNT = 60_000;

    /**
     * Measured ratio: about 1.5 with a fixed library, more than 50 with a vulnerable one.
     */
    private static final int MAX_SLOWDOWN_FACTOR = 10;

    @Spy
    SanitizerFilter sanitizerFilter;

    @BeforeEach
    void setUp() {
        doReturn(true).when(sanitizerFilter).isSanitizerEnabled();
        doReturn(Collections.emptyList()).when(sanitizerFilter).getAttributesExcluded();
        // warm up, so that class loading and JIT compilation are not measured
        fastestSanitizationInNanos("<svg>".repeat(500) + "<li>".repeat(500));
        fastestSanitizationInNanos("<li>item</li>".repeat(500));
    }

    @Test
    void sanitize_should_not_take_quadratic_time_on_unclosed_svg_tags_followed_by_list_items() {
        //given
        var maliciousInput = "<svg>".repeat(TAG_COUNT) + "<li>".repeat(TAG_COUNT);

        //when
        var maliciousTime = fastestSanitizationInNanos(maliciousInput);
        var ordinaryTime = fastestSanitizationInNanos(ordinaryInputOfLength(maliciousInput.length()));

        //then
        assertThat(maliciousTime).isLessThan(ordinaryTime * MAX_SLOWDOWN_FACTOR);
    }

    @Test
    void sanitize_should_not_take_quadratic_time_on_unclosed_math_tags_followed_by_list_items() {
        //given
        var maliciousInput = "<math>".repeat(TAG_COUNT) + "<li>".repeat(TAG_COUNT);

        //when
        var maliciousTime = fastestSanitizationInNanos(maliciousInput);
        var ordinaryTime = fastestSanitizationInNanos(ordinaryInputOfLength(maliciousInput.length()));

        //then
        assertThat(maliciousTime).isLessThan(ordinaryTime * MAX_SLOWDOWN_FACTOR);
    }

    private static String ordinaryInputOfLength(int length) {
        var item = "<li>item</li>";
        return item.repeat(length / item.length());
    }

    /**
     * The fastest of three runs is kept: a pause of the machine can only make a run slower.
     */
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
