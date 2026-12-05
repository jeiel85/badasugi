package com.jeiel85.badasugi.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.jeiel85.badasugi.engine.WhisperModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

/** WorkManager 작업 걸기 · 끄기를 한곳에. 작업 이름이 곧 "같은 일을 두 번 걸지 않는다"의 기준이다 */
class Jobs(context: Context) {
    private val wm = WorkManager.getInstance(context)
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun transcribe(recordingId: String) {
        val req = OneTimeWorkRequestBuilder<TranscribeWorker>()
            .setInputData(workDataOf(KEY_ID to recordingId))
            .addTag(TAG_RECORDING + recordingId)
            .build()
        wm.enqueueUniqueWork(transcribeName(recordingId), ExistingWorkPolicy.KEEP, req)
    }

    fun upload(recordingId: String) {
        val req = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(KEY_ID to recordingId))
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG_RECORDING + recordingId)
            .build()
        wm.enqueueUniqueWork(uploadName(recordingId), ExistingWorkPolicy.KEEP, req)
    }

    /** PC 에서 받아 적는 중인 녹음이 있으면, 끝날 때까지 가끔 들여다본다 */
    fun syncPc(restart: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<PcSyncWorker>()
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .build()
        wm.enqueueUniqueWork(SYNC, if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    fun cancelFor(recordingId: String) {
        wm.cancelUniqueWork(transcribeName(recordingId))
        wm.cancelUniqueWork(uploadName(recordingId))
    }

    fun downloadModel(model: WhisperModel) {
        val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(KEY_MODEL to model.id))
            .setConstraints(network)
            .build()
        wm.enqueueUniqueWork(modelName(model), ExistingWorkPolicy.KEEP, req)
    }

    fun cancelModel(model: WhisperModel) = wm.cancelUniqueWork(modelName(model))

    fun modelWork(model: WhisperModel): Flow<WorkInfo?> =
        wm.getWorkInfosForUniqueWorkFlow(modelName(model)).map { list -> list.lastOrNull() }

    companion object {
        const val KEY_ID = "id"
        const val KEY_MODEL = "model"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"
        const val TAG_RECORDING = "recording:"
        private const val SYNC = "pc-sync"

        fun transcribeName(id: String) = "transcribe-$id"
        fun uploadName(id: String) = "upload-$id"
        fun modelName(m: WhisperModel) = "model-${m.id}"
    }
}
