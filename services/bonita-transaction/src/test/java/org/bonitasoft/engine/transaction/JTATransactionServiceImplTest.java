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
package org.bonitasoft.engine.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.Callable;

import javax.transaction.Status;
import javax.transaction.Synchronization;
import javax.transaction.SystemException;
import javax.transaction.Transaction;
import javax.transaction.TransactionManager;
import javax.transaction.xa.XAResource;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.slf4j.LoggerFactory;

@RunWith(MockitoJUnitRunner.class)
public class JTATransactionServiceImplTest {

    @Mock
    TransactionManager txManager;
    @Mock
    Transaction transaction;
    @Mock
    XAResourceRetriever xaResourceRetriever;
    @InjectMocks
    private JTATransactionServiceImpl txService;
    @Mock
    private Callable<Object> txContent;
    @Mock
    private Callable<Void> beforeCommitCallable;

    @Before
    public void before() throws Exception {
        doReturn(transaction).when(txManager).getTransaction();
    }

    @Test
    public void beginTransaction() throws Exception {
        when(txManager.getStatus()).thenReturn(Status.STATUS_NO_TRANSACTION).thenReturn(Status.STATUS_ACTIVE);
        when(txManager.getTransaction()).thenReturn(mock(Transaction.class));

        txService.begin();
        verify(txManager, times(1)).begin();
        assertEquals(1, txService.getNumberOfActiveTransactions());
    }

    @Test(expected = STransactionCreationException.class)
    public void should_throw_exception_if_call_is_nested() throws Exception {
        when(txManager.getStatus()).thenReturn(Status.STATUS_ACTIVE);

        JTATransactionServiceImpl txService = new JTATransactionServiceImpl(txManager);

        txService.begin();
        txService.begin();
    }

    @Test
    public void should_fail_if_begin_fails() throws Exception {
        when(txManager.getStatus()).thenReturn(Status.STATUS_NO_TRANSACTION);
        doThrow(new SystemException("Mocked")).when(txManager).begin();

        try {
            txService.begin();
            fail("Thanks to the mock an exception must have been thrown");
        } catch (STransactionCreationException e) {
            verify(txManager, times(1)).begin();
            assertEquals(0, txService.getNumberOfActiveTransactions());
        }
    }

    @Test
    public void should_increment_tx_counter_when_begin() throws Exception {
        doReturn(Status.STATUS_NO_TRANSACTION).when(txManager).getStatus();

        txService.begin();

        assertThat(txService.getNumberOfActiveTransactions()).isEqualTo(1);
    }

    @Test
    public void setRollbackOnly_call_setRollbackOnly_on_txManager() throws Exception {
        txService.setRollbackOnly();
        verify(txManager).setRollbackOnly();
    }

    @Test
    public void should_executeInTransaction_with_fail_on_execute_do_not_make_other_tx_to_fail() throws Exception {
        when(txManager.getStatus()).thenReturn(Status.STATUS_NO_TRANSACTION).thenReturn(Status.STATUS_ACTIVE);
        when(txManager.getTransaction()).thenReturn(mock(Transaction.class));

        JTATransactionServiceImpl txService = spy(new JTATransactionServiceImpl(txManager));
        Callable<?> callable = mock(Callable.class);

        txService.executeInTransaction(callable);

        verify(txManager).begin();
        verify(callable).call();
        verify(txManager).commit();
    }

    /**
     * The method call has to be executed between a transaction.
     *
     * @throws Exception
     */
    @Test
    public void testExecuteInTransactionWithRollback() throws Exception {
        // First to allow to start the transaction, then to force to call rollback
        when(txManager.getStatus()).thenReturn(Status.STATUS_NO_TRANSACTION).thenReturn(Status.STATUS_MARKED_ROLLBACK);
        when(txManager.getTransaction()).thenReturn(mock(Transaction.class));

        Callable<?> callable = mock(Callable.class);
        when(callable.call()).thenThrow(new Exception("Mocked exception"));

        try {
            txService.executeInTransaction(callable);
            fail("An exception should have been thrown.");
        } catch (Exception e) {
        }
        verify(txManager).begin();
        verify(callable).call();
        verify(txManager).setRollbackOnly();
        verify(txManager).rollback();
    }

