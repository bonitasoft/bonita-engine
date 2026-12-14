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
package org.bonitasoft.engine.api.permission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.util.Collections;

import org.junit.Test;

/**
 * The context must read the query string as the REST API resources do: they get their parameters decoded, from the
 * servlet container or from Restlet.
 */
public class APICallContextQueryStringTest {

    private static final char REPLACEMENT_CHARACTER = (char) 0xFFFD;
    private static final char E_WITH_ACUTE = (char) 0xE9;
    private static final char FULLWIDTH_DIGIT_ONE = (char) 0xFF11;

    private static APICallContext contextOf(final String queryString) {
        return new APICallContext("GET", "bpm", "humanTask", null, queryString, null);
    }

    @Test
    public void getFilters_should_read_a_filter_whose_parameter_name_is_encoded() {
        //given
        final String queryString = "p=0&c=10&f=user_id%3D4&%66=user_id%3D7";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.getFilters()).containsOnly(entry("user_id", "7"));
        assertThat(apiCallContext.getParameters().get("f")).containsExactly("user_id=4", "user_id=7");
    }

    @Test
    public void getFilters_should_read_a_filter_whose_key_is_encoded() {
        //given
        final String queryString = "f=user_id%3D4&f=user%5Fid%3D7";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.getFilters()).containsOnly(entry("user_id", "7"));
    }

    @Test
    public void getFilters_should_decode_the_value_of_a_filter() {
        //given
        final String queryString = "f=user_id%3D%34&f=name%3DJohn+Doe&f=state=a%20b";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.getFilters()).containsOnly(entry("user_id", "4"), entry("name", "John Doe"),
                entry("state", "a b"));
    }

    @Test
    public void getFilters_should_drop_a_filter_whose_last_value_is_blank() {
        for (final String queryString : new String[] {
                "f=user_id=4&f=user_id=",
                "f=user_id%3D4&f=user_id%3D",
                "f=user_id=4&f=user_id" }) {
            //when
            final APICallContext apiCallContext = contextOf(queryString);

            //then
            assertThat(apiCallContext.getFilters()).as("filters of " + queryString).isEmpty();
        }
    }

    @Test
    public void getFilters_should_keep_the_last_value_of_a_filter() {
        //given
        final String queryString = "f=user_id=&f=user_id=4&f=user_id=7";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.getFilters()).containsOnly(entry("user_id", "7"));
    }

    @Test
    public void getFilters_should_split_a_filter_on_its_first_equals_sign() {
        for (final String queryString : new String[] {
                "f=user_id%3D4%3d7",
                "f=user_id=4=7",
                "f=user_id%3D4=7" }) {
            //when
            final APICallContext apiCallContext = contextOf(queryString);

            //then
            assertThat(apiCallContext.getFilters()).as("filters of " + queryString)
                    .containsOnly(entry("user_id", "4=7"));
        }
    }

    @Test
    public void getFilters_should_keep_a_filter_without_key_apart_from_the_others() {
        //given
        final String queryString = "f=user_id%3D4&f=%3D7&f==8";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.getFilters()).containsOnly(entry("user_id", "4"), entry("", "8"));
    }

    @Test
    public void getParameters_should_decode_names_and_values() {
        //given
        final String queryString = "%64ocument=9&document=5&o=priority%20DESC&s=a+b&n=a%2Bb&user=%37";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.getParameters()).containsOnlyKeys("document", "o", "s", "n", "user");
        assertThat(apiCallContext.getParameters().get("document")).containsExactly("9", "5");
        assertThat(apiCallContext.getParameters().get("o")).containsExactly("priority DESC");
        assertThat(apiCallContext.getParameters().get("s")).containsExactly("a b");
        assertThat(apiCallContext.getParameters().get("n")).containsExactly("a+b");
        assertThat(apiCallContext.getParameters().get("user")).containsExactly("7");
    }

    @Test
    public void getParameters_should_keep_blank_values_in_their_position() {
        //given
        final String queryString = "document=&document=9&&user&user=7";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.getParameters()).containsOnlyKeys("document", "user");
        assertThat(apiCallContext.getParameters().get("document")).containsExactly("", "9");
        assertThat(apiCallContext.getParameters().get("user")).containsExactly("", "7");
    }

    @Test
    public void getParameters_should_replace_bytes_that_are_not_utf8() {
        //given
        final String queryString = "s=caf%E9";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.isQueryStringValid()).isTrue();
        assertThat(apiCallContext.getParameters().get("s")).containsExactly("caf" + REPLACEMENT_CHARACTER);
    }

    @Test
    public void getSearchTerm_should_return_the_first_value() {
        assertThat(contextOf("s=x&s=y").getSearchTerm()).isEqualTo("x");
        assertThat(contextOf("%73=a+b").getSearchTerm()).isEqualTo("a b");
        assertThat(contextOf("s=&s=y").getSearchTerm()).isNull();
    }

    @Test
    public void getQueryString_should_return_the_query_string_as_received() {
        //given
        final String queryString = "f=user_id%3D4&%66=user_id%3D7";

        //when
        final APICallContext apiCallContext = contextOf(queryString);

        //then
        assertThat(apiCallContext.getQueryString()).isEqualTo(queryString);
    }

    @Test
    public void isQueryStringValid_should_return_true_for_a_query_string_read_without_ambiguity() {
        for (final String queryString : new String[] {
                null,
                "",
                "&",
                "p=0&c=10&o=priority%20DESC&f=state%3dready&f=user_id%3D104&d=processId&s=a+b",
                "f=user_id%3D4&&f=user_id%3D7&",
                "flag&name=",
                "s=%e2%82%ac%E2%82%AC",
                parameters(1000) }) {
            //when
            final APICallContext apiCallContext = contextOf(queryString);

            //then
            assertThat(apiCallContext.isQueryStringValid()).as("validity of " + queryString).isTrue();
        }
    }

    @Test
    public void isQueryStringValid_should_return_false_for_a_query_string_that_resources_may_read_differently() {
        for (final String queryString : new String[] {
                // a parameter without name: Restlet stops reading there, the servlet container skips it
                "f=user_id%3D7&=x&f=user_id%3D4",
                "=",
                // an invalid escape sequence: the servlet container skips the parameter, Restlet fails
                "f=user_id%3D7&%zz=1&f=user_id%3D4",
                "f=user_id%3D7&x=%zz&f=user_id%3D4",
                "f=user_id%3D4&f=user_id%3D7%",
                "f=user_id%3D4&f=user_id%3D7%4",
                "f=user_id%3D4&f=user_id%3D7%+1",
                "f=user_id%3D4&f=user_id%3D7%-1",
                "f=user_id%3D4&f=user_id%3D7%" + FULLWIDTH_DIGIT_ONE + FULLWIDTH_DIGIT_ONE,
                // characters that must be encoded in a query string
                "s=caf" + E_WITH_ACUTE,
                // more parameters than a servlet container may read
                parameters(1001) }) {
            //when
            final APICallContext apiCallContext = contextOf(queryString);

            //then
            assertThat(apiCallContext.isQueryStringValid()).as("validity of " + queryString).isFalse();
            assertThat(apiCallContext.getFilters()).as("filters of " + queryString).isEmpty();
            assertThat(apiCallContext.getParameters()).as("parameters of " + queryString).isEmpty();
            assertThat(apiCallContext.getSearchTerm()).as("search term of " + queryString).isNull();
        }
    }

    @Test
    public void setQueryString_should_forget_the_previous_query_string() {
        //given
        final APICallContext apiCallContext = contextOf("f=user_id%3D4&s=x&document=5&=y");

        //when
        apiCallContext.setQueryString("f=state%3Dready&p=0");

        //then
        assertThat(apiCallContext.isQueryStringValid()).isTrue();
        assertThat(apiCallContext.getFilters()).containsOnly(entry("state", "ready"));
        assertThat(apiCallContext.getParameters()).containsOnlyKeys("f", "p");
        assertThat(apiCallContext.getSearchTerm()).isNull();
    }

    private static String parameters(final int count) {
        return String.join("&", Collections.nCopies(count, "a"));
    }
}
