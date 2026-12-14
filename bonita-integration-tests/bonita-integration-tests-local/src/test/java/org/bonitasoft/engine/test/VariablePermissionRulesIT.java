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

import org.bonitasoft.engine.TestWithTechnicalUser;
import org.bonitasoft.engine.api.permission.APICallContext;
import org.bonitasoft.engine.bpm.flownode.ArchivedFlowNodeInstanceSearchDescriptor;
import org.bonitasoft.engine.bpm.flownode.GatewayType;
import org.bonitasoft.engine.bpm.process.ProcessDefinition;
import org.bonitasoft.engine.bpm.process.ProcessInstance;
import org.bonitasoft.engine.bpm.process.impl.ProcessDefinitionBuilder;
import org.bonitasoft.engine.expression.ExpressionBuilder;
import org.bonitasoft.engine.identity.User;
import org.bonitasoft.engine.search.SearchOptions;
import org.bonitasoft.engine.search.SearchOptionsBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Checks the default dynamic rules of the variable resources against a real process:
 * <ul>
 * <li>bpm/activityVariable and bpm/archivedActivityVariable: same access as to the activity itself</li>
 * <li>bpm/caseVariable and bpm/archivedCaseVariable: process supervisors only</li>
 * </ul>
 * The users of this test have no profile, so they have no static permission: an authorized call can only come from
 * the dynamic rule of the resource.
 */
public class VariablePermissionRulesIT extends TestWithTechnicalUser {

    private static final String CASE_DATA = "caseData";
    private static final String TASK_DATA = "taskData";
    private static final String GATEWAY = "gate";
    private static final long UNKNOWN_ID = 987654321L;

    private User actor;
    private User supervisor;
    private User outsider;
    private ProcessDefinition processDefinition;
    private ProcessInstance processInstance;
    private long taskId;

    @Override
    @Before
    public void before() throws Exception {
        super.before();
        actor = createUser("variable.actor", PASSWORD);
        supervisor = createUser("variable.supervisor", PASSWORD);
        outsider = createUser("variable.outsider", PASSWORD);

        final ProcessDefinitionBuilder builder = new ProcessDefinitionBuilder()
                .createNewInstance("ProcessWithVariables", "1.0");
        builder.addActor(ACTOR_NAME);
        builder.addShortTextData(CASE_DATA, new ExpressionBuilder().createConstantStringExpression("caseValue"));
        builder.addUserTask("step1", ACTOR_NAME)
                .addShortTextData(TASK_DATA, new ExpressionBuilder().createConstantStringExpression("taskValue"));
        builder.addGateway(GATEWAY, GatewayType.PARALLEL);
        builder.addTransition("step1", GATEWAY);
        processDefinition = deployAndEnableProcessWithActor(builder.done(), ACTOR_NAME, actor);
        getProcessAPI().createProcessSupervisorForUser(processDefinition.getId(), supervisor.getId());

        processInstance = getProcessAPI().startProcess(processDefinition.getId());
        taskId = waitForUserTask(processInstance, "step1");
    }

    @Override
    @After
    public void after() throws Exception {
        cleanSupervisors();
        disableAndDeleteProcess(processDefinition);
        deleteUsers(actor, supervisor, outsider);
        super.after();
    }

    @Test
    public void isAuthorized_should_let_only_users_who_can_access_a_pending_task_get_its_variables()
            throws Exception {
        //given
        final String taskVariable = taskId + "/" + TASK_DATA;
        final String caseVariableSeenFromTheTask = taskId + "/" + CASE_DATA;

        //when-then
        assertThat(isAuthorized(actor, "activityVariable", taskVariable, null)).isTrue();
        assertThat(isAuthorized(actor, "activityVariable", caseVariableSeenFromTheTask, null)).isTrue();
        assertThat(isAuthorized(supervisor, "activityVariable", taskVariable, null)).isTrue();
        assertThat(isAuthorized(outsider, "activityVariable", taskVariable, null)).isFalse();
        assertThat(isAuthorized(outsider, "activityVariable", caseVariableSeenFromTheTask, null)).isFalse();

        assertThat(isAuthorized(actor, "archivedActivityVariable", taskVariable, null)).isTrue();
        assertThat(isAuthorized(supervisor, "archivedActivityVariable", taskVariable, null)).isTrue();
        assertThat(isAuthorized(outsider, "archivedActivityVariable", taskVariable, null)).isFalse();
    }

