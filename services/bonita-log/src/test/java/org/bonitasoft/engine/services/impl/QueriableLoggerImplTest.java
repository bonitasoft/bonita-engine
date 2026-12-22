/**
 * Copyright (C) 2019 Bonitasoft S.A.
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
package org.bonitasoft.engine.services.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.Arrays;
import java.util.List;

import javax.transaction.Status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.bonitasoft.engine.commons.exceptions.SBonitaRuntimeException;
import org.bonitasoft.engine.persistence.OrderByType;
import org.bonitasoft.engine.persistence.QueryOptions;
import org.bonitasoft.engine.persistence.SelectByIdDescriptor;
import org.bonitasoft.engine.persistence.SelectListDescriptor;
import org.bonitasoft.engine.persistence.SelectOneDescriptor;
import org.bonitasoft.engine.platform.PlatformService;
import org.bonitasoft.engine.platform.model.SPlatformProperties;
import org.bonitasoft.engine.queriablelogger.model.SQueriableLog;
import org.bonitasoft.engine.queriablelogger.model.SQueriableLogSeverity;
import org.bonitasoft.engine.services.PersistenceService;
import org.bonitasoft.engine.services.QueriableLogSessionProvider;
import org.bonitasoft.engine.services.QueriableLoggerStrategy;
import org.bonitasoft.engine.transaction.STransactionNotFoundException;
import org.bonitasoft.engine.transaction.TransactionService;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.slf4j.LoggerFactory;

@RunWith(MockitoJUnitRunner.class)
public class QueriableLoggerImplTest {

    private static final String FIRST_ACTION = "first_action";

    private static final String SECOND_ACTION = "sencond_action";

    @Mock
    private PersistenceService persistenceService;
    @Mock
    private TransactionService transactionService;
    @Mock
    private QueriableLoggerStrategy loggerStrategy;
    @Mock
    private QueriableLogSessionProvider sessionProvider;

    private SQueriableLog log1 = SQueriableLog.builder().build();
    private SQueriableLog log2 = SQueriableLog.builder().build();
    @Mock
    private PlatformService platformService;
    @Captor
    private ArgumentCaptor<SelectOneDescriptor<?>> selectOneCaptor;
    @Captor
    private ArgumentCaptor<SelectByIdDescriptor<?>> selectByIdCaptor;
    @Captor
    private ArgumentCaptor<SelectListDescriptor<?>> selectListCaptor;
    @Captor
    private ArgumentCaptor<BatchLogSynchronization> synchroCaptor;
    @InjectMocks
    private QueriableLoggerImpl logService;

    @Before
    public void setUp() {
        SPlatformProperties platformProperties = mock(SPlatformProperties.class);
        log1.setActionType(FIRST_ACTION);
        log1.setSeverity(SQueriableLogSeverity.INTERNAL);
        log1.setRawMessage("msg");

        log2.setActionType(SECOND_ACTION);
        log2.setSeverity(SQueriableLogSeverity.INTERNAL);
        log2.setRawMessage("new action msg");

        doReturn(platformProperties).when(platformService).getSPlatformProperties();
        doReturn("6.3").when(platformProperties).getPlatformVersion();

    }

    @Test
    public void isLoggable_should_return_true_if_strategy_is_loggable() {
        // given
        doReturn(true).when(loggerStrategy).isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);

        // when
        boolean loggable = logService.isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);

        // then
        assertThat(loggable).isTrue();
    }

    @Test
    public void isLoggable_should_return_false_if_strategy_is_not_loggable() {
        // given
        doReturn(false).when(loggerStrategy).isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);

        // when
        boolean loggable = logService.isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);

        // then
        assertThat(loggable).isFalse();
    }

    @Test
    public void calling_log_must_insert_log_if_isLogable() throws Exception {
        // given
        doReturn(true).when(loggerStrategy).isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);
        doReturn("walter.bates").when(sessionProvider).getUserId();
        doReturn("node1").when(sessionProvider).getClusterNode();

        // when
        logService.log("CallerClass", "callerMethod", log1);

        // then
        verify(transactionService).registerBonitaSynchronization(synchroCaptor.capture());
        BatchLogSynchronization value = synchroCaptor.getValue();
        assertThat(value.getLogs()).hasSize(1);
        SQueriableLog insertedLog = value.getLogs().get(0);
        assertThat(insertedLog.getActionType()).isEqualTo(FIRST_ACTION);
        assertThat(insertedLog.getClusterNode()).isEqualTo("node1");
        assertThat(insertedLog.getCallerClassName()).isEqualTo("CallerClass");
        assertThat(insertedLog.getCallerMethodName()).isEqualTo("callerMethod");
        assertThat(insertedLog.getProductVersion()).isEqualTo("6.3");
        assertThat(insertedLog.getUserId()).isEqualTo("walter.bates");
    }

    @Test
    public void calling_log_must_not_insert_log_if_is_not_logable() throws Exception {
        // given
        doReturn(false).when(loggerStrategy).isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);

        // when
        logService.log("CallerClass", "callerMethod", log1);

        // then
        verify(persistenceService, never()).insert(log1);
    }

    @Test
    public void calling_log_must_insert_all_logable_logs() throws Exception {
        // given
        doReturn(true).when(loggerStrategy).isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);
        doReturn(true).when(loggerStrategy).isLoggable(SECOND_ACTION, SQueriableLogSeverity.INTERNAL);

        // when
        logService.log("CallerClass", "callerMethod", log1, log2);

        // then
        verify(transactionService).registerBonitaSynchronization(synchroCaptor.capture());
        BatchLogSynchronization value = synchroCaptor.getValue();
        assertThat(value.getLogs()).extracting("actionType").containsExactly(FIRST_ACTION, SECOND_ACTION);
    }

    @Test
    public void log_should_register_a_new_synchronization_when_the_one_of_the_thread_was_completed_by_another_thread()
            throws Exception {
        // given
        doReturn(true).when(loggerStrategy).isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);
        doReturn(true).when(loggerStrategy).isLoggable(SECOND_ACTION, SQueriableLogSeverity.INTERNAL);
        logService.log("CallerClass", "callerMethod", log1);
        verify(transactionService).registerBonitaSynchronization(synchroCaptor.capture());
        BatchLogSynchronization timedOutSynchronization = synchroCaptor.getValue();
        Thread reaper = new Thread(() -> timedOutSynchronization.afterCompletion(Status.STATUS_ROLLEDBACK));
        reaper.start();
        reaper.join();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        Logger logger = (Logger) LoggerFactory.getLogger(QueriableLoggerImpl.class);
        logger.addAppender(appender);

        try {
            // when
            logService.log("CallerClass", "callerMethod", log2);
        } finally {
            logger.detachAppender(appender);
        }

        // then
        verify(transactionService, times(2)).registerBonitaSynchronization(synchroCaptor.capture());
        BatchLogSynchronization newSynchronization = synchroCaptor.getValue();
        assertThat(newSynchronization).isNotSameAs(timedOutSynchronization);
        assertThat(newSynchronization.getLogs()).extracting("actionType").containsExactly(SECOND_ACTION);
        assertThat(timedOutSynchronization.getLogs()).isEmpty();
        assertThat(appender.list).extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
                .containsExactly(tuple(Level.WARN,
                        "The queriable log synchronization of this thread was completed by another thread, "
                                + "typically after a JTA transaction timeout: a new one is registered."));
    }

    @Test
    public void log_should_register_a_new_synchronization_when_the_registration_of_the_previous_one_failed()
            throws Exception {
        // given
        doReturn(true).when(loggerStrategy).isLoggable(SECOND_ACTION, SQueriableLogSeverity.INTERNAL);
        doThrow(new STransactionNotFoundException("transaction rolled back by the reaper")).doNothing()
                .when(transactionService).registerBonitaSynchronization(any());
        assertThatThrownBy(() -> logService.log("CallerClass", "callerMethod", log1))
                .isInstanceOf(SBonitaRuntimeException.class);

        // when
        logService.log("CallerClass", "callerMethod", log2);

        // then
        verify(transactionService, times(2)).registerBonitaSynchronization(synchroCaptor.capture());
        assertThat(synchroCaptor.getValue().getLogs()).extracting("actionType").containsExactly(SECOND_ACTION);
    }

    @Test
    public void log_should_not_warn_when_the_synchronization_replacing_a_completed_one_cannot_be_registered()
            throws Exception {
        // given
        doReturn(true).when(loggerStrategy).isLoggable(FIRST_ACTION, SQueriableLogSeverity.INTERNAL);
        logService.log("CallerClass", "callerMethod", log1);
        verify(transactionService).registerBonitaSynchronization(synchroCaptor.capture());
        BatchLogSynchronization timedOutSynchronization = synchroCaptor.getValue();
        Thread reaper = new Thread(() -> timedOutSynchronization.afterCompletion(Status.STATUS_ROLLEDBACK));
        reaper.start();
        reaper.join();
        doThrow(new STransactionNotFoundException("transaction rolled back by the reaper"))
                .when(transactionService).registerBonitaSynchronization(any());
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        Logger logger = (Logger) LoggerFactory.getLogger(QueriableLoggerImpl.class);
        logger.addAppender(appender);

        try {
            // when-then
            assertThatThrownBy(() -> logService.log("CallerClass", "callerMethod", log2))
                    .isInstanceOf(SBonitaRuntimeException.class);
        } finally {
            logger.detachAppender(appender);
        }

        // then
        assertThat(appender.list).isEmpty();
    }

    @Test
    public void getNumberOfLogs_should_return_number_of_logs_from_persistence_service() throws Exception {
        // given
        doReturn(15L).when(persistenceService).selectOne(selectOneCaptor.capture());

        // when
        long numberOfLogs = logService.getNumberOfLogs();

        // then
        assertThat(numberOfLogs).isEqualTo(15);
        assertThat(selectOneCaptor.getValue().getQueryName()).isEqualTo("getNumberOfLogs");
    }

    @Test
    public void getLogs_should_return_logs_from_persitence_service() throws Exception {
        // given
        List<SQueriableLog> persistenceLogs = Arrays.asList(log1, log2);
        doReturn(persistenceLogs).when(persistenceService).selectList(selectListCaptor.capture());

        // when
        List<SQueriableLog> logs = logService.getLogs(5, 10, "id", OrderByType.ASC);

        // then
        assertThat(logs).isEqualTo(persistenceLogs);
        SelectListDescriptor<?> selectListDescriptor = selectListCaptor.getValue();
        assertThat(selectListDescriptor.getPageSize()).isEqualTo(10);
        assertThat(selectListDescriptor.getStartIndex()).isEqualTo(5);
    }

    @Test
    public void getNumberOfEntities_should_return_number_of_entities_from_persistence_service() throws Exception {
        // given
        QueryOptions queryOptions = new QueryOptions(0, 10);
        doReturn(20L).when(persistenceService).getNumberOfEntities(SQueriableLog.class, queryOptions, null);

        // when
        long numberOfLogs = logService.getNumberOfLogs(queryOptions);

        // then
        assertThat(numberOfLogs).isEqualTo(20L);
    }

    @Test
    public void searchLogs_should_return_logs_from_persistence_service() throws Exception {
        // given
        QueryOptions queryOptions = new QueryOptions(0, 10);
        List<SQueriableLog> persistenceLogs = Arrays.asList(log1, log2);
        doReturn(persistenceLogs).when(persistenceService).searchEntity(SQueriableLog.class, queryOptions, null);

        // when
        List<SQueriableLog> logs = logService.searchLogs(queryOptions);

        // then
        assertThat(logs).isEqualTo(persistenceLogs);
    }

    @Test
    public void getLog_should_return_log_from_persistence_service() throws Exception {
        // given
        doReturn(log1).when(persistenceService).selectById(any());

        // when
        SQueriableLog log = logService.getLog(100L);

        // then
        assertThat(log).isEqualTo(log1);
    }

}
