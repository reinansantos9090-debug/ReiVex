package com.reivex.browser.downloads

import java.io.IOException
import java.nio.file.FileSystemException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class DownloadStorageFailureTest {
    @Test fun detectsDiskPressureEvenWhenTheProviderUsesAnIoException() {
        assertTrue(isDownloadStorageFailure(IOException("No space left on device"),DownloadFailureMessage.Phase.TRANSFER))
        assertTrue(isDownloadStorageFailure(
            FileSystemException("/downloads/file",null,"Disk quota exceeded"),
            DownloadFailureMessage.Phase.FINISHING,
        ))
        assertFalse(isDownloadStorageFailure(IOException("Connection reset"),DownloadFailureMessage.Phase.TRANSFER))
    }

    @Test fun wrapsRevokedDestinationAccessButKeepsCancellationDistinct() {
        val storage=assertThrows(DownloadStorageFailure::class.java) {
            withDownloadStorageAccess<Unit> { throw SecurityException("document tree permission revoked") }
        }
        assertTrue(isDownloadStorageFailure(storage,DownloadFailureMessage.Phase.TRANSFER))
        assertThrows(CancellationException::class.java) {
            withDownloadStorageAccess<Unit> { throw CancellationException("user paused") }
        }
    }
}
