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
package org.bonitasoft.engine.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;

import org.bonitasoft.engine.bpm.data.ArchivedDataInstance;
import org.bonitasoft.engine.bpm.flownode.ActivityInstance;
import org.bonitasoft.engine.bpm.flownode.TimerType;
import org.bonitasoft.engine.bpm.process.ArchivedProcessInstance;
import org.bonitasoft.engine.bpm.process.ProcessDefinition;
import org.bonitasoft.engine.bpm.process.ProcessInstance;
import org.bonitasoft.engine.bpm.process.impl.ProcessDefinitionBuilder;
import org.bonitasoft.engine.expression.ExpressionBuilder;
import org.junit.Test;

/**
 * A process instance started by a timer (a Quartz job, in Quartz's own transaction) writes the same archives while it
 * starts as one started through the API (BPA-1146).
 */
public class TimerStartArchiveIT extends AbstractEventIT {

    @Test
    public void timer_start_event_should_archive_the_started_process_instance_and_its_initial_data()
            throws Exception {
        //given
        ProcessDefinitionBuilder builder = new ProcessDefinitionBuilder()
                .createNewInstance("ProcessStartedByTimer", "1.0");
        builder.addActor(ACTOR_NAME);
        builder.addShortTextData("myData", new ExpressionBuilder().createConstantStringExpression("initial"));
        builder.addStartEvent("timerStart").addTimerEventTriggerDefinition(TimerType.DURATION,
                new ExpressionBuilder().createConstantLongExpression(1000));
        builder.addUserTask("step1", ACTOR_NAME);
        builder.addTransition("timerStart", "step1");
        ProcessDefinition definition = deployAndEnableProcessWithActor(builder.done(), ACTOR_NAME, user);

        //when
        long processInstanceId = waitForUserTaskAndGetIt("step1").getRootContainerId();

        //then
        assertThat(getProcessAPI().getArchivedProcessInstances(processInstanceId, 0, 100))
                .extracting(ArchivedProcessInstance::getState).contains("initializing");
        assertThat(getProcessAPI().getArchivedProcessDataInstances(processInstanceId, 0, 100))
                .extracting(ArchivedDataInstance::getName, ArchivedDataInstance::getValue)
                .contains(tuple("myData", "initial"));

        disableAndDeleteProcess(definition);
    }

    @Test
    public void timer_event_sub_process_should_archive_the_sub_process_instance_and_its_initial_data()
            throws Exception {
        //given
        ProcessDefinition definition = deployAndEnableProcessWithTimerEventSubProcessAndData(1000);
        ProcessInstance processInstance = getProcessAPI().startProcess(definition.getId());

        //when
        ActivityInstance subStep = waitForUserTaskAndGetIt(processInstance, "subStep");
        long subProcessInstanceId = subStep.getParentProcessInstanceId();

        //then
        assertThat(getProcessAPI().getArchivedProcessInstances(subProcessInstanceId, 0, 100))
                .extracting(ArchivedProcessInstance::getState).contains("initializing");
        List<ArchivedDataInstance> archivedData = getProcessAPI()
                .getArchivedProcessDataInstances(subProcessInstanceId, 0, 100);
        assertThat(archivedData).extracting(ArchivedDataInstance::getName).contains("content", "value");

        assignAndExecuteStep(subStep, user);
        waitForProcessToFinish(subProcessInstanceId);
        disableAndDeleteProcess(definition);
    }
}
