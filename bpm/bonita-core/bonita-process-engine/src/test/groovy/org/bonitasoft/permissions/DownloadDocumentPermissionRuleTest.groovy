/**
 * Copyright (C) 2017 Bonitasoft S.A.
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

import org.bonitasoft.engine.api.APIAccessor
import org.bonitasoft.engine.api.Logger
import org.bonitasoft.engine.api.ProcessAPI
import org.bonitasoft.engine.api.permission.APICallContext
import org.bonitasoft.engine.api.permission.PermissionRule
import org.bonitasoft.engine.bpm.document.Document
import org.bonitasoft.engine.bpm.document.ArchivedDocument
import org.bonitasoft.engine.bpm.flownode.ActivityInstance
import org.bonitasoft.engine.bpm.flownode.HumanTaskInstance
import org.bonitasoft.engine.bpm.flownode.HumanTaskInstanceSearchDescriptor
import org.bonitasoft.engine.bpm.process.ProcessInstance
import org.bonitasoft.engine.bpm.process.ArchivedProcessInstance
import org.bonitasoft.engine.identity.User
import org.bonitasoft.engine.search.SearchFilterOperation
import org.bonitasoft.engine.search.impl.SearchFilter
import org.bonitasoft.engine.search.SearchOptions
import org.bonitasoft.engine.search.SearchResult
import org.bonitasoft.engine.search.impl.SearchResultImpl
import org.bonitasoft.engine.session.APISession
import org.bonitasoft.engine.bpm.document.DocumentNotFoundException
import org.bonitasoft.engine.bpm.document.ArchivedDocumentNotFoundException
import org.bonitasoft.engine.bpm.process.ProcessDefinitionNotFoundException
import org.bonitasoft.engine.bpm.process.ProcessDeploymentInfo
import org.bonitasoft.engine.bpm.process.ProcessDeploymentInfoSearchDescriptor
import org.bonitasoft.engine.bpm.process.ProcessInstanceNotFoundException
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatcher
import org.mockito.Mock
import org.mockito.junit.MockitoJUnitRunner

import static org.assertj.core.api.Assertions.assertThat
import static org.mockito.ArgumentMatchers.any
import static org.mockito.ArgumentMatchers.argThat
import static org.mockito.ArgumentMatchers.eq
import static org.mockito.Mockito.doReturn
import static org.mockito.Mockito.doThrow
import static org.mockito.Mockito.lenient
import static org.mockito.Mockito.mock

@RunWith(MockitoJUnitRunner.class)
public class DownloadDocumentPermissionRuleTest {

    @Mock
    def APISession apiSession
    @Mock
    def APICallContext apiCallContext
    @Mock
    def APIAccessor apiAccessor
    @Mock
    def Logger logger
    def PermissionRule rule = new DownloadDocumentPermissionRule()
    @Mock
    def ProcessAPI processAPI
    @Mock
    def User user
    def long currentUserId = 16l

    @Before
    public void before() {

        doReturn(processAPI).when(apiAccessor).getProcessAPI()
        doReturn(currentUserId).when(apiSession).getUserId()
    }

    @Test
    public void isAllowed_should_deny_on_GET_document_not_found() {
        //given
        havingParameters([document: "45"])
        doThrow(new DocumentNotFoundException("")).when(processAPI).getDocument(45L)
        doThrow(new ArchivedDocumentNotFoundException(new Exception(""))).when(processAPI).getArchivedVersionOfProcessDocument(45L)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_deny_on_GET_document_id_not_a_number() {
        //given
        havingParameters([document: "x"])
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_deny_on_GET_content_storage_id_not_found() {
        //given
        havingParameters([contentStorageId: "45", fileName: "test.txt"])
        doReturn(new SearchResultImpl(0, [])).when(processAPI).searchDocuments(any(SearchOptions.class))
        doReturn(new SearchResultImpl(0, [])).when(processAPI).searchArchivedDocuments(any(SearchOptions.class))
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_deny_on_GET_content_storage_id_not_a_number() {
        //given
        havingParameters([contentStorageId: "x", fileName: "test.txt"])
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_deny_on_GET_without_document() {
        [[:], [fileName: "test.txt"], [contentStorageId: "45"]].each { parameters ->
            //given
            havingParameters(parameters)
            //when
            def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
            //then
            assertThat(isAuthorized).as("request with " + parameters).isFalse()
        }
    }

    @Test
    public void isAllowed_should_deny_on_GET_document_of_another_case_with_any_content_storage_id() {
        //given
        havingDocumentInProcessInstance(46L, 456L)
        havingContentStorageIdInProcessInstance(123L)
        lenient().doReturn(true).when(processAPI).isInvolvedInProcessInstance(currentUserId, 123L)
        havingNoInvolvementInProcessInstance(456L)
        ["x", "", "45"].each { contentStorageId ->
            havingParameters([document: "46", contentStorageId: contentStorageId, fileName: "test.txt"])
            //when
            def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
            //then
            assertThat(isAuthorized).as("request with contentStorageId=" + contentStorageId).isFalse()
        }
    }

    @Test
    public void isAllowed_should_deny_on_GET_content_storage_id_of_another_case_with_document_of_an_own_case() {
        //given
        havingDocumentInProcessInstance(46L, 123L)
        havingContentStorageIdInProcessInstance(456L)
        lenient().doReturn(true).when(processAPI).isInvolvedInProcessInstance(currentUserId, 123L)
        havingNoInvolvementInProcessInstance(456L)
        havingParameters([document: "46", contentStorageId: "45", fileName: "test.txt"])
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_allow_on_GET_document_and_content_storage_id_of_an_own_case() {
        //given
        havingDocumentInProcessInstance(46L, 123L)
        havingContentStorageIdInProcessInstance(123L)
        doReturn(true).when(processAPI).isInvolvedInProcessInstance(currentUserId, 123L)
        havingParameters([document: "46", contentStorageId: "45", fileName: "test.txt"])
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    @Test
    public void isAllowed_should_deny_on_GET_file_path() {
        //given
        havingProcessStartableByCurrentUser(789L)
        havingDocumentInProcessInstance(46L, 123L)
        havingContentStorageIdInProcessInstance(123L)
        lenient().doReturn(true).when(processAPI).isInvolvedInProcessInstance(currentUserId, 123L)
        [
            [filePath: "key.txt"],
            [filePath: "key.txt", document: "46"],
            [filePath: "", document: "46"],
            [filePath: "key.txt", resourceFileName: "logo.png", process: "789"]
        ].each { parameters ->
            havingParameters(parameters)
            //when
            def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
            //then
            assertThat(isAuthorized).as("request with " + parameters).isFalse()
        }
    }

    @Test
    public void isAllowed_should_allow_on_GET_resource_of_a_process_that_the_user_can_start() {
        //given
        havingProcessStartableByCurrentUser(789L)
        havingParameters([resourceFileName: "logo.png", process: "789"])
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    @Test
    public void isAllowed_should_allow_on_GET_resource_of_a_supervised_process() {
        //given
        havingProcessNotStartableByCurrentUser(789L)
        doReturn(true).when(processAPI).isUserProcessSupervisor(789L, currentUserId)
        havingParameters([resourceFileName: "logo.png", process: "789"])
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    @Test
    public void isAllowed_should_deny_on_GET_resource_of_a_process_with_user_who_cannot_start_it_nor_supervisor() {
        //given
        havingProcessNotStartableByCurrentUser(789L)
        havingParameters([resourceFileName: "logo.png", process: "789"])
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_check_the_process_of_the_task_or_of_the_case_on_GET_resource() {
        //given
        havingProcessStartableByCurrentUser(789L)
        havingProcessNotStartableByCurrentUser(987L)
        doReturn(789L).when(processAPI).getProcessDefinitionIdFromActivityInstanceId(1L)
        doReturn(987L).when(processAPI).getProcessDefinitionIdFromActivityInstanceId(2L)
        doReturn(789L).when(processAPI).getProcessDefinitionIdFromProcessInstanceId(1L)
        doReturn(987L).when(processAPI).getProcessDefinitionIdFromProcessInstanceId(2L)
        havingTaskInProcessInstance(2L, 2L)
        havingNoInvolvementInProcessInstance(2L)
        [
            [[task: "1"], true],
            [[task: "2"], false],
            [[instance: "1"], true],
            [[instance: "2"], false],
            // the servlets read the process, then the task, then the case
            [[process: "987", task: "1", instance: "1"], false],
            [[process: "789", task: "2", instance: "2"], true],
            [[task: "2", instance: "1"], false],
            [[task: "1", instance: "2"], true]
        ].each { parameters, expected ->
            havingParameters([resourceFileName: "logo.png"] + parameters)
            //when
            def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
            //then
            assertThat(isAuthorized).as("resource with " + parameters).isEqualTo(expected)
        }
    }

    @Test
    public void isAllowed_should_allow_on_GET_resource_of_a_task_or_of_a_case_that_the_user_is_involved_in() {
        //given
        havingProcessNotStartableByCurrentUser(987L)
        doReturn(987L).when(processAPI).getProcessDefinitionIdFromActivityInstanceId(any(Long.class))
        doReturn(987L).when(processAPI).getProcessDefinitionIdFromProcessInstanceId(any(Long.class))
        havingTaskInProcessInstance(1L, 123L)
        havingTaskInProcessInstance(2L, 456L)
        doReturn(true).when(processAPI).isInvolvedInProcessInstance(currentUserId, 123L)
        havingNoInvolvementInProcessInstance(456L)
        [
            [[task: "1"], true],
            [[task: "2"], false],
            [[instance: "123"], true],
            [[instance: "456"], false],
            // only the parameter that the servlets use to find the process counts
            [[process: "987", task: "1", instance: "123"], false],
            [[task: "2", instance: "123"], false],
            [[task: "1", instance: "456"], true]
        ].each { parameters, expected ->
            havingParameters([resourceFileName: "logo.png"] + parameters)
            //when
            def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
            //then
            assertThat(isAuthorized).as("resource with " + parameters).isEqualTo(expected)
        }
    }

    @Test
    public void isAllowed_should_deny_on_GET_resource_when_the_process_is_not_found() {
        //given
        doThrow(new ProcessDefinitionNotFoundException("")).when(processAPI).getProcessDefinitionIdFromActivityInstanceId(1L)
        doThrow(new ProcessDefinitionNotFoundException("")).when(processAPI).getProcessDefinitionIdFromProcessInstanceId(1L)
        [[:], [process: "x"], [process: ""], [task: "x"], [task: "1"], [instance: "x"], [instance: "1"]].each { parameters ->
            havingParameters([resourceFileName: "logo.png"] + parameters)
            //when
            def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
            //then
            assertThat(isAuthorized).as("resource with " + parameters).isFalse()
        }
    }

    @Test
    public void isAllowed_should_check_both_the_resource_and_the_documents_on_GET() {
        //given
        havingProcessStartableByCurrentUser(789L)
        havingProcessNotStartableByCurrentUser(987L)
        havingDocumentInProcessInstance(46L, 123L)
        havingDocumentInProcessInstance(47L, 456L)
        havingContentStorageIdInProcessInstance(456L)
        doReturn(true).when(processAPI).isInvolvedInProcessInstance(currentUserId, 123L)
        havingNoInvolvementInProcessInstance(456L)
        [
            [[process: "789", document: "46"], true],
            [[process: "987", document: "46"], false],
            [[process: "789", document: "47"], false],
            [[process: "789", document: "x"], false],
            [[process: "789", contentStorageId: "45", fileName: "test.txt"], false]
        ].each { parameters, expected ->
            havingParameters([resourceFileName: "logo.png"] + parameters)
            //when
            def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
            //then
            assertThat(isAuthorized).as("resource with " + parameters).isEqualTo(expected)
        }
    }

    @Test
    public void isAllowed_should_deny_on_GET_with_user_not_involved_nor_supervisor() {
        //given
        havingDocumentParameter()
        havingInvolvementInProcessInstance(false, false, false, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_deny_on_GET_with_user_not_involved_nor_supervisor_on_archived_case() {
        //given
        havingDocumentParameter()
        havingInvolvementInArchivedProcessInstance(false, false, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_deny_on_GET_content_storage_id_with_user_not_involved_nor_supervisor() {
        //given
        havingContentStorageIdParameter()
        havingInvolvementInProcessInstance(false, false, false, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_deny_on_GET_content_storage_id_with_user_not_involved_nor_supervisor_on_archived_case() {
        //given
        havingContentStorageIdParameterForArchivedDocument()
        havingInvolvementInArchivedProcessInstance(false, false, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isFalse()
    }

    @Test
    public void isAllowed_should_allow_on_GET_with_user_not_involved_but_supervisor() {
        //given
        havingDocumentParameter()
        havingInvolvementInProcessInstance(true, false, false, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    @Test
    public void isAllowed_should_allow_on_GET_with_user_involved() {
        //given
        havingDocumentParameter()
        havingInvolvementInProcessInstance(false, true, false, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    @Test
    public void isAllowed_should_allow_on_GET_with_user_involved_on_archived_case() {
        //given
        havingDocumentParameter()
        havingInvolvementInArchivedProcessInstance(false, true, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    @Test
    public void isAllowed_should_allow_on_GET_with_manager_of_involved_user() {
        //given
        havingDocumentParameter()
        havingInvolvementInProcessInstance(false, false, true, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    @Test
    public void isAllowed_should_allow_on_GET_with_user_involved_and_supervisor() {
        //given
        havingDocumentParameter()
        havingInvolvementInProcessInstance(true, true, true, false)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    @Test
    public void isAllowed_should_allow_on_GET_with_user_involved_in_process_instance_as_subprocess() {
        //given
        havingDocumentParameter()
        havingInvolvementInProcessInstance(false, false, false, true)
        //when
        def isAuthorized = rule.isAllowed(apiSession, apiCallContext, apiAccessor, logger)
        //then
        assertThat(isAuthorized).isTrue()
    }

    def havingParameters(Map<String, String> parameters) {
        doReturn(true).when(apiCallContext).isGET()
        doReturn(parameters.collectEntries { name, value -> [name, [value] as String[]] }).when(apiCallContext).getParameters()
    }

    def havingDocumentInProcessInstance(long documentId, long processInstanceId) {
        def document = mock(Document.class)
        lenient().doReturn(processInstanceId).when(document).getProcessInstanceId()
        lenient().doReturn(document).when(processAPI).getDocument(documentId)
    }

    def havingContentStorageIdInProcessInstance(long processInstanceId) {
        def document = mock(Document.class)
        lenient().doReturn(processInstanceId).when(document).getProcessInstanceId()
        lenient().doReturn(new SearchResultImpl(1, [document])).when(processAPI).searchDocuments(any(SearchOptions.class))
    }

    def havingProcessStartableByCurrentUser(long processDefinitionId) {
        lenient().doReturn(new SearchResultImpl(1, [mock(ProcessDeploymentInfo.class)])).when(processAPI)
        .searchProcessDeploymentInfosCanBeStartedBy(eq(currentUserId), argThat(isSearchFilteredOn(ProcessDeploymentInfoSearchDescriptor.PROCESS_ID, processDefinitionId)))
    }

    def havingProcessNotStartableByCurrentUser(long processDefinitionId) {
        lenient().doReturn(new SearchResultImpl(0, [])).when(processAPI)
        .searchProcessDeploymentInfosCanBeStartedBy(eq(currentUserId), argThat(isSearchFilteredOn(ProcessDeploymentInfoSearchDescriptor.PROCESS_ID, processDefinitionId)))
    }

    ArgumentMatcher<SearchOptions> isSearchFilteredOn(String field, long value) {
        def filter = new SearchFilter(field, SearchFilterOperation.EQUALS, value)
        return { SearchOptions options -> options?.filters == [filter] } as ArgumentMatcher<SearchOptions>
    }

    def havingTaskInProcessInstance(long taskId, long processInstanceId) {
        def task = mock(ActivityInstance.class)
        lenient().doReturn(processInstanceId).when(task).getParentProcessInstanceId()
        lenient().doReturn(task).when(processAPI).getActivityInstance(taskId)
    }

    def havingNoInvolvementInProcessInstance(long processInstanceId) {
        def instance = mock(ProcessInstance.class)
        lenient().doReturn(2048L).when(instance).getProcessDefinitionId()
        lenient().doReturn(instance).when(processAPI).getProcessInstance(processInstanceId)
        // the user has a pending task, but in another case
        lenient().doReturn(new SearchResultImpl(1, [mock(HumanTaskInstance.class)])).when(processAPI)
        .searchMyAvailableHumanTasks(eq(currentUserId), any(SearchOptions.class))
        lenient().doReturn(new SearchResultImpl(0, [])).when(processAPI)
        .searchMyAvailableHumanTasks(eq(currentUserId), argThat(isSearchFilteredOn(HumanTaskInstanceSearchDescriptor.PARENT_PROCESS_INSTANCE_ID, processInstanceId)))
    }

    def havingDocumentParameter() {
        def documentId = "46"
        doReturn(true).when(apiCallContext).isGET()
        doReturn([document: [documentId] as String[]]).when(apiCallContext).getParameters()
        def document = mock(Document.class)
        doReturn(document).when(processAPI).getDocument(Long.valueOf(documentId))
        doReturn(123L).when(document).getProcessInstanceId()
    }

    def havingDocumentParameterForArchivedDocument() {
        def documentId = "46"
        doReturn(true).when(apiCallContext).isGET()
        doReturn([document: [documentId] as String[]]).when(apiCallContext).getParameters()
        doThrow(new DocumentNotFoundException("")).when(processAPI).getDocument(Long.valueOf(documentId))
        def archivedDocument = mock(ArchivedDocument.class)
        doReturn(archivedDocument).when(processAPI).getArchivedVersionOfProcessDocument(Long.valueOf(documentId))
        doReturn(123L).when(archivedDocument).getProcessInstanceId()
    }

    def havingContentStorageIdParameter() {
        doReturn(true).when(apiCallContext).isGET()
        doReturn([contentStorageId: ["45"] as String[], fileName: ["test.txt"] as String[]]).when(apiCallContext).getParameters()
        def document = mock(Document.class)
        doReturn(new SearchResultImpl(1, [document])).when(processAPI).searchDocuments(any(SearchOptions.class))
        doReturn(123L).when(document).getProcessInstanceId()
    }

    def havingContentStorageIdParameterForArchivedDocument() {
        doReturn(true).when(apiCallContext).isGET()
        doReturn([contentStorageId: ["45"] as String[], fileName: ["test.txt"] as String[]]).when(apiCallContext).getParameters()
        doReturn(new SearchResultImpl(0, [])).when(processAPI).searchDocuments(any(SearchOptions.class))
        def document = mock(ArchivedDocument.class)
        doReturn(new SearchResultImpl(1, [document])).when(processAPI).searchArchivedDocuments(any(SearchOptions.class))
        doReturn(123L).when(document).getProcessInstanceId()
    }

    def havingInvolvementInProcessInstance(boolean isSupervisor, boolean isInvolvedIn, boolean isInvolvedAsManager, boolean isInvolvedInForSubprocesses) {
        def instance = mock(ProcessInstance.class)
        doReturn(instance).when(processAPI).getProcessInstance(123L)
        doReturn(2048L).when(instance).getProcessDefinitionId()
        doReturn(isSupervisor).when(processAPI).isUserProcessSupervisor(2048L, currentUserId)
        doReturn(isInvolvedIn).when(processAPI).isInvolvedInProcessInstance(currentUserId, 123L)
        doReturn(isInvolvedAsManager).when(processAPI).isManagerOfUserInvolvedInProcessInstance(currentUserId, 123L)
        def searchResult = mock(SearchResult.class)
        if (isInvolvedInForSubprocesses) {
            doReturn(1L).when(searchResult).getCount()
        }
        doReturn(searchResult).when(processAPI)
                .searchMyAvailableHumanTasks(eq(currentUserId), argThat(isSearchFilteredOn(HumanTaskInstanceSearchDescriptor.PARENT_PROCESS_INSTANCE_ID, 123L)))
    }

    def havingInvolvementInArchivedProcessInstance(boolean isSupervisor, boolean isInvolvedIn, boolean isInvolvedAsManager) {
        def archivedInstance = mock(ArchivedProcessInstance.class)
        doThrow(new ProcessInstanceNotFoundException("")).when(processAPI).getProcessInstance(123L)
        doReturn(archivedInstance).when(processAPI).getFinalArchivedProcessInstance(123L)
        doReturn(2048L).when(archivedInstance).getProcessDefinitionId()
        doReturn(isSupervisor).when(processAPI).isUserProcessSupervisor(2048L, currentUserId)
        doReturn(isInvolvedIn).when(processAPI).isInvolvedInProcessInstance(currentUserId, 123L)
        doReturn(isInvolvedAsManager).when(processAPI).isManagerOfUserInvolvedInProcessInstance(currentUserId, 123L)
        def searchResult = mock(SearchResult.class)
        doReturn(searchResult).when(processAPI)
                .searchMyAvailableHumanTasks(eq(currentUserId), argThat(isSearchFilteredOn(HumanTaskInstanceSearchDescriptor.PARENT_PROCESS_INSTANCE_ID, 123L)))
    }
}
