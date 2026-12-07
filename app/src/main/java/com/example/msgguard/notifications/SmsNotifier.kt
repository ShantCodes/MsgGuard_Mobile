package com.example.msgguard.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.widget.RemoteViews
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationCompat.DecoratedCustomViewStyle
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.app.TaskStackBuilder
import com.example.msgguard.R
import com.example.msgguard.data.local.ContactDirectory
import com.example.msgguard.receiver.NotificationReplyReceiver
import com.example.msgguard.sms.ActiveThread
import com.example.msgguard.sms.SmsAddresses
import com.example.msgguard.ui.activities.ConversationActivity

/** Posts concise message and reaction notifications for conversations not currently open. */
class SmsNotifier(private val context: Context) {
    fun notify(sender: String, content: String) {
        if (ActiveThread.matches(context, sender)) return
        val name = ContactDirectory(context).nameFor(sender).ifBlank { "New message" }
        post(notificationId(sender), name, content, sender)
    }

    fun notifyReaction(sender: String, emoji: String) {
        if (ActiveThread.matches(context, sender)) return
        val name = ContactDirectory(context).nameFor(sender).ifBlank { "New reaction" }
        post(notificationId(sender), name, emoji, sender)
    }

    fun notifySendFailed(recipient: String, reason: String) {
        val name = recipient.ifBlank { "Unknown recipient" }
        val title = ContactDirectory(context).nameFor(name).ifBlank { name }
        val notification = baseBuilder("Couldn't send", reason)
            .setContentIntent(openConversation(name))
            .build()
        deliver(failureId(name), notification)
    }

    fun cancel(sender: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(sender))
    }

    private fun post(id: Int, title: String, content: String, sender: String) {
        // BigTextStyle keeps the expanded view focused on this notification's new event.
        // The system's expand affordance expands the text; tapping the notification opens the chat.
        val compactView = RemoteViews(context.packageName, R.layout.notification_compact).apply {
            setTextViewText(R.id.notification_title, title)
            setTextViewText(R.id.notification_text, content)
            setOnClickPendingIntent(R.id.notification_read, readPendingIntent(sender, id))
            setOnClickPendingIntent(R.id.notification_reply, openReplyComposer(sender, id))
        }
        val expandedView = RemoteViews(context.packageName, R.layout.notification_expanded).apply {
            setTextViewText(R.id.notification_title, title)
            setTextViewText(R.id.notification_text, content)
        }
        val notification = baseBuilder(title, content)
            .setStyle(DecoratedCustomViewStyle())
            .setCustomContentView(compactView)
            .setCustomBigContentView(expandedView)
            .setCustomHeadsUpContentView(compactView)
            .setContentIntent(openConversation(sender))
            .addAction(readAction(sender, id))
            .addAction(replyAction(sender, id))
            .build()
        deliver(id, notification)
    }

    private fun baseBuilder(title: String, content: String): NotificationCompat.Builder {
        createChannel()
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_msgguard_notification)
            .setContentTitle(title)
            .setContentText(content)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setColor(0xFF0B57D0.toInt())
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
    }

    private fun openConversation(sender: String): PendingIntent {
        val conversation = Intent(context, ConversationActivity::class.java)
            .putExtra(SmsAddresses.EXTRA_ADDRESS, sender)
        return TaskStackBuilder.create(context)
            .addNextIntentWithParentStack(conversation)
            .getPendingIntent(notificationId(sender), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            ?: PendingIntent.getActivity(
                context,
                notificationId(sender),
                conversation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }

    private fun readPendingIntent(sender: String, notificationId: Int): PendingIntent {
        val readIntent = Intent(context, NotificationReplyReceiver::class.java).apply {
            action = NotificationReplyReceiver.ACTION_MARK_READ
            data = Uri.parse("msgguard://read").buildUpon().appendPath(sender).build()
        }
        return PendingIntent.getBroadcast(
            context,
            notificationId xor READ_SALT,
            readIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun readAction(sender: String, notificationId: Int): NotificationCompat.Action =
        NotificationCompat.Action.Builder(
            R.drawable.ic_msgguard_notification,
            "Read",
            readPendingIntent(sender, notificationId)
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

    private fun openReplyComposer(sender: String, notificationId: Int): PendingIntent {
        val intent = Intent(context, ConversationActivity::class.java).apply {
            putExtra(SmsAddresses.EXTRA_ADDRESS, sender)
            putExtra(ConversationActivity.EXTRA_FOCUS_COMPOSER, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            context,
            notificationId xor REPLY_COMPOSER_SALT,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun replyAction(sender: String, notificationId: Int): NotificationCompat.Action {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val replyIntent = Intent(context, NotificationReplyReceiver::class.java).apply {
            action = NotificationReplyReceiver.ACTION_REPLY
            data = Uri.parse("msgguard://reply").buildUpon().appendPath(sender).build()
        }
        val pending = PendingIntent.getBroadcast(context, notificationId xor REPLY_SALT, replyIntent, flags)
        val input = RemoteInput.Builder(NotificationReplyReceiver.KEY_REPLY).setLabel("Reply").build()
        return NotificationCompat.Action.Builder(R.drawable.ic_msgguard_notification, "Reply", pending)
            .addRemoteInput(input)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
    }

    private fun deliver(id: Int, notification: android.app.Notification) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        runCatching { manager.notify(id, notification) }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Text messages received by MsgGuard"
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notificationId(sender: String): Int = SmsAddresses.key(sender).hashCode() and 0x7FFFFFFF

    private fun failureId(sender: String): Int = notificationId(sender) xor 0x5A5A5A5A

    private companion object {
        const val CHANNEL_ID = "messages"
        const val READ_SALT = 0x00A10
        const val REPLY_SALT = 0x00A11
        const val REPLY_COMPOSER_SALT = 0x00A12
    }
}
