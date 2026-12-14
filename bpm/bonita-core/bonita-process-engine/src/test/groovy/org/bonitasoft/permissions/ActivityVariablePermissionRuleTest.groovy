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
import static org.mockito.Mockito.doReturn
import static org.mockito.Mockito.doThrow
import static org.mockito.Mockito.mock

import org.bonitasoft.engine.api.APIAccessor
import org.bonitasoft.engine.api.Logger
import org.bonitasoft.engine.api.ProcessAPI
import org.bonitasoft.engine.api.permission.APICallContext
import org.bonitasoft.engine.bpm.flownode.ActivityInstanceNotFoundException
import org.bonitasoft.engine.bpm.flownode.ArchivedActivityInstance
import org.bonitasoft.engine.bpm.flownode.FlowNodeInstanceNotFoundException
import org.bonitasoft.engine.exception.NotFoundException
import org.bonitasoft.engine.identity.User
import org.bonitasoft.engine.session.APISession
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension

/**
 * The access to the activity itself is decided by {@link TaskPermissionRule}, which has its own tests, and is
 * checked on a real process in VariablePermissionRulesIT. It is replaced here by canned answers, to test what this
 * rule adds: the id taken from the request, the running activity checked before its last archive, and the refusal
 * of anything else.
 */
@ExtendWith(MockitoExtension.class)
class ActivityVariablePermissionRuleTest {

    static final long ACTIVITY_ID = 458L
    static final long LAST_ARCHIVE_ID = 9458L
    static final long CURRENT_USER_ID = 16L

    static class RuleWithCannedTaskAccess extends ActivityVariablePermissionRule {

        /** null when the activity is not running any more */
        Boolean runningActivityAccessible
        boolean archivedActivityAccessible
        List<String> checkedRunningActivities = []
        List<Long> checkedArchives = []

        @Override
        protected boolean isTaskAccessible(ProcessAPI processAPI, String flowNodeIdAsString, long currentUserId, String username, User assignedUser, Logger logger) throws NotFoundException {
            checkedRunningActivities.add(flowNodeIdAsString)
            if (runningActivityAccessible == null) {
                throw new FlowNodeInstanceNotFoundException(new Exception())
            }
            return runningActivityAccessible && currentUserId == CURRENT_USER_ID && username == "john" && assignedUser == null
        }

        @Override
        protected boolean isArchivedFlowNodeAccessible(ProcessAPI processAPI, long taskId, long currentUserId, String username, Logger logger) throws NotFoundException {
            checkedArchives.add(taskId)
            return archivedActivityAccessible && currentUserId == CURRENT_USER_ID && username == "john"
        }
    }

    @Mock
    APISession apiSession
    @Mock
    APICallContext apiCallContext
    @Mock
    APIAccessor apiAccessor
    @Mock
    Logger logger
    @Mock
    ProcessAPI processAPI

    RuleWithCannedTaskAccess rule = new RuleWithCannedTaskAccess()

    def havingGetOf(String resourceId) {
        doReturn(true).when(apiCallContext).isGET()
        doReturn(resourceId).when(apiCallContext).getResourceId()
    }

    def havingGetOfAVariableOfTheActivity() {
        havingGetOf("458/myData")
        doReturn(processAPI).when(apiAccessor).getProcessAPI()
        doReturn(CURRENT_USER_ID).when(apiSession).getUserId()
        doReturn("john").when(apiSession).getUserName()
    }

    def havingRunningActivity(boolean accessible) {
        havingGetOfAVariableOfTheActivity()
        rule.runningActivityAccessible = accessible
    }

    def havingFinishedActivity(boolean accessible) {
        havingGetOfAVariableOfTheActivity()
        rule.runningActivityAccessible = null
        rule.archivedActivityAccessible = accessible
        def lastArchive = mock(ArchivedActivityInstance.class)
        doReturn(LAST_ARCHIVE_ID).when(lastArchive).getId()
        doReturn(lastArchive).when(processAPI).getArchivedActivityInstance(ACTIVITY_ID)
    }

    def havingNoActivity() {
        havingGetOfAVariableOfTheActivity()
        rule.runningActivityAccessible = null
        rule.archivedActivityAccessible = true
        doThrow(new ActivityInstanceNotFoundException(ACTIVITY_ID)).when(processAPI)
                .getArchivedActivityInstance(ACTIVITY_ID)
    }

    @Test
    void isAllowed_should_return_true_when_the_user_can_access_the_running_activity() {
        //given
        havingRunningActivity(true)

        //when
        def isAllowed = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)

        //then
        assertThat(isAllowed).isTrue()
        assertThat(rule.checkedRunningActivities).containsExactly("458")
        assertThat(rule.checkedArchives).isEmpty()
    }

    @Test
    void isAllowed_should_return_false_when_the_user_cannot_access_the_running_activity() {
        //given
        havingRunningActivity(false)

        //when
        def isAllowed = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)

        //then
        assertThat(isAllowed).isFalse()
        assertThat(rule.checkedArchives).isEmpty()
    }

    @Test
    void isAllowed_should_return_true_when_the_user_can_access_the_last_archive_of_a_finished_activity() {
        //given
        havingFinishedActivity(true)

        //when
        def isAllowed = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)

        //then
        assertThat(isAllowed).isTrue()
        assertThat(rule.checkedArchives).containsExactly(LAST_ARCHIVE_ID)
    }

    @Test
    void isAllowed_should_return_false_when_the_user_cannot_access_the_last_archive_of_a_finished_activity() {
        //given
        havingFinishedActivity(false)

        //when
        def isAllowed = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)

        //then
        assertThat(isAllowed).isFalse()
        assertThat(rule.checkedArchives).containsExactly(LAST_ARCHIVE_ID)
    }

    @Test
    void isAllowed_should_return_false_when_the_activity_does_not_exist() {
        //given
        havingNoActivity()

        //when
        def isAllowed = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)

        //then
        assertThat(isAllowed).isFalse()
        assertThat(rule.checkedArchives).isEmpty()
    }

    @Test
    void isAllowed_should_return_false_when_the_activity_id_is_not_a_number() {
        //given
        havingGetOf("abc/myData")
        rule.runningActivityAccessible = true

        //when
        def isAllowed = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)

        //then
        assertThat(isAllowed).isFalse()
        assertThat(rule.checkedRunningActivities).isEmpty()
    }

    @Test
    void isAllowed_should_return_false_without_activity_id() {
        //given
        havingGetOf(null)
        rule.runningActivityAccessible = true

        //when
        def isAllowed = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)

        //then
        assertThat(isAllowed).isFalse()
        assertThat(rule.checkedRunningActivities).isEmpty()
    }

    @Test
    void isAllowed_should_return_false_when_the_method_is_not_get() {
        //given
        doReturn(false).when(apiCallContext).isGET()
        rule.runningActivityAccessible = true

        //when
        def isAllowed = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)

        //then
        assertThat(isAllowed).isFalse()
        assertThat(rule.checkedRunningActivities).isEmpty()
    }
}
