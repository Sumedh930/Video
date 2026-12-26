package com.example.data

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream

object MediaDownloadHelper {

    private val client = OkHttpClient()

    suspend fun saveVideoToGallery(
        context: Context,
        videoUrl: String,
        fileName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = if (fileName.endsWith(".mp4")) fileName else "$fileName.mp4"
            val localFile = resolveLocalFile(videoUrl)

            if (localFile != null && localFile.exists()) {
                FileInputStream(localFile).use { input ->
                    writeStreamToGallery(context, input, safeName)
                }
            } else {
                val request = Request.Builder().url(videoUrl).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("Unable to save video right now.")
                    val body = response.body ?: error("Unable to save video right now.")
                    body.byteStream().use { input ->
                        writeStreamToGallery(context, input, safeName)
                    }
                }
            }
        }
    }

    private fun writeStreamToGallery(
        context: Context,
        input: InputStream,
        safeName: String,
    ): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/Bideo",
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Unable to save video right now.")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    input.copyTo(out)
                } ?: error("Unable to save video right now.")

                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                "Saved to Gallery"
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                ?: context.filesDir
            val outFile = File(dir, safeName)
            FileOutputStream(outFile).use { out ->
                input.copyTo(out)
            }
            "Saved to Movies"
        }
    }

    fun shareVideoUrl(context: Context, prompt: String, videoUrl: String) {
        val localFile = resolveLocalFile(videoUrl)
        val shareIntent = if (localFile != null && localFile.exists()) {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                localFile,
            )
            Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_TEXT, prompt)
                clipData = ClipData.newRawUri("Video", contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Bideo: $prompt")
                putExtra(Intent.EXTRA_TEXT, "Check out my video:\n$videoUrl")
            }
        }
        val chooser = Intent.createChooser(shareIntent, "Share Video").apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
    }

    private fun resolveLocalFile(videoUrl: String): File? {
        return when {
            videoUrl.startsWith("file://") -> Uri.parse(videoUrl).path?.let { File(it) }
            videoUrl.startsWith("/") -> File(videoUrl)
            else -> null
        }
    }
}
