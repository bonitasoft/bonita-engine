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

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.bonitasoft.engine.TestWithTechnicalUser;
import org.bonitasoft.engine.api.permission.APICallContext;
import org.bonitasoft.engine.bpm.document.Document;
import org.bonitasoft.engine.bpm.flownode.HumanTaskInstance;
import org.bonitasoft.engine.bpm.process.ProcessDefinition;
import org.bonitasoft.engine.bpm.process.ProcessInstance;
import org.bonitasoft.engine.bpm.process.impl.ProcessDefinitionBuilder;
import org.bonitasoft.engine.expression.ExpressionBuilder;
import org.bonitasoft.engine.identity.User;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Checks the default dynamic rule of the document download URLs against the documents of real cases: only the users
 * involved in the case of a document, their manager and the process supervisors can download it. The resources of a
 * process are for the users who can start it (it must be enabled), for its supervisors and, when the request names a
 * running task or case, for the users involved in this case.
 * The users of this test have no profile, so they have no static permission: an authorized call can only come from
 * the dynamic rule.
 */
public class DownloadDocumentPermissionRuleIT extends TestWithTechnicalUser {

    private static final String INITIATOR_ACTOR_NAME = "Initiators";
    private static final String RESOURCE = "resourceFileName=file.txt";
    private static final byte[] CONTENT = "content".getBytes(StandardCharsets.UTF_8);

    private User manager;
    private User actor;
    private User supervisor;
    private User initiator;
    private User outsider;
    private ProcessDefinition processDefinition;
    private ProcessDefinition processOfOutsider;
    private ProcessInstance processInstance;
    private ProcessInstance caseOfOutsider;
    private long taskId;
    private Document document;
    private Document documentOfOutsider;

    @Override
    @Before
    public void before() throws Exception {
        super.before();
        manager = createUser("document.manager", PASSWORD);
        actor = createUser("document.actor", PASSWORD, manager.getId());
        supervisor = createUser("document.supervisor", PASSWORD);
        initiator = createUser("document.initiator", PASSWORD);
        outsider = createUser("document.outsider", PASSWORD);

        final ProcessDefinitionBuilder builder = new ProcessDefinitionBuilder()
                .createNewInstance("ProcessWithDocuments", "1.0");
        builder.setActorInitiator(INITIATOR_ACTOR_NAME);
        builder.addActor(ACTOR_NAME);
        builder.addUserTask("step1", ACTOR_NAME);
        processDefinition = deployAndEnableProcessWithActor(builder.done(), List.of(INITIATOR_ACTOR_NAME, ACTOR_NAME),
                List.of(initiator, actor));
        getProcessAPI().createProcessSupervisorForUser(processDefinition.getId(), supervisor.getId());

        processInstance = getProcessAPI().startProcess(processDefinition.getId());
        document = attachDocument(processInstance);
        taskId = waitForUserTask(processInstance, "step1");
        // the outsider is only involved in other cases: one of the same process, and one with a pending task
        caseOfOutsider = getProcessAPI().startProcess(outsider.getId(), processDefinition.getId());
        documentOfOutsider = attachDocument(caseOfOutsider);
        waitForUserTask(caseOfOutsider, "step1");
        final ProcessDefinitionBuilder otherBuilder = new ProcessDefinitionBuilder()
                .createNewInstance("ProcessOfOutsider", "1.0");
        otherBuilder.addActor(ACTOR_NAME);
        otherBuilder.addUserTask("otherStep", ACTOR_NAME);
        processOfOutsider = deployAndEnableProcessWithActor(otherBuilder.done(), ACTOR_NAME, outsider);
        waitForUserTask(getProcessAPI().startProcess(processOfOutsider.getId()), "otherStep");
    }

    @Override
    @After
    public void after() throws Exception {
        cleanSupervisors();
        disableAndDeleteProcess(processDefinition, processOfOutsider);
        deleteUsers(actor, manager, supervisor, initiator, outsider);
        super.after();
    }

    @Test
    public void isAuthorized_should_let_only_involved_users_download_a_document_of_a_running_case() throws Exception {
        assertOnlyInvolvedUsersCanDownload(document);
    }

    @Test
    public void isAuthorized_should_let_only_involved_users_download_a_document_of_a_finished_case() throws Exception {
        //given
        getProcessAPI().assignUserTask(taskId, actor.getId());
        // executed in the name of the actor: the session of the test is the one of the technical user
        getProcessAPI().executeUserTask(actor.getId(), taskId, null);
        waitForProcessToFinish(processInstance);

        //when-then
        assertOnlyInvolvedUsersCanDownload(document);
    }

