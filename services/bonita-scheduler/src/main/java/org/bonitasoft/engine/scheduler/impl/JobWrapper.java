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

import java.io.Serializable;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.bonitasoft.engine.commons.exceptions.SRetryableException;
import org.bonitasoft.engine.events.EventService;
import org.bonitasoft.engine.events.model.SEvent;
import org.bonitasoft.engine.events.model.SFireEventException;
import org.bonitasoft.engine.scheduler.JobIdentifier;
import org.bonitasoft.engine.scheduler.JobService;
import org.bonitasoft.engine.scheduler.StatelessJob;
import org.bonitasoft.engine.scheduler.exception.SJobConfigurationException;
import org.bonitasoft.engine.scheduler.exception.SJobExecutionException;
import org.bonitasoft.engine.services.PersistenceService;
import org.bonitasoft.engine.sessionaccessor.SessionAccessor;
import org.bonitasoft.engine.transaction.BonitaTransactionSynchronization;
import org.bonitasoft.engine.transaction.STransactionException;
import org.bonitasoft.engine.transaction.STransactionNotFoundException;
import org.bonitasoft.engine.transaction.TransactionService;

/**
 * @author Matthieu Chaffotte
 * @author Celine Souchet
 */
@Slf4j
public class JobWrapper implements StatelessJob {

    private static final long serialVersionUID = 7145451610635400449L;

    private final StatelessJob statelessJob;

    private final long tenantId;

    private final SEvent jobExecuting;

    private final SEvent jobCompleted;

    private final EventService eventService;

    private final JobIdentifier jobIdentifier;

    private final SessionAccessor sessionAccessor;

    private final TransactionService transactionService;

    private final PersistenceService persistenceService;

    private final JobService jobService;

    public JobWrapper(final JobIdentifier jobIdentifier, final StatelessJob statelessJob, final long tenantId,
            final EventService eventService, final SessionAccessor sessionAccessor,
            final TransactionService transactionService, PersistenceService persistenceService, JobService jobService) {
        this.jobIdentifier = jobIdentifier;
        this.sessionAccessor = sessionAccessor;
        this.statelessJob = statelessJob;

        this.tenantId = tenantId;
        this.eventService = eventService;
        this.transactionService = transactionService;
        this.persistenceService = persistenceService;
        this.jobService = jobService;
        jobExecuting = new SEvent(JOB_EXECUTING);
        jobCompleted = new SEvent(JOB_COMPLETED);
    }

    @Override
    public String getName() {
        return jobIdentifier.getJobName();
    }

    @Override
    public String getDescription() {
        return statelessJob.getDescription();
    }

    /**
     * Executes the job in Quartz's transaction. Its failure contract:
     * <ul>
     * <li>Before anything else, while the transaction is still active, a synchronization is registered that records
     * the failure of the job, if there is one, once the transaction is completed: the job is then a failed job, that
     * can be replayed. A transaction marked rollback-only accepts no synchronization any more.</li>
     * <li>The first failure is handled once: logged, recorded, and the transaction marked rollback-only. A later
     * failure, a consequence of the first, is only logged.</li>
     * <li>The job runs in a Bonita scope, always completed once begin() has succeeded, so that the thread can open
     * another one. A failure to complete it is the failure of the job when the job itself did not fail, and is logged
     * otherwise. A failure of begin() or of the final flush is the failure of the job.</li>
     * <li>A job to be retried ({@link SRetryableException}) is not a failure, as long as its scope completes: the
     * transaction is not marked rollback-only, so that the job's rescheduling commits.</li>
     * </ul>
     *
     * @throws SRetryableException thrown by the job, rethrown unchanged when its scope completes: the transaction is
     *         not marked rollback-only, so that the rescheduling done by the caller commits
     * @throws SJobExecutionException wraps the first failure, once it is handled
     */
    @Override
    public void execute() throws SJobExecutionException, SFireEventException {
        final JobFailure jobFailure = registerJobFailureRecording();
        try {
            sessionAccessor.setTenantId(tenantId);
            if (eventService.hasHandlers(JOB_EXECUTING, null)) {
                jobExecuting.setObject(this);
                eventService.fireEvent(jobExecuting);
            }

            log.debug("Start execution of {}", statelessJob.getName());
            executeInBonitaScope(jobFailure);
            //make sure hibernate flush everything we did, the archives included, before going back to quartz code
            persistenceService.flushStatements();

            log.debug("Finished execution of {}", statelessJob.getName());
        } catch (final SRetryableException e) {
            throw e;
        } catch (final Throwable e) {
            handleFailure(jobFailure, e);
            //throw an exception: if it's a "one shot" timer it should delete the timer trigger only if job succeeded (see TimerEventTriggerJobListener)
            throw new SJobExecutionException(jobFailure.getCause());
        } finally {
            if (eventService.hasHandlers(JOB_COMPLETED, null)) {
                jobCompleted.setObject(this);
                eventService.fireEvent(jobCompleted);
            }
        }
    }

