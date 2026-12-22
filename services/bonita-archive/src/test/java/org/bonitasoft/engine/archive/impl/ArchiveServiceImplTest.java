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
package org.bonitasoft.engine.archive.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.bonitasoft.engine.archive.ArchiveInsertRecord;
import org.bonitasoft.engine.archive.ArchivingStrategy;
import org.bonitasoft.engine.persistence.ArchivedPersistentObject;
import org.bonitasoft.engine.services.PersistenceService;
import org.bonitasoft.engine.transaction.STransactionNotFoundException;
import org.bonitasoft.engine.transaction.UserTransactionService;
import org.junit.Test;
import org.slf4j.LoggerFactory;

public class ArchiveServiceImplTest {

    // Only one test has to survive !
    @Test
    public void should_recordInserts_register_beforeCommitCallable_v2() throws Exception {
        final PersistenceService definitiveArchivePersistenceService = null;
        final ArchivingStrategy archivingStrategy = null;
        final UserTransactionService transactionService = mock(UserTransactionService.class);

        ArchiveServiceImpl archiveService = spy(
                new ArchiveServiceImpl(definitiveArchivePersistenceService, archivingStrategy, transactionService));

        final ArchivedPersistentObjectWithSetter mockArchivedPersistentObject = mock(
                ArchivedPersistentObjectWithSetter.class);
        ArchiveInsertRecord record = new ArchiveInsertRecord(mockArchivedPersistentObject);

        BatchArchiveCallable mockBatchArchiveCallable = mock(BatchArchiveCallable.class);
        when(archiveService.buildBatchArchiveCallable(any(ArchiveInsertRecord.class)))
                .thenReturn(mockBatchArchiveCallable);

        long archiveDate = 3L;
        archiveService.recordInserts(archiveDate, record);

        verify(mockArchivedPersistentObject).setArchiveDate(eq(archiveDate));
        verify(transactionService, times(1)).registerBeforeCommitCallable(eq(mockBatchArchiveCallable));
    }

    @Test
    public void recordInserts_should_warn_that_the_objects_are_not_archived_when_there_is_no_transaction()
            throws Exception {
        //given
        final UserTransactionService transactionService = mock(UserTransactionService.class);
        doThrow(new STransactionNotFoundException("No active transaction")).when(transactionService)
                .registerBeforeCommitCallable(any());
        ArchiveServiceImpl archiveService = new ArchiveServiceImpl(null, null, transactionService);
        ArchiveInsertRecord record = new ArchiveInsertRecord(mock(ArchivedPersistentObjectWithSetter.class));
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        Logger logger = (Logger) LoggerFactory.getLogger(ArchiveServiceImpl.class);
        logger.addAppender(logs);
        try {
            //when
            archiveService.recordInserts(3L, record);
            //then
            assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("1 object(s) not archived: no transaction found (No active transaction)");
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
    }

    // Seen with Nicolas C. for this "interface extension" :)
    // Needed as the implementation calls setArchiveDate through reflection.
    interface ArchivedPersistentObjectWithSetter extends ArchivedPersistentObject {

        void setArchiveDate(long archiveDate);
    }

}
