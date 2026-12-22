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
package org.bonitasoft.engine.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.bonitasoft.engine.classloader.ClassLoaderIdentifier.identifier;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.transaction.Status;
import javax.transaction.TransactionManager;

import lombok.extern.slf4j.Slf4j;
import org.bonitasoft.engine.RunnableWithException;
import org.bonitasoft.engine.bpm.CommonBPMServicesTest;
import org.bonitasoft.engine.classloader.ClassLoaderIdentifier;
import org.bonitasoft.engine.classloader.ClassLoaderService;
import org.bonitasoft.engine.core.category.CategoryService;
import org.bonitasoft.engine.dependency.model.ScopeType;
import org.bonitasoft.engine.persistence.FilterOption;
import org.bonitasoft.engine.persistence.QueryOptions;
import org.bonitasoft.engine.queriablelogger.model.SQueriableLog;
import org.bonitasoft.engine.queriablelogger.model.SQueriableLogSeverity;
import org.bonitasoft.engine.services.QueriableLoggerService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Work that the engine keeps per thread until its transaction completes must not be lost once a transaction of that
 * thread has timed out (BPA-1148). Narayana's transaction reaper rolls a timed-out transaction back and runs its
 * synchronizations' {@code afterCompletion} on the reaper thread, not on the thread that ran the transaction.
 */
@Slf4j
public class TransactionTimeoutThreadLocalIT extends CommonBPMServicesTest {

    private static final ClassLoaderIdentifier PROCESS_CLASSLOADER = identifier(ScopeType.PROCESS, 1148L);
    private static final String TIMED_OUT_ACTION_TYPE = "BPA_1148_TIMED_OUT";

    private TransactionService transactionService;
    private QueriableLoggerService queriableLoggerService;
    private CategoryService categoryService;
    private ClassLoaderService classLoaderService;
    private Long categoryId;

    @Before
    public void setUp() {
        transactionService = getTransactionService();
        queriableLoggerService = getServiceAccessor().getQueriableLoggerService();
        categoryService = getServiceAccessor().getCategoryService();
        classLoaderService = getServiceAccessor().getClassLoaderService();
    }

    @After
    public void tearDown() throws Exception {
        getTransactionManager().setTransactionTimeout(0);
        if (categoryId != null) {
            transactionService.executeInTransaction(() -> {
                categoryService.deleteCategory(categoryId);
                return null;
            });
        }
        transactionService.executeInTransaction(() -> {
            classLoaderService.removeLocalClassloader(PROCESS_CLASSLOADER);
            return null;
        });
    }

    @Test
    public void log_should_persist_the_entries_of_a_thread_after_one_of_its_transactions_timed_out()
            throws Exception {
        //given
        runInTransactionThatTimesOut(() -> queriableLoggerService.log(getClass().getName(), "timedOut",
                SQueriableLog.builder().actionType(TIMED_OUT_ACTION_TYPE).severity(SQueriableLogSeverity.INTERNAL)
                        .rawMessage("logged in a transaction that times out").build()));

        //when
        categoryId = transactionService
                .executeInTransaction(() -> categoryService.createCategory("BPA-1148", "after a timeout").getId());

        //then
        assertThat(numberOfLogs(new FilterOption(SQueriableLog.class, "actionType", "CATEGORY_CREATED"),
                new FilterOption(SQueriableLog.class, "actionScope", String.valueOf(categoryId))))
                        .as("queriable log entries of the category creation").isEqualTo(1);
        assertThat(numberOfLogs(new FilterOption(SQueriableLog.class, "actionType", TIMED_OUT_ACTION_TYPE)))
                .as("queriable log entries of the timed-out transaction").isZero();
    }

    @Test
    public void refreshClassLoaderAfterUpdate_should_refresh_the_classloader_after_a_transaction_of_the_thread_timed_out()
            throws Exception {
        //given
        runInTransactionThatTimesOut(() -> classLoaderService.refreshClassLoaderAfterUpdate(PROCESS_CLASSLOADER));
        ClassLoader classLoaderBefore = transactionService
                .executeInTransaction(() -> classLoaderService.getClassLoader(PROCESS_CLASSLOADER));

        //when
        transactionService.executeInTransaction(() -> {
            classLoaderService.refreshClassLoaderAfterUpdate(PROCESS_CLASSLOADER);
            return null;
        });

        //then
        ClassLoader classLoaderAfter = transactionService
                .executeInTransaction(() -> classLoaderService.getClassLoader(PROCESS_CLASSLOADER));
        assertThat(classLoaderAfter).as("classloader after its refresh is committed")
                .isNotSameAs(classLoaderBefore);
    }

    /**
     * Runs the work in a transaction of this thread that times out after 1 second, and waits until Narayana's reaper
     * has rolled it back and completed the synchronizations of the work on another thread (see
     * {@link CompletionWatcher}). Runs the work again inside that rolled-back transaction, as a slow connector or a
     * lock wait would once it returns, and checks that it fails: the synchronization replacing the completed one
     * cannot be registered there. Then ends the transaction on this thread as the engine would.
     */
    private void runInTransactionThatTimesOut(RunnableWithException work) throws Exception {
        TransactionManager txManager = getTransactionManager();
        txManager.setTransactionTimeout(1);
        try {
            transactionService.begin();
            CompletionWatcher completionWatcher = new CompletionWatcher();
            // before the work, so completed after it: see CompletionWatcher
            transactionService.registerBonitaSynchronization(completionWatcher);
            work.run();
            assertThat(completionWatcher.awaitCompletion()).as("transaction completed by the reaper").isTrue();
            assertThat(completionWatcher.completingThread).as("thread that completed the timed-out transaction")
                    .isNotSameAs(Thread.currentThread());
            assertThat(txManager.getStatus()).as("status of the transaction after its timeout")
                    .isEqualTo(Status.STATUS_ROLLEDBACK);
            assertThat(catchThrowable(work::run)).as("failure of the work in the rolled-back transaction, where the "
                    + "synchronization replacing the completed one cannot be registered").isNotNull();
            try {
                transactionService.complete();
            } catch (Exception e) {
                log.info("Completion of the timed-out transaction failed as expected: {}", e.getMessage());
            }
        } finally {
            txManager.setTransactionTimeout(0);
        }
    }

    private long numberOfLogs(FilterOption... filters) throws Exception {
        QueryOptions queryOptions = new QueryOptions(0, 10, Collections.emptyList(), List.of(filters), null);
        return transactionService.executeInTransaction(() -> queriableLoggerService.getNumberOfLogs(queryOptions));
    }

    private TransactionManager getTransactionManager() throws ReflectiveOperationException {
        Field txManagerField = JTATransactionServiceImpl.class.getDeclaredField("txManager");
        txManagerField.setAccessible(true);
        return (TransactionManager) txManagerField.get(transactionService);
    }

    /**
     * Registered before the synchronizations under test: Narayana completes synchronizations in the reverse order of
     * their registration, so once this one has completed, they have too.
     */
    private static class CompletionWatcher implements BonitaTransactionSynchronization {

        private final CountDownLatch completed = new CountDownLatch(1);
        private volatile Thread completingThread;

        @Override
        public void afterCompletion(int status) {
            completingThread = Thread.currentThread();
            completed.countDown();
        }

        boolean awaitCompletion() throws InterruptedException {
            return completed.await(30, TimeUnit.SECONDS);
        }
    }
}
