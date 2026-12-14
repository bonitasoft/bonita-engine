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
package org.bonitasoft.engine.test;

import static org.assertj.core.api.Assertions.assertThat;

import org.bonitasoft.engine.TestWithUser;
import org.bonitasoft.engine.api.permission.APICallContext;
import org.junit.Test;

/**
 * The user of these tests has no profile: a search of tasks is authorized only by the provided dynamic rule, when the
 * search is filtered on the user himself.
 */
public class PermissionAPIQueryStringIT extends TestWithUser {

    private static final long ANOTHER_USER_ID = 99999L;

    private boolean isAuthorizedToSearchTasks(final String queryString) throws Exception {
        return getPermissionAPI().isAuthorized(new APICallContext("GET", "bpm", "humanTask", null, queryString, null));
    }

    @Test
    public void isAuthorized_should_return_true_for_a_search_filtered_on_the_current_user() throws Exception {
        //given
        final long userId = getSession().getUserId();

        //when-then
        assertThat(isAuthorizedToSearchTasks("p=0&c=10&f=user_id%3D" + userId)).isTrue();
        assertThat(isAuthorizedToSearchTasks("p=0&c=10&f=user_id=" + userId)).isTrue();
        assertThat(isAuthorizedToSearchTasks("p=0&c=10&%66=user%5Fid%3D" + userId)).isTrue();
        assertThat(isAuthorizedToSearchTasks("f=user_id%3D" + ANOTHER_USER_ID + "&f=user_id%3D" + userId)).isTrue();
    }

    @Test
    public void isAuthorized_should_return_false_when_the_last_filter_is_on_another_user() throws Exception {
        //given
        final String filterOnCurrentUser = "p=0&c=10&f=user_id%3D" + getSession().getUserId();

        //when-then
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&f=user_id%3D" + ANOTHER_USER_ID)).isFalse();
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&%66=user_id%3D" + ANOTHER_USER_ID)).isFalse();
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&f=user%5Fid%3D" + ANOTHER_USER_ID)).isFalse();
    }

    @Test
    public void isAuthorized_should_return_false_when_the_last_filter_on_the_user_has_no_value() throws Exception {
        //given
        final String filterOnCurrentUser = "p=0&c=10&f=user_id%3D" + getSession().getUserId();

        //when-then
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&f=user_id%3D")).isFalse();
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&f=user_id=")).isFalse();
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&f=user_id")).isFalse();
    }

    @Test
    public void isAuthorized_should_return_false_when_the_query_string_is_not_valid() throws Exception {
        //given
        final String filterOnCurrentUser = "p=0&c=10&f=user_id%3D" + getSession().getUserId();

        //when-then
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&=x")).isFalse();
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&x=%zz")).isFalse();
        assertThat(isAuthorizedToSearchTasks(filterOnCurrentUser + "&x=%")).isFalse();
    }
}