    /**
     * Quartz runs the job in its own transaction: the job runs in a Bonita scope on it, so that what the job registers
     * to be done before commit (the archives, among others) is done when the scope completes.
     */
    private void executeInBonitaScope(JobFailure jobFailure) throws Exception {
        transactionService.begin();
        try {
            statelessJob.execute();
        } catch (final SRetryableException e) {
            // retried only if the scope completes: otherwise, the failure to complete it fails the job
            try {
                transactionService.complete();
            } catch (final STransactionException completionFailure) {
                completionFailure.addSuppressed(e);
                throw completionFailure;
            }
            throw e;
        } catch (final Throwable e) {
            try {
                // marks the transaction rollback-only first, so that complete() runs no archive callable for a
                // failed job
                handleFailure(jobFailure, e);
            } finally {
                completeBonitaScopeAfterFailure(e);
            }
            throw e;
        }
        // a failure to complete the scope is the failure of the job, handled by execute()
        transactionService.complete();
    }

    private void completeBonitaScopeAfterFailure(Throwable failure) {
        try {
            transactionService.complete();
        } catch (final Exception e) {
            log.error("Unable to complete the Bonita transaction scope of job {} after its failure", jobIdentifier, e);
            failure.addSuppressed(e);
        }
    }

    /**
     * Handles the first failure of the job only: logs it, records it, and marks the transaction rollback-only. Throws
     * nothing.
     */
    void handleFailure(JobFailure jobFailure, Throwable e) {
        if (!jobFailure.record(e)) {
            if (jobFailure.getCause() != e) {
                log.error("Another error in job {} after its failure: {}", jobIdentifier, e.getMessage(), e);
            }
            return;
        }
        log.error("Error while executing job {}: {}", jobIdentifier, e.getMessage(), e);
        try {
            transactionService.setRollbackOnly();
        } catch (final STransactionException | RuntimeException e1) {
            log.error("Unable to mark the transaction of job {} rollback-only after its failure", jobIdentifier, e1);
        }
    }

    /**
     * Registers, while the transaction is active, the synchronization that records the failure of the job, in another
     * transaction, once Quartz's transaction is completed.
     */
    JobFailure registerJobFailureRecording() {
        final JobFailure jobFailure = new JobFailure();
        try {
            transactionService.registerBonitaSynchronization((BonitaTransactionSynchronization) txState -> {
                if (jobFailure.getCause() != null) {
                    logJobErrorInAnOtherThread(jobFailure.getCause());
                }
            });
        } catch (final STransactionNotFoundException e) {
            log.error("Unable to register the recording of the failure of job {}: if it fails, it will not be "
                    + "recorded as a failed job", jobIdentifier, e);
        }
        return jobFailure;
    }

    private void logJobErrorInAnOtherThread(final Throwable jobException) {
        Thread thread = new Thread(() -> {
            try {
                sessionAccessor.setTenantId(jobIdentifier.getTenantId());
                transactionService.executeInTransaction(() -> {
                    jobService.logJobError(jobException, jobIdentifier.getId());
                    return null;
                });
            } catch (Exception e) {
                log.error("Error while recording the failure of job {}", jobIdentifier, e);
                log.error("The failure of job {} was:", jobIdentifier, jobException);
            }
            sessionAccessor.deleteTenantId();
        }, "Job error handler");
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            log.error("Interrupted while recording the failure of job {}", jobIdentifier, e);
        }
    }

    /**
     * The first failure of one execution of the job.
     */
    static final class JobFailure {

        private Throwable cause;

        /**
         * @return true if this failure is the first one, now recorded.
         */
        boolean record(Throwable failure) {
            if (cause != null) {
                return false;
            }
            cause = failure;
            return true;
        }

        Throwable getCause() {
            return cause;
        }
    }

    @Override
    public void setAttributes(final Map<String, Serializable> attributes) throws SJobConfigurationException {
        statelessJob.setAttributes(attributes);
    }

    public StatelessJob getStatelessJob() {
        return statelessJob;
    }

}
