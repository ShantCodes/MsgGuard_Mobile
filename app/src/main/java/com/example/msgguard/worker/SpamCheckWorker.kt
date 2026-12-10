package com.example.msgguard.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.msgguard.data.local.MessageClassificationStore
import com.example.msgguard.data.local.SmsHistoryStore
import com.example.msgguard.data.local.SystemSmsStore
import com.example.msgguard.data.local.StoredSms
import com.example.msgguard.data.repository.SmsRepositoryImpl
import com.example.msgguard.domain.usecase.IdentifySpamUseCase
import com.example.msgguard.domain.usecase.SmsMessage
import com.example.msgguard.notifications.SmsNotifier
import com.example.msgguard.sms.InboxEvents
import com.example.msgguard.sms.SmsAddresses

class SpamCheckWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val content = inputData.getString(KEY_CONTENT) ?: return Result.success()
        val sender = inputData.getString(KEY_SENDER).orEmpty()
        val notifyUser = inputData.getBoolean(KEY_NOTIFY, true)
        val history = SmsHistoryStore(applicationContext)
        if (alreadyClassified(history.load(), sender, content)) return Result.success()

        val result = IdentifySpamUseCase(SmsRepositoryImpl(applicationContext)).execute(
            SmsMessage(id = "temp_id", content = content, sender = sender)
        )
        result.onSuccess { spamResult ->
            history.save(sender, content, spamResult.isSpam)
            runCatching {
                SystemSmsStore(applicationContext).findLatestMessage(sender, content)?.let { message ->
                    MessageClassificationStore(applicationContext).save(
                        message.id, sender, content, spamResult.isSpam, message.date
                    )
                }
            }
            val manuallyMarkedAdvertisement = history.manualClassifications()[
                history.manualLabelKey(sender)
            ] == true
            if (notifyUser && !spamResult.isSpam && !manuallyMarkedAdvertisement) {
                SmsNotifier(applicationContext).notify(sender, content)
            }
        }.onFailure { error ->
            // Unknown classification must never trigger a notification. Wait until
            // the message is successfully classified as safe before notifying.
            history.save(sender, content, null, error.message ?: error.javaClass.simpleName)
        }
        InboxEvents.publish(applicationContext)
        return Result.success()
    }

    private fun alreadyClassified(history: List<StoredSms>, sender: String, content: String): Boolean =
        history.any {
            it.content.trim() == content.trim() && SmsAddresses.same(applicationContext, it.sender, sender)
        }

    companion object {
        const val KEY_CONTENT = "message_content"
        const val KEY_SENDER = "message_sender"
        const val KEY_NOTIFY = "notify_user"
    }
}
