package com.example.msgguard.sms

import android.content.Context
import com.example.msgguard.data.local.SmsGateway
import com.example.msgguard.data.local.SmsRecord
import com.example.msgguard.data.local.SystemSmsStore

/**
 * Handles the legacy SMS text representation used when an iPhone Tapback
 * is sent to a phone that does not share an RCS/iMessage reaction channel.
 */
object SmsReactionStore {
    private const val PREFERENCES = "sms_reactions"
    private val reactionPattern = Regex(
        """^(Liked|Loved|Disliked|Laughed at|Emphasized|Questioned)\s+["“](.*)["”]$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private data class ParsedReaction(val emoji: String, val quotedMessage: String)

    /**
     * Returns true only when the SMS is confidently recognized and matched
     * to an outgoing message in this conversation. Unmatched text is kept as SMS.
     */
    fun consumeIncoming(context: Context, sender: String, body: String): Boolean {
        val parsed = parse(body) ?: return false
        val original = runCatching {
            SystemSmsStore(context.applicationContext)
                .loadConversation(sender)
                .asSequence()
                .filter { message ->
                    if (!message.isOutgoing()) return@filter false
                    val originalBody = normalize(message.body)
                    val quotedBody = normalize(parsed.quotedMessage)
                    originalBody == quotedBody || (quotedBody.length >= 30 && originalBody.startsWith(quotedBody))
                }
                .maxByOrNull { it.date }
        }.getOrNull() ?: return false

        setReaction(context, original.id, parsed.emoji)
        return true
    }

    fun reactionFor(context: Context, messageId: Long): String? =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString("message_$messageId", null)

    fun sendFallback(
        context: Context,
        destination: String,
        message: SmsRecord,
        emoji: String
    ): Result<Unit> {
        val verb = when (emoji) {
            "👍" -> "Liked"
            "❤️" -> "Loved"
            "👎" -> "Disliked"
            "😂" -> "Laughed at"
            "‼️" -> "Emphasized"
            "❓" -> "Questioned"
            else -> return Result.failure(IllegalArgumentException("Unsupported reaction."))
        }
        // This is the legacy SMS wording used by iPhone-to-SMS Tapbacks.
        // An iPhone may still display it as ordinary text; SMS has no native reaction payload.
        val fallback = "$verb “${message.body}”"
        return SmsGateway(context.applicationContext).sendTransient(destination, fallback).onSuccess {
            setReaction(context, message.id, emoji)
        }
    }

    private fun setReaction(context: Context, messageId: Long, emoji: String) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString("message_$messageId", emoji)
            .apply()
    }

    private fun parse(body: String): ParsedReaction? {
        val match = reactionPattern.matchEntire(body.trim()) ?: return null
        val emoji = when (match.groupValues[1].lowercase()) {
            "liked" -> "👍"
            "loved" -> "❤️"
            "disliked" -> "👎"
            "laughed at" -> "😂"
            "emphasized" -> "‼️"
            "questioned" -> "❓"
            else -> return null
        }
        val quoted = match.groupValues[2].trim()
        if (quoted.isBlank()) return null
        return ParsedReaction(emoji, quoted)
    }

    private fun normalize(value: String): String =
        value.trim().replace('“', '"').replace('”', '"').replace('’', '\'')
}
