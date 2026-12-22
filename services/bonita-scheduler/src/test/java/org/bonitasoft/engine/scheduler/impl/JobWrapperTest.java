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
package org.bonitasoft.engine.scheduler.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.concurrent.Callable;

import javax.transaction.Status;
import javax.transaction.Transaction;
import javax.transaction.TransactionManager;

import org.bonitasoft.engine.commons.exceptions.SRetryableException;
import org.bonitasoft.engine.events.EventService;
import org.bonitasoft.engine.scheduler.JobIdentifier;
import org.bonitasoft.engine.scheduler.JobService;
import org.bonitasoft.engine.scheduler.StatelessJob;
import org.bonitasoft.engine.scheduler.exception.SJobExecutionException;
import org.bonitasoft.engine.services.PersistenceService;
import org.bonitasoft.engine.services.SPersistenceException;
import org.bonitasoft.engine.sessionaccessor.SessionAccessor;
import org.bonitasoft.engine.transaction.BonitaTransactionSynchronization;
import org.bonitasoft.engine.transaction.JTATransactionServiceImpl;
import org.bonitasoft.engine.transaction.STransactionCommitException;
import org.bonitasoft.engine.transaction.STransactionCreationException;
import org.bonitasoft.engine.transaction.TransactionService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

/**
 * @author Baptiste Mesta
 */
@RunWith(MockitoJUnitRunner.class)
public class JobWrapperTest {

    private JobWrapper jobWrapper;
    @Mock
    private EventService eventService;
    @Mock
    private SessionAccessor sessionAccessor;
    @Mock
    private TransactionService transactionService;
    @Mock
    private PersistenceService persistenceService;
    @Mock
    private JobService jobService;
    @Mock
    private StatelessJob job;

    @Before
    public void before() {
        jobWrapper = new JobWrapper(new JobIdentifier(145, 2, "MyJob"), job, 2, eventService, sessionAccessor,
                transactionService, persistenceService, jobService);
    }

    @Test
    public void should_executeJob_execute_the_job() throws Exception {
        //when
        jobWrapper.execute();
        //then
        verify(job).execute();

    }

    @Test
    public void should_executeJob_call_flush_on_persistence() throws Exception {
        //when
        jobWrapper.execute();
        //then
        verify(persistenceService).flushStatements();
    }

    @Test
    public void should_execute_call_rollback_on_error() throws Exception {
        //given
        doThrow(new RuntimeException()).when(job).execute();
        //when
        try {

            jobWrapper.execute();
            fail("should have thrown exception");
        } catch (SJobExecutionException e) {
            assertThat(e.getCause()).isInstanceOf(RuntimeException.class);
        }
        //then
        verify(transactionService).setRollbackOnly();

    }

    @Test
    public void execute_should_run_the_job_in_a_bonita_transaction_scope_then_flush() throws Exception {
        //when
        jobWrapper.execute();
        //then
        InOrder inOrder = inOrder(transactionService, job, persistenceService);
        inOrder.verify(transactionService).begin();
        inOrder.verify(job).execute();
        inOrder.verify(transactionService).complete();
        inOrder.verify(persistenceService).flushStatements();
        verify(transactionService, never()).setRollbackOnly();
    }

    @Test
    public void execute_should_mark_rollback_only_before_completing_the_scope_when_the_job_fails() throws Exception {
        //given
        RuntimeException failure = new RuntimeException("job failure");
        doThrow(failure).when(job).execute();
        //when
        Throwable thrown = catchThrowable(() -> jobWrapper.execute());
        //then
        assertThat(thrown).isInstanceOf(SJobExecutionException.class).hasCause(failure);
        InOrder inOrder = inOrder(transactionService);
        inOrder.verify(transactionService).begin();
        inOrder.verify(transactionService).setRollbackOnly();
        inOrder.verify(transactionService).complete();
        verify(persistenceService, never()).flushStatements();
    }

    @Test
    public void execute_should_handle_a_failure_to_complete_the_scope_as_a_job_failure() throws Exception {
        //given
        STransactionCommitException failure = new STransactionCommitException("archive insert failed");
        doThrow(failure).when(transactionService).complete();
        //when
        Throwable thrown = catchThrowable(() -> jobWrapper.execute());
        //then
        assertThat(thrown).isInstanceOf(SJobExecutionException.class).hasCause(failure);
        verify(transactionService).setRollbackOnly();
        verify(transactionService).registerBonitaSynchronization(any(BonitaTransactionSynchronization.class));
        verify(transactionService, times(1)).complete();
        verify(persistenceService, never()).flushStatements();
    }

