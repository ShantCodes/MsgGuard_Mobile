package com.example.msgguard.worker

import android.Manifest
import android.content.pm.PackageManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.msgguard.R
import com.example.msgguard.data.local.MessageClassificationStore
import com.example.msgguard.data.local.SystemSmsStore
import com.example.msgguard.data.repository.SmsRepositoryImpl
import com.example.msgguard.domain.usecase.IdentifySpamUseCase
import com.example.msgguard.domain.usecase.SmsMessage
import com.example.msgguard.sms.InboxEvents

class FullClassificationWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (applicationContext.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return Result.failure()
        }
        val messages = runCatching {
            SystemSmsStore(applicationContext).loadAllIncomingMessages()
        }.getOrElse { return Result.retry() }

        val total = messages.size
        setForeground(foregroundInfo(0, total))
        setProgress(workDataOf(KEY_PROCESSED to 0, KEY_TOTAL to total, KEY_PERCENT to if (total == 0) 100 else 0))

        val classifications = MessageClassificationStore(applicationContext)
        val useCase = IdentifySpamUseCase(SmsRepositoryImpl(applicationContext))
        var processed = 0
        var failures = 0

        for (message in messages) {
            if (isStopped) return Result.success()
            if (runAttemptCount == 0 || !classifications.isClassified(message.id)) {
                val result = useCase.execute(SmsMessage(message.id.toString(), message.body, message.address))
                result.onSuccess { spam ->
                    classifications.save(message.id, message.address, message.body, spam.isSpam, message.date)
                }.onFailure {
                    failures++
                }
            }

            processed++
            if (processed % UPDATE_INTERVAL == 0 || processed == total) {
                val percent = if (total == 0) 100 else processed * 100 / total
                setProgress(workDataOf(KEY_PROCESSED to processed, KEY_TOTAL to total, KEY_PERCENT to percent))
                setForeground(foregroundInfo(processed, total))
            }
        }

        InboxEvents.publish(applicationContext)
        if (failures > 0) return if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        return Result.success(workDataOf(KEY_PROCESSED to processed, KEY_TOTAL to total, KEY_PERCENT to 100))
    }

    private fun foregroundInfo(processed: Int, total: Int): ForegroundInfo {
        createChannel()
        val percent = if (total == 0) 100 else processed * 100 / total
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_msgguard_notification)
            .setContentTitle("MsgGuard is classifying messages")
            .setContentText("$processed of $total messages checked")
            .setProgress(100, percent, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Background tasks", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of MsgGuard background tasks"
            }
        )
    }

    companion object {
        const val WORK_NAME = "classify-all-messages"
        const val KEY_PROCESSED = "processed"
        const val KEY_TOTAL = "total"
        const val KEY_PERCENT = "percent"
        private const val CHANNEL_ID = "background_tasks"
        private const val NOTIFICATION_ID = 4201
        private const val UPDATE_INTERVAL = 5
        private const val MAX_RETRIES = 2
    }
}
