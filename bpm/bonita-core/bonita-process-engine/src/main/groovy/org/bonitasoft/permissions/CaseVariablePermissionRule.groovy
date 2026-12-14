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
import org.bonitasoft.engine.bpm.process.ProcessInstanceNotFoundException
import org.bonitasoft.engine.exception.NotFoundException
import org.bonitasoft.engine.session.APISession

/**
 *
 * Let users get and update a variable of a case only if they supervise the process.
 * The case can be running or finished. The request is refused when the case is not found,
 * and a search is refused unless it is filtered on exactly one case.
 *
 * <ul>
 *     <li>bpm/caseVariable</li>
 *     <li>bpm/archivedCaseVariable</li>
 * </ul>
 *
 *
 *
 * @author Baptiste Mesta
 */
class CaseVariablePermissionRule implements PermissionRule {


    @Override
    public boolean isAllowed(APISession apiSession, APICallContext apiCallContext, APIAccessor apiAccessor, Logger logger) {
        def caseId = getCaseId(apiCallContext)
        if (caseId == null) {
            logger.debug("No valid case id in the request: is not allowed")
            return false
        }
        def processAPI = apiAccessor.getProcessAPI()
        try {
            return processAPI.isUserProcessSupervisor(getProcessDefinitionId(processAPI, caseId), apiSession.getUserId())
        } catch (NotFoundException e) {
            logger.debug("case not found: is not allowed")
            return false
        }
    }

    private Long getCaseId(APICallContext apiCallContext) {
        String caseId = null
        def resourceId = apiCallContext.getResourceId()
        if ((apiCallContext.isPUT() || apiCallContext.isGET()) && resourceId != null) {
            // Resource format: <processInstanceId>/<caseVariableName>
            caseId = resourceId.tokenize("/")[0]
        } else if (apiCallContext.isGET()) {
            caseId = getCaseIdFilter(apiCallContext.getQueryString())
        }
        try {
            return caseId != null ? Long.valueOf(caseId) : null
        } catch (NumberFormatException e) {
            return null
        }
    }

    /**
     * Reads the filters as the resource does, with decoded names and values, so that the case checked here is
     * the case served. Returns null unless the search names exactly one case.
     * The filters of the context are not used: it keeps a single value for each filter, so it cannot tell that
     * a search names several cases.
     */
    private String getCaseIdFilter(String queryString) {
        def caseIds = []
        try {
            (queryString ?: "").split("&").each { parameter ->
                def nameAndValue = parameter.split("=", 2)
                if (nameAndValue.length == 2 && decode(nameAndValue[0]) == "f") {
                    def filter = decode(nameAndValue[1]).split("=", 2)
                    if (filter[0] == "case_id") {
                        caseIds.add(filter.length == 2 ? filter[1] : null)
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            return null
        }
        return caseIds.size() == 1 ? caseIds[0] : null
    }

    private String decode(String queryStringPart) {
        return URLDecoder.decode(queryStringPart, "UTF-8")
    }

    private long getProcessDefinitionId(ProcessAPI processAPI, long caseId) throws NotFoundException {
        try {
            return processAPI.getProcessInstance(caseId).getProcessDefinitionId()
        } catch (ProcessInstanceNotFoundException e) {
            return processAPI.getFinalArchivedProcessInstance(caseId).getProcessDefinitionId()
        }
    }
}
