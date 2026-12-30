package com.andreacovelli.whispertranscriber

import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.queue.MAX_NONTERMINAL_JOBS
import com.andreacovelli.whispertranscriber.recording.AudioRecordingController
import com.andreacovelli.whispertranscriber.recording.RecordingImporter
import com.andreacovelli.whispertranscriber.recording.RecordingLibrary
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CANCELLED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RUNNING
import com.andreacovelli.whispertranscriber.ui.TextTransfer
import com.andreacovelli.whispertranscriber.ui.main.JobRevealRequest
import com.andreacovelli.whispertranscriber.ui.main.MainMsg
import com.andreacovelli.whispertranscriber.ui.main.MainUiState
import com.andreacovelli.whispertranscriber.ui.main.MainViewModel
import com.andreacovelli.whispertranscriber.ui.main.ProviderSummary
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Drives [MainViewModel] against real Room and queue code. */
@RunWith(AndroidJUnit4::class)
class MainViewModelInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val stagedDirectory = File(context.noBackupFilesDir, "queued_audio")
    private val testFiles = mutableListOf<File>()
    private lateinit var settings: IsolatedSettings
    private lateinit var fixture: RepairTestFixture
    private lateinit var viewModel: MainViewModel
    private lateinit var observation: Job

    @Before
    fun setUp() = runBlocking {
        settings = IsolatedSettings(context)
        fixture = RepairTestFixture(context, settings = settings.manager)
        // Recover once up front so jobs inserted by a test are not treated as left over from a dead session.
        fixture.coordinator.awaitRecovery()
        viewModel = MainViewModel(
            settings.manager,
            fixture.repository,
            fixture.queue,
            TextTransfer(context, Dispatchers.IO),
            fixture.history,
            fixture.undoableHistory,
            AudioRecordingController(
                context,
                RecordingImporter(
                    context,
                    RecordingLibrary(context, Dispatchers.IO),
                    fixture.repository,
                    fixture.queue,
                    Dispatchers.IO,
                ),
                CoroutineScope(Dispatchers.IO),
            ),
            Dispatchers.IO,
        )
        observation = viewModel.viewModelScope.launch { viewModel.observeJobs() }
    }

    @After
    fun tearDown() = runBlocking {
        // Join, not just cancel: an in-flight Room query would otherwise outlive the closed database.
        withContext(Dispatchers.Main) { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
        fixture.db.transcriptionJobDao().getAllJobs().first().forEach { (job) ->
            job.stagedFilePath?.let { File(it).delete() }
        }
        fixture.close()
        settings.close()
        testFiles.forEach(File::delete)
    }

    @Test
    fun notificationWhileStopped_waitsForTheRefreshedQueueBeforeResolvingTheJob() = runBlocking {
        awaitState { it.jobsLoaded }
        observation.cancelAndJoin()
        val jobId = insertJob(JOB_STATUS_COMPLETED, historyId = insertHistory("New transcript"))

        dispatch(MainMsg.BackgroundShareResultOpened(jobId))

        assertTrue(viewModel.uiState.value.jobRevealRequest is JobRevealRequest.AwaitingPresentation)
        observation = viewModel.viewModelScope.launch { viewModel.observeJobs() }
        val state = awaitState { it.jobRevealRequest is JobRevealRequest.Ready }
        assertEquals(jobId, (state.jobRevealRequest as JobRevealRequest.Ready).jobId)
    }

    @Test
    fun sharedAudioReceived_queuesFilesAndRevealsTheFirstCreatedJob() = runBlocking {
        val first = sourceAudio()
        val second = sourceAudio()

        dispatch(MainMsg.SharedAudioReceived(listOf(first.toUri(), second.toUri())))

        val state = awaitState { it.jobRevealRequest is JobRevealRequest.Ready }
        val reveal = state.jobRevealRequest as JobRevealRequest.Ready
        assertEquals(UserMessage.verbatim(QuantityText(R.plurals.main_queued_files, 2)), state.status)
        assertEquals(reveal.token, state.mainNavigationRequest?.token)
        val jobs = state.jobs.map { checkNotNull(fixture.repository.getJob(it.id)) }
        assertEquals(jobs.single { it.uri == first.toUri().toString() }.id, reveal.jobId)
        assertEquals(setOf(first, second).map { it.toUri().toString() }.toSet(), jobs.map { it.uri }.toSet())
        jobs.forEach { job ->
            val staged = File(checkNotNull(job.stagedFilePath))
            assertEquals(stagedDirectory.absolutePath, staged.parentFile?.absolutePath)
            assertTrue(staged.isFile)
        }
    }

    @Test
    fun sharedAudioThatCannotBeRead_reportsFailureAndDropsTheReveal() = runBlocking {
        val missing = File(context.cacheDir, "missing-${System.nanoTime()}.wav")

        dispatch(MainMsg.SharedAudioReceived(listOf(missing.toUri())))

        val state = awaitState {
            it.status == UserMessage(R.string.background_share_queue_failed_body) && it.jobRevealRequest == null
        }
        assertTrue(state.jobs.isEmpty())
        assertTrue(fixture.repository.jobsState.first().isEmpty())
    }

    @Test
    fun retryJob_requeuesSilentlyWhenAcceptedAndExplainsAnIneligibleJob() = runBlocking {
        val failed = insertJob(JOB_STATUS_ERROR, stagedFile = stagedAudio())
        val completed = insertJob(JOB_STATUS_COMPLETED, stagedFile = stagedAudio())
        awaitState { state -> state.jobs.any { it.id == failed && it.canRetry } }

        dispatch(MainMsg.RetryJob(failed))
        awaitState { state -> state.jobs.any { it.id == failed && it.status == JOB_STATUS_QUEUED } }
        dispatch(MainMsg.RetryJob(completed))

        // Accepted retries send no event, so the first one belongs to the ineligible job.
        assertEquals(R.string.retry_ineligible, awaitEvent())
    }

    @Test
    fun retryJob_withMissingStagedAudio_reportsUnavailableAudio() = runBlocking {
        val missingAudio = File(stagedDirectory, "missing-${System.nanoTime()}.wav")
        val failed = insertJob(JOB_STATUS_ERROR, stagedFile = missingAudio)

        dispatch(MainMsg.RetryJob(failed))

        assertEquals(R.string.queued_audio_unavailable, awaitEvent())
        assertEquals(JOB_STATUS_ERROR, fixture.repository.getJob(failed)?.status)
    }

    @Test
    fun retryJob_withFullQueue_reportsQueueFull() = runBlocking {
        repeat(MAX_NONTERMINAL_JOBS) { insertJob(JOB_STATUS_QUEUED) }
        val failed = insertJob(JOB_STATUS_ERROR, stagedFile = stagedAudio())

        dispatch(MainMsg.RetryJob(failed))

        assertEquals(R.string.retry_queue_full, awaitEvent())
        assertEquals(JOB_STATUS_ERROR, fixture.repository.getJob(failed)?.status)
    }

    @Test
    fun cancelJob_marksTheJobCancelledAndKeepsItsAudioForRetry() = runBlocking {
        val audio = stagedAudio()
        val queued = insertJob(JOB_STATUS_QUEUED, stagedFile = audio)

        dispatch(MainMsg.CancelJob(queued))

        val job = awaitState { state -> state.jobs.any { it.id == queued && it.status == JOB_STATUS_CANCELLED } }
            .jobs.single { it.id == queued }
        assertEquals(UserMessage(R.string.job_cancelled_error), job.error)
        assertTrue(job.canRetry)
        assertTrue(audio.isFile)
    }

    @Test
    fun removeJob_asksBeforeGivingUpAudioThatWasNotTranscribed() = runBlocking {
        val audio = stagedAudio()
        val failed = insertJob(JOB_STATUS_ERROR, stagedFile = audio)
        awaitState { state -> state.jobs.any { it.id == failed } }

        dispatch(MainMsg.RemoveJob(failed))
        awaitState { it.removalToConfirm == failed }
        dispatch(MainMsg.CancelRemoval)
        awaitState { it.removalToConfirm == null }
        assertTrue(audio.isFile)

        dispatch(MainMsg.RemoveJob(failed))
        dispatch(MainMsg.ConfirmRemoval(failed, dontAskAgain = false))

        awaitState { state -> state.jobs.isEmpty() && state.removalToConfirm == null }
        assertNull(fixture.repository.getJob(failed))
        awaitDeleted(audio)
        assertTrue(settings.manager.confirmFileRemovalFlow.first())
    }

    @Test
    fun removeJob_stopsAskingWhenTheUserChoseSo() = runBlocking {
        val first = insertJob(JOB_STATUS_ERROR, stagedFile = stagedAudio())
        val secondAudio = stagedAudio()
        val second = insertJob(JOB_STATUS_QUEUED, stagedFile = secondAudio)
        awaitState { it.jobs.size == 2 }

        dispatch(MainMsg.RemoveJob(first))
        dispatch(MainMsg.ConfirmRemoval(first, dontAskAgain = true))
        awaitState { it.jobs.size == 1 && !it.confirmFileRemoval }
        dispatch(MainMsg.RemoveJob(second))

        awaitState { it.jobs.isEmpty() }
        awaitDeleted(secondAudio)
    }

    @Test
    fun removeJob_takesAFinishedFileOffTheListWithoutAskingAndKeepsItsTranscript() = runBlocking {
        val historyId = insertHistory("Kept transcript")
        val finished = insertJob(JOB_STATUS_COMPLETED, stagedFile = stagedAudio(), historyId = historyId)
        val shown = awaitState { state -> state.jobs.any { it.id == finished } }.jobs.single()
        assertEquals("Kept transcript", shown.transcriptPreview)

        dispatch(MainMsg.RemoveJob(finished))

        awaitState { it.jobs.isEmpty() }
        assertEquals("Kept transcript", fixture.history.getById(historyId)?.text)
    }

    @Test
    fun fileOfADeletedTranscript_isHiddenUntilTheDeletionIsUndone() = runBlocking<Unit> {
        val historyId = insertHistory("Transcript")
        insertJob(JOB_STATUS_COMPLETED, historyId = historyId)
        awaitState { it.jobs.size == 1 }

        fixture.undoableHistory.delete(historyId)
        awaitState { it.jobs.isEmpty() }
        fixture.undoableHistory.undo(checkNotNull(fixture.undoableHistory.offer.value))

        awaitState { it.jobs.size == 1 }
    }

    @Test
    fun clearCompletedJobs_removesTranscribedFilesButKeepsAudioWithoutATranscript() = runBlocking {
        val completedAudio = stagedAudio()
        val failedAudio = stagedAudio()
        val queuedAudio = stagedAudio()
        val completed = insertJob(JOB_STATUS_COMPLETED, completedAudio, historyId = insertHistory("Transcript"))
        val failed = insertJob(JOB_STATUS_ERROR, stagedFile = failedAudio)
        val queued = insertJob(JOB_STATUS_QUEUED, stagedFile = queuedAudio)
        awaitState { it.jobs.size == 3 }

        dispatch(MainMsg.ClearCompletedJobs)

        val state = awaitState { it.jobs.size == 2 }
        assertEquals(setOf(failed, queued), state.jobs.map { it.id }.toSet())
        assertNull(fixture.repository.getJob(completed))
        awaitDeleted(completedAudio)
        assertTrue(failedAudio.isFile)
        assertTrue(queuedAudio.isFile)
    }

    @Test
    fun cancelJob_whileItSummarizes_keepsTheTranscriptAndFinishesTheFile() = runBlocking {
        val historyId = insertHistory("Transcript")
        val jobId = fixture.db.transcriptionJobDao().insert(
            job(JOB_STATUS_RUNNING).copy(historyId = historyId, isRunning = true, executionOwnerId = "owner"),
        ).toInt()
        val claim = checkNotNull(fixture.summaries.claimAutomatic(jobId, "owner", "attempt"))
        awaitState { state -> state.jobs.any { it.id == jobId && it.isSummarizing } }

        dispatch(MainMsg.CancelJob(jobId))

        awaitState { state ->
            state.jobs.any { it.id == jobId && it.status == JOB_STATUS_COMPLETED && !it.isSummarizing && !it.isRunning }
        }
        assertTrue(!fixture.summaries.succeed(claim, "Late", "GEMINI_FLASH", "model"))
        assertEquals("Transcript", viewModel.loadText(historyId, HistoryContentField.TRANSCRIPT))
    }

    @Test
    fun providerSummary_followsSettings() = runBlocking<Unit> {
        settings.manager.saveProvider(TranscriptionProvider.GEMINI_CUSTOM)
        settings.manager.saveTranscriptionCustomGeminiModelName("gemini-transcriber")
        settings.manager.saveSummarizerProvider(TranscriptionProvider.GEMINI_PRO)
        val expected = ProviderSummary(
            transcriptionProvider = TranscriptionProvider.GEMINI_CUSTOM,
            transcriptionCustomModelName = "gemini-transcriber",
            summarizerProvider = TranscriptionProvider.GEMINI_PRO,
            summarizerCustomModelName = "",
        )
        awaitState { it.providerSummary == expected }
    }

    private suspend fun dispatch(msg: MainMsg) = withContext(Dispatchers.Main) { viewModel.dispatch(msg) }

    private suspend fun awaitState(predicate: (MainUiState) -> Boolean): MainUiState =
        withTimeout(TIMEOUT_MILLIS) { viewModel.uiState.first(predicate) }

    private suspend fun awaitEvent(): Int = withTimeout(TIMEOUT_MILLIS) { viewModel.events.first() }

    private suspend fun insertJob(
        status: String,
        stagedFile: File? = null,
        displayName: String = "audio.wav",
        historyId: Int? = null,
    ): Int = fixture.db.transcriptionJobDao().insert(
        job(status).copy(
            displayName = displayName,
            stagedFilePath = stagedFile?.absolutePath,
            historyId = historyId,
            error = if (status == JOB_STATUS_ERROR) StoredMessages.encode(UserMessage(R.string.retry)) else null,
            finishedAt = if (status == JOB_STATUS_QUEUED) 0 else System.currentTimeMillis(),
        ),
    ).toInt()

    private suspend fun insertHistory(text: String): Int =
        fixture.history.insert(TranscriptionHistory(text = text, language = "en", displayName = "audio.wav"))

    private fun job(status: String) = TranscriptionJob(
        uri = "content://test/audio.wav",
        displayName = "audio.wav",
        status = status,
    )

    private fun sourceAudio(): File = File.createTempFile("main-vm-source-", ".wav", context.cacheDir).apply {
        writeBytes(ByteArray(1_024) { 7 })
        testFiles += this
    }

    private fun stagedAudio(): File = File.createTempFile("main-vm-staged-", ".wav", stagedDirectory.apply { mkdirs() })
        .apply {
            writeBytes(ByteArray(1_024) { 7 })
            testFiles += this
        }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
