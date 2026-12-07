package com.example.msgguard.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.example.msgguard.data.local.SmsGateway
import com.example.msgguard.data.local.SystemSmsStore
import com.example.msgguard.notifications.SmsNotifier
import com.example.msgguard.sms.InboxEvents

/** Handles notification actions: mark a conversation read or send an inline reply. */
class NotificationReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val recipient = intent.data?.lastPathSegment.orEmpty()
        if (recipient.isBlank()) return

        val appContext = context.applicationContext
        if (intent.action == ACTION_MARK_READ) {
            runCatching { SystemSmsStore(appContext).markConversationRead(recipient) }
            SmsNotifier(appContext).cancel(recipient)
            InboxEvents.publish(appContext)
            return
        }

        if (intent.action != ACTION_REPLY) return
        val message = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_REPLY)
            ?.toString()
            .orEmpty()
        if (message.isBlank()) return

        SmsGateway(appContext).send(recipient, message)
            .onSuccess {
                runCatching { SystemSmsStore(appContext).markConversationRead(recipient) }
                SmsNotifier(appContext).cancel(recipient)
                InboxEvents.publish(appContext)
            }
            .onFailure {
                SmsNotifier(appContext).notifySendFailed(recipient, it.message ?: "The reply could not be sent.")
            }
    }

    companion object {
        const val ACTION_REPLY = "com.example.msgguard.action.REPLY"
        const val ACTION_MARK_READ = "com.example.msgguard.action.MARK_READ"
        const val KEY_REPLY = "reply_text"
    }
}
