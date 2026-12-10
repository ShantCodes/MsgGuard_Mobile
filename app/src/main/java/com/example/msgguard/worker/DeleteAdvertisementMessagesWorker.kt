package com.example.msgguard.worker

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
import com.example.msgguard.sms.InboxEvents

class DeleteAdvertisementMessagesWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (android.provider.Telephony.Sms.getDefaultSmsPackage(applicationContext) != applicationContext.packageName) {
            return Result.failure()
        }
        val ids = runCatching { MessageClassificationStore(applicationContext).advertisementIds() }
            .getOrElse { return Result.failure() }
        val store = SystemSmsStore(applicationContext)
        var deleted = 0
        val total = ids.size
        setForeground(foregroundInfo(0, total))
        setProgress(workDataOf(KEY_DELETED to 0, KEY_TOTAL to total, KEY_PERCENT to if (total == 0) 100 else 0))

        ids.chunked(DELETE_BATCH_SIZE).forEach { batch ->
            if (isStopped) return Result.success()
            deleted += store.deleteMessages(batch)
            val percent = if (total == 0) 100 else (deleted * 100 / total).coerceAtMost(100)
            setProgress(workDataOf(KEY_DELETED to deleted, KEY_TOTAL to total, KEY_PERCENT to percent))
            setForeground(foregroundInfo(deleted, total))
        }

        InboxEvents.publish(applicationContext)
        return Result.success(workDataOf(KEY_DELETED to deleted, KEY_TOTAL to total, KEY_PERCENT to 100))
    }

    private fun foregroundInfo(deleted: Int, total: Int): ForegroundInfo {
        createChannel()
        val percent = if (total == 0) 100 else (deleted * 100 / total).coerceAtMost(100)
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_msgguard_notification)
            .setContentTitle("Deleting advertisement messages")
            .setContentText("$deleted of $total messages deleted")
            .setProgress(100, percent, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        applicationContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Background tasks", NotificationManager.IMPORTANCE_LOW)
            )
    }

    companion object {
        const val WORK_NAME = "delete-advertisement-messages"
        const val KEY_DELETED = "deleted"
        const val KEY_TOTAL = "total"
        const val KEY_PERCENT = "percent"
        private const val CHANNEL_ID = "background_tasks"
        private const val NOTIFICATION_ID = 4202
        private const val DELETE_BATCH_SIZE = 200
    }
}
