package com.andreacovelli.whispertranscriber

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.media.CONVERTED_AUDIO_SAMPLE_RATE
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RETRY_SCHEDULED
import com.andreacovelli.whispertranscriber.transcription.RetryAudio
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranscriptionExecutionInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun gemini_savesSingleFileBeforeRemoteDeletion() {
        var savedAtDeletion: String? = null
        lateinit var fixture: RepairTestFixture
        var jobId = 0
        val transport = Interceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            val body = when {
                request.header("X-Goog-Upload-Command") == "start" -> {
                    response.header("X-Goog-Upload-URL", "https://upload.example.test/session")
                    "{}"
                }

                request.url.encodedPath == "/session" -> {
                    response.header("X-Goog-Upload-Status", "final")
                    """
                        {"file":{"name":"files/test","state":"ACTIVE","mimeType":"audio/wav",
                        "uri":"https://generativelanguage.googleapis.com/v1beta/files/test"}}
                    """.trimIndent()
                }

                request.method == "DELETE" -> {
                    savedAtDeletion = runBlocking {
                        val job = checkNotNull(fixture.repository.getJob(jobId))
                        job.historyId?.let { fixture.history.getById(it)?.text }
                    }
                    "{}"
                }

                request.url.encodedPath.contains(":generateContent") -> """
                    {"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[
                    {"text":"{\"language_code\":\"en\",\"text\":\"Saved\"}"}]}}]}
                """.trimIndent()

                else -> error("Unexpected request")
            }
            response.body(body.toResponseBody()).build()
        }
        runWithAudio(transport, TranscriptionProvider.GEMINI_FLASH) { test, id ->
            fixture = test
            jobId = id
            test.settings.saveGeminiApiKey("test-credential")
            test.runner.runJob(id) { _, _, _ -> }
            assertEquals("Saved", savedAtDeletion)
            assertEquals(JOB_STATUS_COMPLETED, test.repository.getJob(id)?.status)
        }
    }

    @Test
    fun conversion_isReusedOnAutomaticRetry() {
        var requests = 0
        val transport = Interceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (requests == 1) 503 else 400).message("Failed").body("{}".toResponseBody()).build()
        }
        runWithAudio(transport, TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE) { fixture, id ->
            fixture.settings.saveMicrosoftSpeechRegion("westus")
            fixture.settings.saveMicrosoftSpeechApiKey("test-credential")
            var conversions = 0
            RetryAudio().use { audio ->
                repeat(2) { attempt ->
                    fixture.runner.runJob(id, audio) { _, _, message ->
                        if (message.id == R.string.transcription_notification_converting) conversions++
                    }
                    val expected = if (attempt == 0) JOB_STATUS_RETRY_SCHEDULED else JOB_STATUS_ERROR
                    assertEquals(expected, fixture.repository.getJob(id)?.status)
                }
                assertEquals(2, requests)
                assertEquals(1, conversions)
            }
        }
    }

    private fun runWithAudio(
        transport: Interceptor,
        provider: TranscriptionProvider,
        test: suspend (RepairTestFixture, Int) -> Unit,
    ) = runBlocking {
        val source = File.createTempFile("staged-", ".wav", context.cacheDir)
        try {
            writeSilentWav(source, CONVERTED_AUDIO_SAMPLE_RATE.toLong())
            val client = OkHttpClient.Builder().addInterceptor(transport).build()
            IsolatedSettings(context).use { settings ->
                RepairTestFixture(context, settings = settings.manager, httpClient = client).use { fixture ->
                    val id = fixture.repository.addJob(
                        TranscriptionJob(
                            uri = source.toURI().toString(),
                            stagedFilePath = source.path,
                            displayName = source.name,
                            sourceMimeType = "audio/wav",
                            providerName = provider.name,
                        ),
                    ).toInt()
                    test(fixture, id)
                }
            }
        } finally {
            source.delete()
        }
    }
}
