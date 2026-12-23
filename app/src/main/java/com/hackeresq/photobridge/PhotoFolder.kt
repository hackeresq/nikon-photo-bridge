package com.hackeresq.photobridge

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

/** Opens the folder photos are saved in, using the phone's file manager. */
object PhotoFolder {
    private const val SHARED_STORAGE = "com.android.externalstorage.documents"

    /** [folder] is relative to shared storage, such as DCIM/Nikon. Returns false if no app can show it. */
    fun open(context: Context, folder: String): Boolean {
        // Android creates the folder with the first photo. Until then, show the one it will be in.
        val exists = File(Environment.getExternalStorageDirectory(), folder).isDirectory
        return try {
            context.startActivity(intent(if (exists) folder else folder.substringBefore('/')))
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    internal fun intent(folder: String): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(
        DocumentsContract.buildDocumentUri(SHARED_STORAGE, "primary:$folder"),
        DocumentsContract.Document.MIME_TYPE_DIR,
    )
}
