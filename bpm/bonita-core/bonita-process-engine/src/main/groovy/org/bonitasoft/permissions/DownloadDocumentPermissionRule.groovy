/**
 * Copyright (C) 2017 BonitaSoft S.A.
 * BonitaSoft, 32 rue Gustave Eiffel - 38000 Grenoble
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 2.0 of the License, or
 * (at your option) any later version.
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 **/

package org.bonitasoft.permissions

import com.fasterxml.jackson.databind.ObjectMapper

import org.bonitasoft.engine.api.APIAccessor
import org.bonitasoft.engine.api.Logger
import org.bonitasoft.engine.api.ProcessAPI
import org.bonitasoft.engine.api.permission.APICallContext
import org.bonitasoft.engine.api.permission.PermissionRule
import org.bonitasoft.engine.bpm.document.DocumentsSearchDescriptor
import org.bonitasoft.engine.bpm.document.DocumentNotFoundException
import org.bonitasoft.engine.bpm.document.ArchivedDocumentNotFoundException
import org.bonitasoft.engine.bpm.flownode.HumanTaskInstanceSearchDescriptor
import org.bonitasoft.engine.bpm.process.ProcessDeploymentInfoSearchDescriptor
import org.bonitasoft.engine.exception.BonitaException
import org.bonitasoft.engine.exception.NotFoundException
import org.bonitasoft.engine.search.SearchOptionsBuilder
import org.bonitasoft.engine.session.APISession

/**
 *
 * Let a user access only the documents of the cases that the user is involved in or supervises, and the resources of
 * the processes that the user supervises or can start (a disabled process cannot be started), or of the process of a
 * running task or case that the user is involved in
 *
 * <ul>
 *     <li>portal/documentDownload</li>
 *     <li>portal/downloadDocument</li>
 *     <li>portal/formsDocumentDownload</li>
 *     <li>portal/formsDocumentImage</li>
 * </ul>
 *
 * The servlets do not all read the parameters in the same order, so every file named in the request is checked:
 * the access is refused as soon as one of them is not a document of such a case or a resource of such a process.
 *
 * @author Anthony Birembaut
 */
class DownloadDocumentPermissionRule implements PermissionRule {

    public static final String DOCUMENT_ID_PARAM = "document"

    public static final String CONTENT_STORAGE_ID_PARAM = "contentStorageId"

    public static final String FILE_NAME_PARAM = "fileName"

    public static final String FILE_PATH_PARAM = "filePath"

    public static final String RESOURCE_FILE_NAME_PARAM = "resourceFileName"

    public static final String PROCESS_ID_PARAM = "process"

    public static final String TASK_ID_PARAM = "task"

    public static final String INSTANCE_ID_PARAM = "instance"

    @Override
    public boolean isAllowed(APISession apiSession, APICallContext apiCallContext, APIAccessor apiAccessor, Logger logger) {
        long currentUserId = apiSession.getUserId()

        if (!apiCallContext.isGET()) {
            return false
        }
        def parameters = apiCallContext.getParameters()
        if (parameters.containsKey(FILE_PATH_PARAM)) {
            logger.debug("The requested file is neither a document of a case nor a resource of a process")
            return false
        }
        boolean isProcessResourceRequested = parameters.containsKey(RESOURCE_FILE_NAME_PARAM)
        if (isProcessResourceRequested && !canAccessProcessResources(parameters, apiAccessor, currentUserId, logger)) {
            return false
        }
        // A request may carry a contentStorageId + fileName and/or a document id: every document it names
        // must belong to a case the user is involved in or supervises
        Set<Long> processInstanceIds = []
        if (parameters.containsKey(FILE_NAME_PARAM) && parameters.containsKey(CONTENT_STORAGE_ID_PARAM)) {
            processInstanceIds << getProcessInstanceIdFromContentStorageId(parameters.get(CONTENT_STORAGE_ID_PARAM)[0], apiAccessor, logger)
        }
        if (parameters.containsKey(DOCUMENT_ID_PARAM)) {
            processInstanceIds << getProcessInstanceIdFromDocumentId(parameters.get(DOCUMENT_ID_PARAM)[0], apiAccessor, logger)
        }
        return (isProcessResourceRequested || !processInstanceIds.isEmpty()) && processInstanceIds.every { processInstanceId ->
            processInstanceId != -1l && checkInvolvement(processInstanceId, apiAccessor, currentUserId, logger)
        }
    }

    private boolean canAccessProcessResources(Map<String, String[]> parameters, APIAccessor apiAccessor, long currentUserId, Logger logger) {
        def processAPI = apiAccessor.getProcessAPI()
        try {
            long processDefinitionId = getProcessDefinitionId(parameters, processAPI)
            if (processDefinitionId == -1l) {
                logger.debug("No process, task or instance parameter to find the process of the resource")
                return false
            }
            SearchOptionsBuilder builder = new SearchOptionsBuilder(0, 0)
            builder.filter(ProcessDeploymentInfoSearchDescriptor.PROCESS_ID, processDefinitionId)
            if (processAPI.searchProcessDeploymentInfosCanBeStartedBy(currentUserId, builder.done()).getCount() > 0 ||
                    processAPI.isUserProcessSupervisor(processDefinitionId, currentUserId)) {
                return true
            }
            long processInstanceId = getProcessInstanceIdOfResource(parameters, processAPI)
            return processInstanceId != -1l && isInvolved(processAPI, currentUserId, processInstanceId, logger)
        } catch (NumberFormatException e) {
            logger.debug("The process, task or instance parameter is not a number")
            return false
        } catch (BonitaException e) {
            logger.debug("Error checking if user can access the resources of the process.", e)
            return false
        }
    }