    @Test
    public void execute_should_complete_the_scope_and_rethrow_when_the_job_is_to_be_retried() throws Exception {
        //given
        SRetryableException retry = new SRetryableException("tenant not started");
        doThrow(retry).when(job).execute();
        //when
        Throwable thrown = catchThrowable(() -> jobWrapper.execute());
        //then
        assertThat(thrown).isSameAs(retry);
        verify(transactionService).complete();
        verify(transactionService, never()).setRollbackOnly();
    }

    @Test
    public void execute_should_not_complete_a_scope_that_could_not_begin() throws Exception {
        //given
        doThrow(new STransactionCreationException("nested")).when(transactionService).begin();
        //when
        Throwable thrown = catchThrowable(() -> jobWrapper.execute());
        //then
        assertThat(thrown).isInstanceOf(SJobExecutionException.class);
        verify(job, never()).execute();
        verify(transactionService, never()).complete();
    }

    @Test
    public void execute_should_keep_the_job_failure_when_completing_the_scope_also_fails() throws Exception {
        //given
        RuntimeException failure = new RuntimeException("job failure");
        doThrow(failure).when(job).execute();
        STransactionCommitException completeFailure = new STransactionCommitException("complete failed");
        doThrow(completeFailure).when(transactionService).complete();
        //when
        Throwable thrown = catchThrowable(() -> jobWrapper.execute());
        //then
        assertThat(thrown).isInstanceOf(SJobExecutionException.class).hasCause(failure);
        assertThat(failure.getSuppressed()).containsExactly(completeFailure);
    }

    @Test
    public void execute_should_register_the_failure_recording_before_running_the_job() throws Exception {
        //when
        jobWrapper.execute();
        //then
        InOrder inOrder = inOrder(transactionService, job);
        inOrder.verify(transactionService).registerBonitaSynchronization(any(BonitaTransactionSynchronization.class));
        inOrder.verify(transactionService).begin();
        inOrder.verify(job).execute();
    }

    @Test
    public void execute_should_handle_the_failure_once_when_completing_the_scope_also_fails() throws Exception {
        //given
        doThrow(new RuntimeException("job failure")).when(job).execute();
        doThrow(new STransactionCommitException("complete failed")).when(transactionService).complete();
        //when
        catchThrowable(() -> jobWrapper.execute());
        //then
        verify(transactionService, times(1)).setRollbackOnly();
    }

    @Test
    public void execute_should_fail_the_job_when_the_scope_of_a_job_to_retry_cannot_complete() throws Exception {
        //given
        SRetryableException retry = new SRetryableException("to retry");
        doThrow(retry).when(job).execute();
        STransactionCommitException completionFailure = new STransactionCommitException("archive insert failed");
        doThrow(completionFailure).when(transactionService).complete();
        //when
        Throwable thrown = catchThrowable(() -> jobWrapper.execute());
        //then
        assertThat(thrown).isInstanceOf(SJobExecutionException.class).hasCause(completionFailure);
        assertThat(completionFailure.getSuppressed()).containsExactly(retry);
        verify(transactionService).setRollbackOnly();
    }

    @Test
    public void execute_should_handle_an_error_of_the_job_as_its_failure_and_complete_the_scope() throws Exception {
        //given
        AssertionError error = new AssertionError("job error");
        doThrow(error).when(job).execute();
        //when
        Throwable thrown = catchThrowable(() -> jobWrapper.execute());
        //then
        assertThat(thrown).isInstanceOf(SJobExecutionException.class).hasCause(error);
        InOrder inOrder = inOrder(transactionService);
        inOrder.verify(transactionService).setRollbackOnly();
        inOrder.verify(transactionService).complete();
        verify(transactionService, times(1)).setRollbackOnly();
        verify(transactionService, times(1)).complete();
    }

    @Test
    public void execute_should_handle_a_failure_of_the_final_flush_as_the_job_failure() throws Exception {
        //given
        SPersistenceException flushFailure = new SPersistenceException("flush failed");
        doThrow(flushFailure).when(persistenceService).flushStatements();
        //when
        Throwable thrown = catchThrowable(() -> jobWrapper.execute());
        //then
        assertThat(thrown).isInstanceOf(SJobExecutionException.class).hasCause(flushFailure);
        verify(transactionService, times(1)).complete();
        verify(transactionService, times(1)).setRollbackOnly();
    }

    // With Bonita's transaction service over a real transaction manager, Quartz's transaction being open

