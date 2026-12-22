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

/**
 * @author Matthieu Chaffotte
 * @author Laurent Vaills
 */
public interface TransactionService extends UserTransactionService {

    /**
     * Open a Bonita scope on the current thread: create a new transaction and associate it with the thread, or, when
     * a transaction managed outside of Bonita is already active, open the scope on it.
     *
     * @throws STransactionCreationException if a Bonita scope is already open on the thread (nested calls are not
     *         supported), or if the transaction cannot be created
     */
    void begin() throws STransactionCreationException;

    /**
     * Complete the Bonita scope opened by {@link #begin()}: execute the callables registered with
     * {@link UserTransactionService#registerBeforeCommitCallable(java.util.concurrent.Callable)}, then either commit or
     * roll back the transaction.
     * When the transaction is managed outside of Bonita, only the callables are executed, and only while the
     * transaction is active: its commit or rollback is left to its owner. In that case, if one of them fails, the
     * transaction is marked rollback-only before the exception is thrown.
     *
     * @throws STransactionCommitException
     * @throws STransactionRollbackException
     */
    void complete() throws STransactionCommitException, STransactionRollbackException;

    /**
     * Modify the transaction associated with the current thread such that
     * the only possible outcome of the transaction is to roll back the
     * transaction.
     *
     * @throws IllegalStateException Thrown if the current thread is
     *         not associated with a transaction.
     * @throws STransactionException Thrown if the transaction manager
     *         encounters an unexpected error condition.
     */
    void setRollbackOnly() throws STransactionException;

    boolean isRollbackOnly() throws STransactionException;

    /**
     * Get the number of active transactions (i.e. transactions that opened but not yet completed or rolledback).
     * A transaction that was just mark as "rollbackOnly" is considered as an active one.
     *
     * @return the number of active transactions
     */
    long getNumberOfActiveTransactions();

}