    @Test
    public void isAuthorized_should_let_only_involved_users_download_the_previous_version_of_a_document()
            throws Exception {
        //given
        getProcessAPI().attachNewDocumentVersion(processInstance.getId(), document.getName(), "file.txt",
                "text/plain", "new content".getBytes(StandardCharsets.UTF_8));

        //when-then
        assertThat(isAuthorizedOnAllUrls(actor, byContentStorageId(document))).containsOnly(true);
        assertThat(isAuthorizedOnAllUrls(supervisor, byContentStorageId(document))).containsOnly(true);
        assertThat(isAuthorizedOnAllUrls(outsider, byContentStorageId(document))).containsOnly(false);
    }

    @Test
    public void isAuthorized_should_check_all_the_documents_of_the_request() throws Exception {
        assertThat(isAuthorizedOnAllUrls(outsider, byId(documentOfOutsider))).containsOnly(true);
        assertThat(isAuthorizedOnAllUrls(outsider, byContentStorageId(documentOfOutsider))).containsOnly(true);

        assertThat(isAuthorizedOnAllUrls(outsider, byId(document) + "&fileName=x&contentStorageId=x"))
                .containsOnly(false);
        assertThat(isAuthorizedOnAllUrls(outsider, byId(document) + "&" + byContentStorageId(documentOfOutsider)))
                .containsOnly(false);
        assertThat(isAuthorizedOnAllUrls(outsider, byId(documentOfOutsider) + "&" + byContentStorageId(document)))
                .containsOnly(false);
        assertThat(isAuthorizedOnAllUrls(supervisor, byId(document) + "&" + byContentStorageId(document)))
                .containsOnly(true);
    }

    @Test
    public void isAuthorized_should_refuse_the_documents_of_a_deleted_case() throws Exception {
        //given
        getProcessAPI().deleteProcessInstance(processInstance.getId());

        //when-then
        for (final User user : List.of(actor, supervisor, outsider)) {
            assertThat(isAuthorizedOnAllUrls(user, byContentStorageId(document))).containsOnly(false);
            assertThat(isAuthorizedOnAllUrls(user, byId(document))).containsOnly(false);
        }
    }

    @Test
    public void isAuthorized_should_let_only_initiators_and_supervisors_download_the_resources_of_a_process()
            throws Exception {
        assertOnlyTheseUsersCanDownloadResources("process=" + processDefinition.getId(), initiator, supervisor);
    }

    @Test
    public void isAuthorized_should_refuse_the_resources_of_a_disabled_process_to_initiators() throws Exception {
        //given
        getProcessAPI().disableProcess(processDefinition.getId());
        try {
            //when-then
            assertOnlyTheseUsersCanDownloadResources("process=" + processDefinition.getId(), supervisor);
            // the running cases of a disabled process go on, so the users involved in them still need its resources
            for (final String parameter : List.of("task=" + taskId, "instance=" + processInstance.getId())) {
                assertOnlyTheseUsersCanDownloadResources(parameter, supervisor, actor, manager);
            }
        } finally {
            getProcessAPI().enableProcess(processDefinition.getId());
        }
    }

    @Test
    public void isAuthorized_should_let_involved_users_download_the_resources_of_the_process_of_a_case()
            throws Exception {
        for (final String parameter : List.of("task=" + taskId, "instance=" + processInstance.getId())) {
            assertOnlyTheseUsersCanDownloadResources(parameter, initiator, supervisor, actor, manager);
        }
        // the outsider started this other case
        assertThat(isAuthorizedOnAllUrls(outsider, RESOURCE + "&instance=" + caseOfOutsider.getId()))
                .containsOnly(true);
    }

    @Test
    public void isAuthorized_should_ignore_the_case_when_the_process_or_the_task_of_a_resource_is_given()
            throws Exception {
        final String ownCase = "&instance=" + caseOfOutsider.getId();
        assertThat(isAuthorizedOnAllUrls(outsider, RESOURCE + ownCase + "&process=" + processDefinition.getId()))
                .containsOnly(false);
        assertThat(isAuthorizedOnAllUrls(outsider, RESOURCE + ownCase + "&task=" + taskId)).containsOnly(false);
    }

    @Test
    public void isAuthorized_should_refuse_the_resources_requested_with_a_finished_task_or_case() throws Exception {
        //given
        getProcessAPI().assignUserTask(taskId, actor.getId());
        getProcessAPI().executeUserTask(actor.getId(), taskId, null);
        waitForProcessToFinish(processInstance);

        //when-then: the servlets do not find the process of an archived task or case
        for (final String parameter : List.of("task=" + taskId, "instance=" + processInstance.getId())) {
            assertOnlyTheseUsersCanDownloadResources(parameter);
        }
    }