    /**
     * Reads the parameters in the same order as the servlets, to check the process whose resource is served.
     */
    private long getProcessDefinitionId(Map<String, String[]> parameters, ProcessAPI processAPI) {
        if (parameters.containsKey(PROCESS_ID_PARAM)) {
            return Long.valueOf(parameters.get(PROCESS_ID_PARAM)[0])
        }
        if (parameters.containsKey(TASK_ID_PARAM)) {
            return processAPI.getProcessDefinitionIdFromActivityInstanceId(Long.valueOf(parameters.get(TASK_ID_PARAM)[0]))
        }
        if (parameters.containsKey(INSTANCE_ID_PARAM)) {
            return processAPI.getProcessDefinitionIdFromProcessInstanceId(Long.valueOf(parameters.get(INSTANCE_ID_PARAM)[0]))
        }
        return -1l
    }

    /**
     * @return the case from which the servlets find the process, -1 if the request names the process itself: the task
     *         and the case are then ignored, they may be the ones of another process
     */
    private long getProcessInstanceIdOfResource(Map<String, String[]> parameters, ProcessAPI processAPI) {
        if (parameters.containsKey(PROCESS_ID_PARAM)) {
            return -1l
        }
        if (parameters.containsKey(TASK_ID_PARAM)) {
            return processAPI.getActivityInstance(Long.valueOf(parameters.get(TASK_ID_PARAM)[0])).getParentProcessInstanceId()
        }
        return Long.valueOf(parameters.get(INSTANCE_ID_PARAM)[0])
    }

    private long getProcessInstanceIdFromDocumentId(String documentIdStr, APIAccessor apiAccessor, Logger logger) {
        def processInstanceId = -1l
        def processAPI = apiAccessor.getProcessAPI()
        try {
            long documentId = Long.valueOf(documentIdStr)
            try {
                processInstanceId = processAPI.getDocument(documentId).getProcessInstanceId()
            } catch (DocumentNotFoundException dnfe) {
                processInstanceId = processAPI.getArchivedVersionOfProcessDocument(documentId).getProcessInstanceId()
            }
        } catch (ArchivedDocumentNotFoundException e) {
            logger.debug("No document or archived document found with Id " + documentIdStr)
        } catch (NumberFormatException e) {
            logger.debug("documentId is not a number")
        }
        return processInstanceId
    }

    private long getProcessInstanceIdFromContentStorageId(String contentStorageIdStr, APIAccessor apiAccessor, Logger logger) {
        def processInstanceId = -1l
        def processAPI = apiAccessor.getProcessAPI()
        try {
            long contentStorageId = Long.valueOf(contentStorageIdStr)
            SearchOptionsBuilder builder = new SearchOptionsBuilder(0, 1)
            builder.filter(DocumentsSearchDescriptor.CONTENT_STORAGE_ID, contentStorageId)
            def documentSearchResult = processAPI.searchDocuments(builder.done())
            if (documentSearchResult.getCount() > 0) {
                processInstanceId = documentSearchResult.getResult().get(0).getProcessInstanceId()
            } else {
                def archivedDocumentSearchResult = processAPI.searchArchivedDocuments(builder.done())
                if (archivedDocumentSearchResult.getCount() > 0) {
                    processInstanceId = archivedDocumentSearchResult.getResult().get(0).getProcessInstanceId()
                }
            }
            if (processInstanceId == -1l) {
                logger.debug("No document or archived document found for contentStorageId " + contentStorageIdStr)
            }
        }
        catch (NumberFormatException e) {
            logger.debug("contentStorageId is not a number")
        }
        return processInstanceId
    }

    private boolean checkInvolvement(long processInstanceId, APIAccessor apiAccessor, long currentUserId, Logger logger) {
        def processAPI = apiAccessor.getProcessAPI()
        return isInvolved(processAPI, currentUserId, processInstanceId, logger) ||
                isSupervisor(processAPI, currentUserId, processInstanceId, logger)
    }

    private boolean isInvolved(ProcessAPI processAPI, long currentUserId, long processInstanceId, Logger logger) {
        try {
            return processAPI.isInvolvedInProcessInstance(currentUserId, processInstanceId) ||
                    processAPI.isManagerOfUserInvolvedInProcessInstance(currentUserId, processInstanceId) ||
                    hasPendingTaskInCurrentSubprocess(processAPI, currentUserId, processInstanceId, logger)
        } catch (BonitaException e) {
            logger.debug("Error checking if user is involved in process instance.", e)
            return false
        }
    }

    private boolean isSupervisor(ProcessAPI processAPI, long currentUserId, long processInstanceId, Logger logger) {
        def processDefinitionId
        try {
            processDefinitionId = processAPI.getProcessInstance(processInstanceId).getProcessDefinitionId()
        } catch (NotFoundException e) {
            try {
                processDefinitionId = processAPI.getFinalArchivedProcessInstance(processInstanceId).getProcessDefinitionId()
            } catch (NotFoundException e1) {
                logger.debug("Process instance of document not found.")
                return false
            }
        }
        return processAPI.isUserProcessSupervisor(processDefinitionId, currentUserId)
    }

    private boolean hasPendingTaskInCurrentSubprocess(ProcessAPI processAPI, long currentUserId, long processInstanceIdAsSubprocess, Logger logger) {
        try {
            SearchOptionsBuilder builder = new SearchOptionsBuilder(0, 0)
            builder.filter(HumanTaskInstanceSearchDescriptor.PARENT_PROCESS_INSTANCE_ID, processInstanceIdAsSubprocess)
            def taskSearchResult = processAPI.searchMyAvailableHumanTasks(currentUserId, builder.done())
            return taskSearchResult.getCount() > 0
        } catch (BonitaException e) {
            logger.debug("Error checking if user is involved in process instance.", e)
            return false
        }
    }
}
