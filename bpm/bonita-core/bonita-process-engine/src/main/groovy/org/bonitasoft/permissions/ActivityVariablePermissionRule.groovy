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

import org.bonitasoft.engine.api.APIAccessor
import org.bonitasoft.engine.api.Logger
import org.bonitasoft.engine.api.permission.APICallContext
import org.bonitasoft.engine.bpm.flownode.FlowNodeInstanceNotFoundException
import org.bonitasoft.engine.exception.NotFoundException
import org.bonitasoft.engine.session.APISession

/**
 *
 * Let users get the variables of an activity only if they can access the activity itself:
 * the task is assigned or pending to them, they executed it, or they supervise the process.
 * The activity can be running or finished. The request is refused when the activity is not found.
 * The variables of a case can be read from its activities, so the users of a task can read them here,
 * whereas bpm/caseVariable is for the process supervisors only.
 *
 * <ul>
 *     <li>bpm/activityVariable</li>
 *     <li>bpm/archivedActivityVariable</li>
 * </ul>
 */
class ActivityVariablePermissionRule extends TaskPermissionRule {

    @Override
    public boolean isAllowed(APISession apiSession, APICallContext apiCallContext, APIAccessor apiAccessor, Logger logger) {
        if (!apiCallContext.isGET()) {
            return false
        }
        def activityId = getActivityId(apiCallContext)
        if (activityId == null) {
            logger.debug("No valid activity id in the request: is not allowed")
            return false
        }
        long currentUserId = apiSession.getUserId()
        def userName = apiSession.getUserName()
        def processAPI = apiAccessor.getProcessAPI()
        try {
            try {
                return isTaskAccessible(processAPI, String.valueOf(activityId), currentUserId, userName, null, logger)
            } catch (FlowNodeInstanceNotFoundException e) {
                // Both resources take the id of the activity, not the id of one of its archives
                def lastArchive = processAPI.getArchivedActivityInstance(activityId)
                return isArchivedFlowNodeAccessible(processAPI, lastArchive.getId(), currentUserId, userName, logger)
            }
        } catch (NotFoundException e) {
            // Refused, where most rules allow and leave the answer to the resource: bpm/archivedActivityVariable
            // also answers for the finished gateways, which are not found here, with the variables of their case
            logger.debug("activity not found: is not allowed")
            return false
        }
    }

    private Long getActivityId(APICallContext apiCallContext) {
        // Resource format: <activityInstanceId>/<variableName>
        def resourceId = apiCallContext.getResourceId()
        String activityId = resourceId != null ? resourceId.tokenize("/")[0] : null
        try {
            return activityId != null ? Long.valueOf(activityId) : null
        } catch (NumberFormatException e) {
            return null
        }
    }
}