    @Test
    public void isAuthorized_should_let_involved_users_download_the_resources_of_a_called_process() throws Exception {
        //given
        final ProcessDefinitionBuilder calledProcess = new ProcessDefinitionBuilder()
                .createNewInstance("CalledProcess", "1.0");
        calledProcess.addActor(ACTOR_NAME);
        calledProcess.addUserTask("calledStep", ACTOR_NAME);
        final ProcessDefinition calledDefinition = deployAndEnableProcessWithActor(calledProcess.done(), ACTOR_NAME,
                actor);
        final ProcessDefinitionBuilder callingProcess = new ProcessDefinitionBuilder()
                .createNewInstance("CallingProcess", "1.0");
        callingProcess.addCallActivity("call", new ExpressionBuilder().createConstantStringExpression("CalledProcess"),
                new ExpressionBuilder().createConstantStringExpression("1.0"));
        final ProcessDefinition callingDefinition = deployAndEnableProcess(callingProcess.done());
        try {
            final HumanTaskInstance calledTask = waitForUserTaskAndGetIt(
                    getProcessAPI().startProcess(callingDefinition.getId()), "calledStep");

            //when-then
            for (final String parameter : List.of("task=" + calledTask.getId(),
                    "instance=" + calledTask.getParentProcessInstanceId())) {
                assertThat(isAuthorizedOnAllUrls(actor, RESOURCE + "&" + parameter)).as(parameter).containsOnly(true);
                assertThat(isAuthorizedOnAllUrls(outsider, RESOURCE + "&" + parameter)).as(parameter)
                        .containsOnly(false);
            }
        } finally {
            disableAndDeleteProcess(callingDefinition, calledDefinition);
        }
    }

    @Test
    public void isAuthorized_should_refuse_the_resources_of_an_unknown_process() throws Exception {
        for (final String parameters : List.of("", "&process=1", "&task=1234567", "&instance=1234567")) {
            assertThat(isAuthorizedOnAllUrls(initiator, RESOURCE + parameters)).as(parameters)
                    .containsOnly(false);
        }
    }

    @Test
    public void isAuthorized_should_not_let_initiators_download_a_document_with_a_resource_of_their_process()
            throws Exception {
        final String resource = "&" + RESOURCE + "&process=" + processDefinition.getId();
        assertThat(isAuthorizedOnAllUrls(initiator, byId(document) + resource)).containsOnly(false);
        assertThat(isAuthorizedOnAllUrls(initiator, byContentStorageId(document) + resource)).containsOnly(false);
    }

    private void assertOnlyInvolvedUsersCanDownload(final Document document) throws Exception {
        for (final String queryString : List.of(byId(document), byContentStorageId(document))) {
            for (final User user : List.of(actor, manager, supervisor)) {
                assertThat(isAuthorizedOnAllUrls(user, queryString)).as(user.getUserName() + " with " + queryString)
                        .containsOnly(true);
            }
            assertThat(isAuthorizedOnAllUrls(outsider, queryString)).as("outsider with " + queryString)
                    .containsOnly(false);
        }
    }

    private void assertOnlyTheseUsersCanDownloadResources(final String parameter, final User... allowedUsers)
            throws Exception {
        final List<User> allowed = List.of(allowedUsers);
        for (final User user : List.of(initiator, supervisor, actor, manager, outsider)) {
            assertThat(isAuthorizedOnAllUrls(user, RESOURCE + "&" + parameter))
                    .as(user.getUserName() + " with " + parameter).containsOnly(allowed.contains(user));
        }
    }

    private Document attachDocument(final ProcessInstance processInstance) throws Exception {
        return getProcessAPI().attachDocument(processInstance.getId(), "document", "file.txt", "text/plain", CONTENT);
    }

    private static String byId(final Document document) {
        return "document=" + document.getId();
    }

    private static String byContentStorageId(final Document document) {
        return "fileName=file.txt&contentStorageId=" + document.getContentStorageId();
    }

    /**
     * @return the answers for the URLs of the image and of the download servlets, in the way the web application
     *         splits them
     */
    private List<Boolean> isAuthorizedOnAllUrls(final User user, final String queryString) throws Exception {
        logoutThenloginAs(user.getUserName(), PASSWORD);
        try {
            return List.of(
                    isAuthorized("portal", "formsDocumentImage", null, queryString),
                    isAuthorized("API", "formsDocumentImage", null, queryString),
                    isAuthorized("portal", "custom-page", "API/formsDocumentImage", queryString),
                    isAuthorized("portal", "documentDownload", null, queryString),
                    isAuthorized("API", "documentDownload", null, queryString),
                    isAuthorized("portal", "custom-page", "API/documentDownload", queryString),
                    isAuthorized("portal", "formsDocumentDownload", null, queryString),
                    isAuthorized("portal", "downloadDocument", null, queryString));
        } finally {
            logoutThenlogin();
        }
    }

    private boolean isAuthorized(final String apiName, final String resourceName, final String resourceId,
            final String queryString) throws Exception {
        return getPermissionAPI()
                .isAuthorized(new APICallContext("GET", apiName, resourceName, resourceId, queryString, null));
    }
}