    @Test
    public void isAuthorized_should_refuse_the_variables_of_a_task_assigned_to_another_user() throws Exception {
        //given
        final User otherActor = createUser("variable.other.actor", PASSWORD);
        try {
            getProcessAPI().addUserToActor(ACTOR_NAME, processDefinition, otherActor.getId());
            final String taskVariable = taskId + "/" + TASK_DATA;
            assertThat(isAuthorized(otherActor, "activityVariable", taskVariable, null)).isTrue();

            //when
            getProcessAPI().assignUserTask(taskId, actor.getId());

            //then
            assertThat(isAuthorized(actor, "activityVariable", taskVariable, null)).isTrue();
            assertThat(isAuthorized(otherActor, "activityVariable", taskVariable, null)).isFalse();
            assertThat(isAuthorized(otherActor, "archivedActivityVariable", taskVariable, null)).isFalse();
        } finally {
            deleteUser(otherActor);
        }
    }

    @Test
    public void isAuthorized_should_let_only_the_executor_and_the_supervisor_get_the_variables_of_a_finished_task()
            throws Exception {
        //given
        executeTaskAsActorAndWaitForTheCaseToFinish();
        final String taskVariable = taskId + "/" + TASK_DATA;
        // the resource reads the archived variable with the id of the activity, as the rule does
        assertThat(getProcessAPI().getArchivedActivityDataInstance(TASK_DATA, taskId).getValue())
                .isEqualTo("taskValue");

        //when-then
        assertThat(isAuthorized(actor, "archivedActivityVariable", taskVariable, null)).isTrue();
        assertThat(isAuthorized(supervisor, "archivedActivityVariable", taskVariable, null)).isTrue();
        assertThat(isAuthorized(outsider, "archivedActivityVariable", taskVariable, null)).isFalse();
        assertThat(isAuthorized(outsider, "activityVariable", taskVariable, null)).isFalse();
    }

    @Test
    public void isAuthorized_should_refuse_the_case_variables_read_through_a_finished_gateway() throws Exception {
        //given
        executeTaskAsActorAndWaitForTheCaseToFinish();
        final long gatewayId = getIdOfTheFinishedGateway();
        final String caseVariableSeenFromTheGateway = gatewayId + "/" + CASE_DATA;
        // the resource also answers for a finished gateway, with the variables of its case: the rule, which only
        // finds activities, must not leave such a request to the resource
        assertThat(getProcessAPI().getArchivedActivityDataInstance(CASE_DATA, gatewayId).getValue())
                .isEqualTo("caseValue");

        //when-then
        assertThat(isAuthorized(actor, "archivedActivityVariable", caseVariableSeenFromTheGateway, null)).isFalse();
        assertThat(isAuthorized(outsider, "archivedActivityVariable", caseVariableSeenFromTheGateway, null)).isFalse();
        assertThat(isAuthorized(outsider, "activityVariable", caseVariableSeenFromTheGateway, null)).isFalse();
    }

    @Test
    public void isAuthorized_should_let_only_the_supervisor_get_and_update_the_variables_of_a_running_case()
            throws Exception {
        //given
        final String caseVariable = processInstance.getId() + "/" + CASE_DATA;
        final String searchOnCase = "p=0&c=10&f=case_id=" + processInstance.getId();

        //when-then
        assertThat(isAuthorized(supervisor, "GET", "caseVariable", caseVariable, null)).isTrue();
        assertThat(isAuthorized(supervisor, "PUT", "caseVariable", caseVariable, null)).isTrue();
        assertThat(isAuthorized(supervisor, "GET", "caseVariable", null, searchOnCase)).isTrue();
        assertThat(isAuthorized(actor, "GET", "caseVariable", caseVariable, null)).isFalse();
        assertThat(isAuthorized(actor, "PUT", "caseVariable", caseVariable, null)).isFalse();
        assertThat(isAuthorized(actor, "GET", "caseVariable", null, searchOnCase)).isFalse();
        assertThat(isAuthorized(outsider, "GET", "caseVariable", caseVariable, null)).isFalse();
    }

    @Test
    public void isAuthorized_should_let_only_the_supervisor_get_the_archived_variables_of_a_running_case()
            throws Exception {
        //given
        final String caseVariable = processInstance.getId() + "/" + CASE_DATA;

        //when-then
        assertThat(isAuthorized(supervisor, "archivedCaseVariable", caseVariable, null)).isTrue();
        assertThat(isAuthorized(actor, "archivedCaseVariable", caseVariable, null)).isFalse();
        assertThat(isAuthorized(outsider, "archivedCaseVariable", caseVariable, null)).isFalse();
    }

