package com.vuelty.travel;

import android.os.ParcelFileDescriptor;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.IOException;
import static org.junit.Assert.*;

/** Synthetic OS descriptors only; does not bind, start a service or read a user's model. */
@RunWith(AndroidJUnit4.class)
public class EngineCompanionFdOwnershipTest {
    @Test public void closingSendingCopyKeepsBorrowedDescriptorValid() throws Exception {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        try (ParcelFileDescriptor borrowed = pipe[0]; ParcelFileDescriptor writer = pipe[1]) {
            ParcelFileDescriptor sending = EngineCompanionBinding.duplicateForTransfer(borrowed);
            java.io.FileDescriptor sent = sending.getFileDescriptor();
            assertTrue(sent.valid());
            sending.close();
            assertFalse(sent.valid());
            assertTrue(borrowed.getFileDescriptor().valid());
            assertTrue(writer.getFileDescriptor().valid());
        }
    }
    @Test public void failedSubmissionCloseDoesNotCloseBorrowedDescriptor() throws Exception {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        try (ParcelFileDescriptor borrowed = pipe[0]; ParcelFileDescriptor writer = pipe[1]) {
            ParcelFileDescriptor sending = EngineCompanionBinding.duplicateForTransfer(borrowed);
            java.io.FileDescriptor sent = sending.getFileDescriptor();
            try (ParcelFileDescriptor owned = sending) { throw new IOException("synthetic submission failure"); }
            catch (IOException expected) { assertEquals("synthetic submission failure",expected.getMessage()); }
            assertFalse(sent.valid());
            assertTrue(borrowed.getFileDescriptor().valid());
            assertTrue(writer.getFileDescriptor().valid());
        }
    }
}
