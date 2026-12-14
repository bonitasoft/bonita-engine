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
package org.bonitasoft.permissions

import static org.assertj.core.api.Assertions.assertThat
import static org.mockito.ArgumentMatchers.anyLong
import static org.mockito.Mockito.doReturn
import static org.mockito.Mockito.doThrow
import static org.mockito.Mockito.never
import static org.mockito.Mockito.verify

import org.bonitasoft.engine.api.APIAccessor
import org.bonitasoft.engine.api.Logger
import org.bonitasoft.engine.api.ProcessAPI
import org.bonitasoft.engine.api.permission.APICallContext
import org.bonitasoft.engine.api.permission.PermissionRule
import org.bonitasoft.engine.bpm.document.ArchivedDocumentNotFoundException
import org.bonitasoft.engine.bpm.document.DocumentNotFoundException
import org.bonitasoft.engine.session.APISession
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * The rules are given a context built from a real query string: they must decide on the parameters that the
 * resource will read, whatever the way the query string is written.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PermissionRulesQueryStringTest {

    static final long CURRENT_USER_ID = 16L
    static final long SUPERVISED_PROCESS_ID = 425L

    @Mock
    APISession apiSession
    @Mock
    APIAccessor apiAccessor
    @Mock
    ProcessAPI processAPI
    @Mock
    Logger logger

    @BeforeEach
    void setUp() {
        doReturn(CURRENT_USER_ID).when(apiSession).getUserId()
        doReturn("john").when(apiSession).getUserName()
        doReturn(processAPI).when(apiAccessor).getProcessAPI()
        doReturn(true).when(processAPI).isUserProcessSupervisor(SUPERVISED_PROCESS_ID, CURRENT_USER_ID)
    }

    def isAllowed(PermissionRule rule, String apiName, String resourceName, String queryString) {
        return rule.isAllowed(apiSession, new APICallContext("GET", apiName, resourceName, null, queryString, null), apiAccessor, logger)
    }

    @Test
    void taskPermissionRule_isAllowed_should_return_true_for_a_search_filtered_on_the_current_user() {
        [
            "p=0&c=10&f=user_id%3D16",
            "p=0&c=10&f=user_id=16",
            "p=0&c=10&f=state%3Dready&f=user_id%3D17&f=user_id%3D16",
            "p=0&c=10&%66=user%5Fid%3D%31%36"
        ].each { queryString ->
            //when
            def isAuthorized = isAllowed(new TaskPermissionRule(), "bpm", "humanTask", queryString)
            //then
            assertThat(isAuthorized).as("search with query string " + queryString).isTrue()
        }
    }

    @Test
    void taskPermissionRule_isAllowed_should_return_false_when_the_resource_will_not_filter_on_the_current_user() {
        [
            // the last filter on the user is the one of the search
            "p=0&c=10&f=user_id%3D16&f=user_id%3D17",
            "p=0&c=10&f=user_id%3D16&%66=user_id%3D17",
            "p=0&c=10&f=user_id%3D16&f=user%5Fid%3D17",
            "p=0&c=10&f=user_id%3D16&%66=%75ser_id%3D%31%37",
            // a filter without value cancels the previous ones
            "p=0&c=10&f=user_id%3D16&f=user_id%3D",
            "p=0&c=10&f=user_id=16&f=user_id=",
            "p=0&c=10&f=user_id=16&f=user_id",
            "p=0&c=10&f=user_id=16&%66=user%5Fid",
            // the resources do not all read these query strings the same way
            "p=0&c=10&f=user_id%3D17&=x&f=user_id%3D16",
            "p=0&c=10&f=user_id%3D17&%zz=x&f=user_id%3D16",
            "p=0&c=10&f=user_id%3D16&x=%"
        ].each { queryString ->
            //when
            def isAuthorized = isAllowed(new TaskPermissionRule(), "bpm", "humanTask", queryString)
            //then
            assertThat(isAuthorized).as("search with query string " + queryString).isFalse()
        }
    }

    @Test
    void downloadDocumentPermissionRule_isAllowed_should_check_the_document_that_the_servlet_will_serve() {
        [
            "document=45&document=46",
            "%64ocument=45&document=46",
            "documen%74=%34%35&document=46"
        ].each { queryString ->
            //given
            doThrow(new DocumentNotFoundException("")).when(processAPI).getDocument(anyLong())
            doThrow(new ArchivedDocumentNotFoundException(new Exception(""))).when(processAPI).getArchivedVersionOfProcessDocument(anyLong())
            //when
            isAllowed(new DownloadDocumentPermissionRule(), "portal", "documentDownload", queryString)
            //then
            verify(processAPI).getDocument(45L)
            verify(processAPI, never()).getDocument(46L)
            org.mockito.Mockito.reset(processAPI)
        }
    }

    @Test
    void userPermissionRule_isAllowed_should_return_true_for_a_search_on_a_supervised_process_without_contact_data() {
        [
            "p=0&c=10&f=process_id%3D425",
            "p=0&c=10&f=process_id%3D425&d=manager_id",
            "p=0&c=10&f=process_id%3D425&o=professional_data"
        ].each { queryString ->
            //when
            def isAuthorized = isAllowed(new UserPermissionRule(), "identity", "user", queryString)
            //then
            assertThat(isAuthorized).as("search with query string " + queryString).isTrue()
        }
    }

    @Test
    void userPermissionRule_isAllowed_should_return_false_for_a_search_with_contact_data() {
        [
            "p=0&c=10&f=process_id%3D425&d=professional_data",
            "p=0&c=10&f=process_id%3D425&d=personnal_data",
            "p=0&c=10&f=process_id%3D425&d=manager_id&d=professional_data",
            "p=0&c=10&f=process_id%3D425&%64=professional_data",
            "p=0&c=10&f=process_id%3D425&d=professional%5Fdata",
            "p=0&c=10&f=process_id%3D425&%64=%70ersonnal_data"
        ].each { queryString ->
            //when
            def isAuthorized = isAllowed(new UserPermissionRule(), "identity", "user", queryString)
            //then
            assertThat(isAuthorized).as("search with query string " + queryString).isFalse()
        }
    }
}