    @Test
    public void execute_should_record_a_failed_job_when_an_archive_callable_fails_at_the_end_of_the_job()
            throws Exception {
        //given
        TransactionManager txManager = com.arjuna.ats.jta.TransactionManager.transactionManager();
        JTATransactionServiceImpl realTransactionService = new JTATransactionServiceImpl(txManager);
        JobWrapper wrapper = wrapperOn(realTransactionService);
        doAnswer(invocation -> {
            realTransactionService.registerBeforeCommitCallable(() -> {
                throw new SPersistenceException("archive insert failed");
            });
            return null;
        }).when(job).execute();
        txManager.begin();
        try {
            //when
            Throwable thrown = catchThrowable(wrapper::execute);
            //then
            assertThat(thrown).isInstanceOf(SJobExecutionException.class)
                    .hasCauseInstanceOf(STransactionCommitException.class);
            assertThat(txManager.getStatus()).isEqualTo(Status.STATUS_MARKED_ROLLBACK);
        } finally {
            // what Quartz does with a transaction marked rollback-only
            txManager.rollback();
        }
        verify(jobService, times(1)).logJobError(any(STransactionCommitException.class), eq(145L));
        // the Quartz thread can open a Bonita scope again
        realTransactionService.executeInTransaction(() -> null);
    }

    @Test
    public void execute_should_record_a_failed_job_once_when_the_job_fails() throws Exception {
        //given
        TransactionManager txManager = com.arjuna.ats.jta.TransactionManager.transactionManager();
        JTATransactionServiceImpl realTransactionService = new JTATransactionServiceImpl(txManager);
        JobWrapper wrapper = wrapperOn(realTransactionService);
        RuntimeException failure = new RuntimeException("job failure");
        doAnswer(invocation -> {
            realTransactionService.registerBeforeCommitCallable(() -> {
                throw new SPersistenceException("must not be executed: the transaction is rolled back");
            });
            throw failure;
        }).when(job).execute();
        txManager.begin();
        try {
            //when
            Throwable thrown = catchThrowable(wrapper::execute);
            //then
            assertThat(thrown).isInstanceOf(SJobExecutionException.class).hasCause(failure);
            assertThat(failure.getSuppressed()).isEmpty();
            assertThat(txManager.getStatus()).isEqualTo(Status.STATUS_MARKED_ROLLBACK);
        } finally {
            txManager.rollback();
        }
        verify(jobService, times(1)).logJobError(failure, 145L);
    }

    @Test
    public void execute_should_run_the_archive_callables_in_quartz_transaction_and_record_no_failure()
            throws Exception {
        //given
        TransactionManager txManager = com.arjuna.ats.jta.TransactionManager.transactionManager();
        JTATransactionServiceImpl realTransactionService = new JTATransactionServiceImpl(txManager);
        JobWrapper wrapper = wrapperOn(realTransactionService);
        Callable<Void> archiveCallable = mock(Callable.class);
        doAnswer(invocation -> {
            realTransactionService.registerBeforeCommitCallable(archiveCallable);
            return null;
        }).when(job).execute();
        txManager.begin();
        //when
        wrapper.execute();
        //then
        verify(archiveCallable).call();
        assertThat(txManager.getStatus()).isEqualTo(Status.STATUS_ACTIVE);
        txManager.commit();
        verify(jobService, never()).logJobError(any(), any());
    }

    @Test
    public void execute_should_close_the_bonita_scope_and_record_the_job_failure_when_marking_rollback_only_fails()
            throws Exception {
        //given a transaction service on Quartz's transaction, which cannot be marked rollback-only
        TransactionManager txManager = mock(TransactionManager.class);
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        doReturn(mock(Transaction.class)).when(txManager).getTransaction();
        doThrow(new IllegalArgumentException("transaction manager internal error")).when(txManager)
                .setRollbackOnly();
        JTATransactionServiceImpl realTransactionService = new JTATransactionServiceImpl(txManager);
        JobWrapper wrapper = wrapperOn(realTransactionService);
        RuntimeException failure = new RuntimeException("job failure");
        doThrow(failure).when(job).execute();
        //when
        Throwable thrown = catchThrowable(wrapper::execute);
        //then
        assertThat(thrown).isInstanceOf(SJobExecutionException.class).hasCause(failure);
        // the Quartz thread can open a Bonita scope again
        realTransactionService.begin();
        realTransactionService.complete();
    }

    private JobWrapper wrapperOn(TransactionService transactionService) {
        return new JobWrapper(new JobIdentifier(145, 2, "MyJob"), job, 2, eventService, sessionAccessor,
                transactionService, persistenceService, jobService);
    }

    @After
    public void rollbackTheTransactionLeftOnTheThread() throws Exception {
        TransactionManager txManager = com.arjuna.ats.jta.TransactionManager.transactionManager();
        if (txManager.getStatus() != Status.STATUS_NO_TRANSACTION) {
            txManager.rollback();
        }
    }

}
