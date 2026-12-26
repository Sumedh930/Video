package com.example

import com.example.data.BACKEND_URL
import com.example.data.ApiResult
import com.example.data.GenerationMode
import com.example.data.VideoRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Guards the build-time backend configuration path: an app built without BACKEND_BASE_URL must
 * still construct its repository (the on-device pipeline is used) instead of throwing.
 */
class BackendConfigUnitTest {

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Test
    fun `repository construction never requires a configured backend`() {
        VideoRepository(moshi)
        assertTrue(
            "BACKEND_URL must be empty or a valid http(s) origin, was: $BACKEND_URL",
            BACKEND_URL.isBlank() || BACKEND_URL.startsWith("http://") || BACKEND_URL.startsWith("https://"),
        )
    }

    @Test
    fun `unconfigured backend answers with the polite error instead of throwing`() = runBlocking {
        assumeTrue("build points at a real backend", BACKEND_URL.isBlank())
        val repository = VideoRepository(moshi)
        val result = repository.startGeneration(
            deviceId = "unit-test-device",
            mode = GenerationMode.TEXT_TO_VIDEO,
            text = "doremon story bnao",
            language = "Hindi",
            aspectRatio = "9:16",
        )
        assertTrue(result is ApiResult.Error)
        assertEquals(VideoRepository.POLITE_ERROR_MESSAGE, (result as ApiResult.Error).message)
    }
}
