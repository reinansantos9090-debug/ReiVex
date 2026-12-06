package com.reivex.browser.filehub.sftp

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SftpQueueDestinationTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("com.example.files", "home:chosen")
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    @Test fun acceptsOnlySuccessfulPickerResultWithBothGrants() {
        assertEquals(tree, sftpQueueDestination(Activity.RESULT_OK, Intent().setData(tree).addFlags(read or write)))
        assertNull(sftpQueueDestination(Activity.RESULT_CANCELED, Intent().setData(tree).addFlags(read or write)))
        assertNull(sftpQueueDestination(Activity.RESULT_OK, null))
        assertNull(sftpQueueDestination(Activity.RESULT_OK, Intent().setData(tree).addFlags(read)))
        assertNull(sftpQueueDestination(Activity.RESULT_OK, Intent().setData(tree).addFlags(write)))
    }

    @Test fun rejectsDocumentsAndNonContentUrisEvenWithBothGrants() {
        val doc = DocumentsContract.buildDocumentUri("com.example.files", "home:chosen")
        val child = DocumentsContract.buildDocumentUriUsingTree(tree, "home:chosen/other")
        val file = Uri.parse("file:///tree/chosen")
        val unrelated = Uri.parse("content://com.example.files/another/chosen")
        val altered = tree.buildUpon().fragment("unrelated").build()
        for (uri in listOf(doc, child, file, unrelated, altered)) {
            assertNull(sftpQueueDestination(Activity.RESULT_OK, Intent().setData(uri).addFlags(read or write)))
        }
    }
}