    @Test
    public void should_not_register_synchronization_to_decrement_numberOfActiveTransaction_when_tx_managed_externally()
            throws Exception {
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();

        txService.begin();

        //we do not register synchro on number of transaction when managed externally because we cannot decrement correctly the counter at the end of the bonita tx
        verify(transaction, never()).registerSynchronization(any(Synchronization.class));
    }

    @Test
    public void should_not_increment_tx_counter_when_managed_externally() throws Exception {
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();

        txService.begin();

        //we do not register synchro on number of transaction when managed externally because we cannot decrement correctly the counter at the end of the bonita tx
        assertThat(txService.getNumberOfActiveTransactions()).isEqualTo(0);
    }

    @Test
    public void should_register_synchronization_to_decrement_numberOfActiveTransaction() throws Exception {
        doReturn(Status.STATUS_NO_TRANSACTION).when(txManager).getStatus();

        txService.begin();

        verify(transaction).registerSynchronization(any(Synchronization.class));
    }

    @Test
    public void should_call_beforeCommitCallable_on_complete() throws Exception {
        doReturn(Status.STATUS_NO_TRANSACTION).doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);

        txService.complete();

        verify(beforeCommitCallable).call();
    }

    @Test
    public void should_not_call_beforeCommitCallable_when_transaction_is_rollbacked() throws Exception {
        doReturn(Status.STATUS_NO_TRANSACTION).doReturn(Status.STATUS_MARKED_ROLLBACK).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);

        txService.complete();

        verify(beforeCommitCallable, never()).call();
    }

    @Test
    public void should_reset_transaction_context_when_error_on_commit() throws Exception {
        doReturn(Status.STATUS_NO_TRANSACTION).doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        doThrow(SystemException.class).when(txManager).commit();

        try {
            txService.begin();
            txService.complete();
            fail();
        } catch (STransactionCommitException ignored) {
        }
        assertThat(txService.getTransactionServiceContext().isInScopeOfBonitaTransaction).isFalse();
    }

    @Test
    public void should_reset_transaction_context_when_error_on_begin() throws Exception {
        doReturn(Status.STATUS_NO_TRANSACTION).doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        doThrow(SystemException.class).when(txManager).begin();

        try {
            txService.begin();
            fail();
        } catch (STransactionCreationException ignored) {
        }
        assertThat(txService.getTransactionServiceContext().isInScopeOfBonitaTransaction).isFalse();
    }

    @Test
    public void should_commit_even_when_exception_on_commit_callable() throws Exception {
        //given
        doReturn(Status.STATUS_NO_TRANSACTION).doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);
        doThrow(Exception.class).when(beforeCommitCallable).call();
        //when
        try {
            txService.complete();
            fail();
        } catch (STransactionCommitException ignored) {
        }
        //then
        verify(txManager).commit();
    }

    @Test
    public void complete_should_execute_beforeCommitCallables_without_committing_when_transaction_is_externally_managed()
            throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);
        //when
        txService.complete();
        //then
        verify(beforeCommitCallable).call();
        verify(txManager, never()).commit();
        verify(txManager, never()).rollback();
    }

    @Test
    public void complete_should_not_execute_beforeCommitCallables_when_externally_managed_transaction_is_marked_rollback()
            throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).doReturn(Status.STATUS_MARKED_ROLLBACK).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);
        //when
        txService.complete();
        //then
        verify(beforeCommitCallable, never()).call();
        verify(txManager, never()).rollback();
    }

    @Test
    public void complete_should_not_execute_beforeCommitCallables_when_externally_managed_transaction_is_no_longer_active()
            throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).doReturn(Status.STATUS_ROLLEDBACK).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);
        //when
        txService.complete();
        //then
        verify(beforeCommitCallable, never()).call();
    }

    @Test
    public void complete_should_throw_and_reset_the_context_when_a_beforeCommitCallable_fails_in_an_externally_managed_transaction()
            throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);
        doThrow(Exception.class).when(beforeCommitCallable).call();
        //when
        Throwable thrown = catchThrowable(() -> txService.complete());
        //then
        assertThat(thrown).isInstanceOf(STransactionCommitException.class);
        assertThat(txService.getTransactionServiceContext().isInScopeOfBonitaTransaction).isFalse();
        assertThat(txService.getTransactionServiceContext().beforeCommitCallables).isEmpty();
        verify(txManager, never()).commit();
    }

    @Test
    public void complete_should_mark_the_externally_managed_transaction_rollback_only_when_a_beforeCommitCallable_fails()
            throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);
        doThrow(Exception.class).when(beforeCommitCallable).call();
        //when
        Throwable thrown = catchThrowable(() -> txService.complete());
        //then
        assertThat(thrown).isInstanceOf(STransactionCommitException.class);
        verify(txManager).setRollbackOnly();
    }

    @Test
    public void complete_should_keep_the_callable_failure_when_the_externally_managed_transaction_cannot_be_marked_rollback_only()
            throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);
        doThrow(Exception.class).when(beforeCommitCallable).call();
        SystemException rollbackFailure = new SystemException("cannot mark rollback-only");
        doThrow(rollbackFailure).when(txManager).setRollbackOnly();
        //when
        Throwable thrown = catchThrowable(() -> txService.complete());
        //then
        assertThat(thrown).isInstanceOf(STransactionCommitException.class);
        assertThat(thrown.getSuppressed()).containsExactly(rollbackFailure);
    }

    @Test
    public void begin_should_not_reset_the_open_scope_when_a_nested_call_fails() throws Exception {
        //given an externally managed scope, open, with a registered callable
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        txService.begin();
        txService.registerBeforeCommitCallable(beforeCommitCallable);
        //when
        Throwable thrown = catchThrowable(() -> txService.begin());
        //then
        assertThat(thrown).isInstanceOf(STransactionCreationException.class)
                .hasMessageContaining("nested calls");
        assertThat(txService.getTransactionServiceContext().isInScopeOfBonitaTransaction).isTrue();
        assertThat(txService.getTransactionServiceContext().externallyManaged).isTrue();
        assertThat(txService.getTransactionServiceContext().beforeCommitCallables)
                .containsExactly(beforeCommitCallable);
        txService.complete();
        verify(beforeCommitCallable).call();
        verify(txManager, never()).commit();
    }

    @Test
    public void registerBeforeCommitCallable_should_drop_the_callable_when_no_bonita_transaction_was_begun()
            throws Exception {
        //given a transaction on the thread (see before()), and no begin() on the transaction service
        ListAppender<ILoggingEvent> logs = captureLogsOf(JTATransactionServiceImpl.class);
        try {
            //when
            txService.registerBeforeCommitCallable(beforeCommitCallable);
            //then
            assertThat(txService.getTransactionServiceContext().beforeCommitCallables).isEmpty();
            verify(beforeCommitCallable, never()).call();
            assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN)
                    .extracting(ILoggingEvent::getFormattedMessage).singleElement().asString()
                    .contains("dropped", "lost", beforeCommitCallable.toString());
        } finally {
            stopCapturingLogsOf(JTATransactionServiceImpl.class, logs);
        }
    }

    static ListAppender<ILoggingEvent> captureLogsOf(Class<?> loggerClass) {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(loggerClass)).addAppender(appender);
        return appender;
    }

    static void stopCapturingLogsOf(Class<?> loggerClass, ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(loggerClass)).detachAppender(appender);
        appender.stop();
    }

    @Test
    public void should_not_call_begin_if_transaction_is_externally_managed() throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        //when
        txService.begin();
        //then
        verify(txManager, never()).begin();
    }

    @Test
    public void should_call_begin_when_tx_manager_do_not_have_transaction() throws Exception {
        //given
        doReturn(Status.STATUS_NO_TRANSACTION).when(txManager).getStatus();
        //when
        txService.begin();
        //then
        verify(txManager).begin();
    }

    @Test
    public void should_not_call_commit_if_transaction_is_externally_managed() throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        txService.getTransactionServiceContext().externallyManaged = true;
        //when
        txService.complete();
        //then
        verify(txManager, never()).commit();
    }

    @Test
    public void should_call_commit_on_transaction_manager() throws Exception {
        //given
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        //when
        txService.complete();
        //then
        verify(txManager).commit();
    }

    @Test
    public void should_call_rollback_when_status_is_rollback_only() throws Exception {
        //given
        doReturn(Status.STATUS_MARKED_ROLLBACK).when(txManager).getStatus();
        //when
        txService.complete();
        //then
        verify(txManager).rollback();
    }

    @Test(expected = STransactionCommitException.class)
    public void should_throw_exception_when_complete_on_no_transaction() throws Exception {
        doReturn(Status.STATUS_NO_TRANSACTION).when(txManager).getStatus();

        txService.complete();
    }

    @Test
    public void should_begin_execute_callable_and_complete() throws Exception {
        //given
        doReturn(Status.STATUS_NO_TRANSACTION).doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        //when
        txService.executeInTransaction(txContent);
        //then
        InOrder inOrder = inOrder(txManager, txContent);
        inOrder.verify(txManager).begin();
        inOrder.verify(txContent).call();
        inOrder.verify(txManager).commit();
    }

    @Test
    public void should_trace_call_when_TRACE_active() throws Exception {
        doReturn(Status.STATUS_NO_TRANSACTION).doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();
        TransactionService txService = new JTATransactionServiceImpl(txManager);

        in_an_other_method_to_verify_the_stacktrace_contains_this_method_name(txService);

        try {
            txService.begin();
            fail();
        } catch (STransactionCreationException e) {
            assertThat(e.getMessage())
                    .contains("in_an_other_method_to_verify_the_stacktrace_contains_this_method_name");
        }
    }

    private void in_an_other_method_to_verify_the_stacktrace_contains_this_method_name(TransactionService txService)
            throws STransactionCreationException {
        txService.begin();
    }

    @Test
    public void isTransactionActive_should_return_true_when_there_is_an_active_transaction() throws Exception {
        doReturn(Status.STATUS_ACTIVE).when(txManager).getStatus();

        boolean active = txService.isTransactionActive();

        assertThat(active).isTrue();
    }

    @Test
    public void isTransactionActive_should_return_false_when_transaction_manager_throws_exception() throws Exception {
        doThrow(SystemException.class).when(txManager).getStatus();

        boolean active = txService.isTransactionActive();

        assertThat(active).isFalse();
    }

    @Test
    public void isTransactionActive_should_return_true_when_there_is_no_active_transaction() throws Exception {
        doReturn(Status.STATUS_UNKNOWN).when(txManager).getStatus();

        boolean active = txService.isTransactionActive();

        assertThat(active).isFalse();
    }

    @Test
    public void hasMultipleResources_should_have_no_value_when_xaResourceRetriever_gives_no_resources()
            throws Exception {
        when(xaResourceRetriever.retrieveResources(any())).thenReturn(Optional.empty());

        Optional<Boolean> hasMultipleResources = txService.hasMultipleResources();

        assertThat(hasMultipleResources).isEmpty();
    }

    @Test
    public void hasMultipleResources_should_return_false_when_transaction_has_one_resource() {
        doReturn(Optional.of(Collections.singletonList(mock(XAResource.class)))).when(xaResourceRetriever)
                .retrieveResources(any());

        Optional<Boolean> hasMultipleResources = txService.hasMultipleResources();

        assertThat(hasMultipleResources.get()).isFalse();
    }

    @Test
    public void hasMultipleResources_should_return_true_when_transaction_has_multiple_resource() {
        doReturn(Optional.of(Arrays.asList(mock(XAResource.class), mock(XAResource.class)))).when(xaResourceRetriever)
                .retrieveResources(any());

        Optional<Boolean> hasMultipleResources = txService.hasMultipleResources();

        assertThat(hasMultipleResources.get()).isTrue();
    }

    @Test(expected = RuntimeException.class)
    public void hasMultipleResources_should_throw_runtime_exception_when_getTransaction_throws_SystemException()
            throws SystemException {
        doThrow(SystemException.class).when(txManager).getTransaction();

        txService.hasMultipleResources();
    }

}