    @Test
    public void isAuthorized_should_let_only_the_supervisor_get_the_archived_variables_of_a_finished_case()
            throws Exception {
        //given
        executeTaskAsActorAndWaitForTheCaseToFinish();
        final String caseVariable = processInstance.getId() + "/" + CASE_DATA;
        final String searchOnCase = "p=0&c=10&f=case_id=" + processInstance.getId();
        // the resource reads the archived variable with the id of the case, as the rule does
        assertThat(getProcessAPI().getArchivedProcessDataInstance(CASE_DATA, processInstance.getId()).getValue())
                .isEqualTo("caseValue");

        //when-then
        assertThat(isAuthorized(supervisor, "archivedCaseVariable", caseVariable, null)).isTrue();
        assertThat(isAuthorized(actor, "archivedCaseVariable", caseVariable, null)).isFalse();
        assertThat(isAuthorized(outsider, "archivedCaseVariable", caseVariable, null)).isFalse();

        assertThat(isAuthorized(supervisor, "archivedCaseVariable", null, searchOnCase)).isTrue();
        assertThat(isAuthorized(actor, "archivedCaseVariable", null, searchOnCase)).isFalse();
        assertThat(isAuthorized(outsider, "archivedCaseVariable", null, searchOnCase)).isFalse();
        assertThat(isAuthorized(supervisor, "archivedCaseVariable", null, "p=0&c=10")).isFalse();
        assertThat(isAuthorized(supervisor, "archivedCaseVariable", null, searchOnCase + "&f=case_id=" + UNKNOWN_ID))
                .isFalse();
        // a second case, named with an encoded filter: the resource decodes it
        assertThat(isAuthorized(supervisor, "archivedCaseVariable", null,
                searchOnCase + "&f=case%5Fid%3D" + UNKNOWN_ID)).isFalse();
    }

    @Test
    public void isAuthorized_should_refuse_the_variables_of_an_unknown_case_or_activity() throws Exception {
        //given
        final String unknownVariable = UNKNOWN_ID + "/" + CASE_DATA;

        //when-then
        assertThat(isAuthorized(supervisor, "GET", "caseVariable", unknownVariable, null)).isFalse();
        assertThat(isAuthorized(supervisor, "PUT", "caseVariable", unknownVariable, null)).isFalse();
        assertThat(isAuthorized(supervisor, "archivedCaseVariable", unknownVariable, null)).isFalse();
        assertThat(isAuthorized(supervisor, "archivedCaseVariable", null, "p=0&c=10&f=case_id=" + UNKNOWN_ID))
                .isFalse();
        assertThat(isAuthorized(supervisor, "activityVariable", unknownVariable, null)).isFalse();
        assertThat(isAuthorized(supervisor, "archivedActivityVariable", unknownVariable, null)).isFalse();
    }

    private void executeTaskAsActorAndWaitForTheCaseToFinish() throws Exception {
        getProcessAPI().assignUserTask(taskId, actor.getId());
        // executed in the name of the actor: the session of the test is the one of the technical user
        getProcessAPI().executeUserTask(actor.getId(), taskId, null);
        waitForProcessToFinish(processInstance);
    }

    private long getIdOfTheFinishedGateway() throws Exception {
        final SearchOptions gatewayOfTheCase = new SearchOptionsBuilder(0, 1)
                .filter(ArchivedFlowNodeInstanceSearchDescriptor.ROOT_PROCESS_INSTANCE_ID, processInstance.getId())
                .filter(ArchivedFlowNodeInstanceSearchDescriptor.NAME, GATEWAY).done();
        return getProcessAPI().searchArchivedFlowNodeInstances(gatewayOfTheCase).getResult().get(0)
                .getSourceObjectId();
    }

    private boolean isAuthorized(final User user, final String resourceName, final String resourceId,
            final String queryString) throws Exception {
        return isAuthorized(user, "GET", resourceName, resourceId, queryString);
    }

    private boolean isAuthorized(final User user, final String method, final String resourceName,
            final String resourceId, final String queryString) throws Exception {
        logoutThenloginAs(user.getUserName(), PASSWORD);
        try {
            return getPermissionAPI()
                    .isAuthorized(new APICallContext(method, "bpm", resourceName, resourceId, queryString, null));
        } finally {
            logoutThenlogin();
        }
    }
}
