package com.example.msgguard.ui.activities

import com.example.msgguard.R

import androidx.appcompat.app.AppCompatActivity
import android.animation.Animator
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.widget.Toast
import com.example.msgguard.ui.animation.DustDeleteAnimator
import com.example.msgguard.data.local.ContactDirectory
import com.example.msgguard.data.local.ContactEntry
import com.example.msgguard.data.local.SmsGateway
import com.example.msgguard.data.local.SmsRecord
import com.example.msgguard.data.local.SystemSmsStore
import com.example.msgguard.notifications.SmsNotifier
import com.example.msgguard.sms.ActiveThread
import com.example.msgguard.sms.DefaultSmsRole
import com.example.msgguard.sms.InboxEvents
import com.example.msgguard.sms.SmsAddresses
import com.example.msgguard.sms.SmsReactionStore
import com.example.msgguard.sms.SmsDatabase
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.LottieDrawable
import com.airbnb.lottie.RenderMode
import java.text.DateFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class MessageViewHolder(
    itemView: View,
    val bubble: LinearLayout?,
    val surface: LinearLayout?,
    val body: TextView?,
    val linkPreview: LinearLayout?,
    val time: TextView?,
    val reaction: FrameLayout?,
    val reactionText: TextView?,
    val reactionAnimation: LottieAnimationView?
) : RecyclerView.ViewHolder(itemView)


private class LaughingHaBurstView(context: Context) : View(context) {
    private data class Ha(
        val text: String,
        val x: Float,
        val y: Float,
        val size: Float,
        val rotation: Float,
        val color: Int,
        val delay: Float
    )

    private val items = listOf(
        Ha("HA", 0.19f, 0.25f, 0.105f, -22f, Color.rgb(255, 211, 56), 0.00f),
        Ha("ha", 0.79f, 0.36f, 0.085f, 18f, Color.WHITE, 0.08f),
        Ha("HA!", 0.31f, 0.57f, 0.12f, -12f, Color.rgb(255, 145, 65), 0.16f),
        Ha("ha", 0.76f, 0.72f, 0.09f, 25f, Color.rgb(123, 205, 255), 0.24f),
        Ha("HA", 0.16f, 0.79f, 0.075f, -28f, Color.rgb(255, 166, 205), 0.32f),
        Ha("ha!", 0.62f, 0.19f, 0.10f, 12f, Color.rgb(190, 160, 255), 0.12f),
        Ha("HA", 0.88f, 0.55f, 0.08f, -8f, Color.rgb(160, 235, 140), 0.28f)
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setShadowLayer(5f, 0f, 2f, Color.argb(110, 0, 0, 0))
    }
    private var progress = 0f
    private var animator: ValueAnimator? = null

    fun start(onFinished: () -> Unit) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1450L
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) {
                        animator = null
                        onFinished()
                    }
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        items.forEach { item ->
            val local = ((progress - item.delay) / (1f - item.delay)).coerceIn(0f, 1f)
            if (local <= 0f) return@forEach
            val eased = 1f - (1f - local) * (1f - local)
            val alpha = (255f * (local / 0.12f).coerceIn(0f, 1f) *
                ((1f - local) / 0.22f).coerceIn(0f, 1f)).toInt()
            if (alpha <= 0) return@forEach
            val centerX = w * 0.5f
            val centerY = h * 0.5f
            val x = centerX + (w * item.x - centerX) * eased
            val y = centerY + (h * item.y - centerY) * eased
            val scale = 0.55f + 0.55f * eased
            paint.color = item.color
            paint.alpha = alpha
            paint.textSize = h * item.size * scale
            canvas.save()
            canvas.rotate(item.rotation * eased, x, y)
            canvas.drawText(item.text, x, y, paint)
            canvas.restore()
        }
        paint.alpha = 255
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}

/** Thread detail and compose screen, styled to match the MsgGuard inbox. */
class ConversationActivity : AppCompatActivity() {
    private var recipient: String = ""
    private lateinit var titleView: TextView
    private lateinit var headerView: LinearLayout
    private lateinit var selectionToolbar: LinearLayout
    private var selectedMessage: SmsRecord? = null
    private var pendingReactionAnimationMessageId: Long? = null
    private lateinit var screenContent: LinearLayout
    private lateinit var overlayLayer: FrameLayout
    private var focusImage: ImageView? = null
    private var focusBitmap: Bitmap? = null
    private var selectedAnchor: View? = null
    private var focusStartX = 0f
    private var focusStartY = 0f
    private lateinit var transcript: RecyclerView
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var messageAdapter: MessageAdapter
    private lateinit var recipientInput: EditText
    private lateinit var contactResults: LinearLayout
    private lateinit var composer: EditText
    private var stickToBottom = true
    private var sendInFlight = false
    private var watching = false
    private var renderedRecipient: String? = null
    private val loadedMessages = mutableListOf<SmsRecord>()
    private var hasMoreOlderMessages = true
    private var loadingOlderMessages = false
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var conversationGeneration = 0
    private var contactSearchGeneration = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable { refreshMessages() }
    private val dark: Boolean
        get() {
            val preferences = getSharedPreferences("ui_preferences", MODE_PRIVATE)
            return when (preferences.getString("theme_mode", null)) {
                "dark" -> true
                "light" -> false
                else -> {
                    if (!preferences.contains("theme_mode") && preferences.contains("dark_mode")) {
                        preferences.getBoolean("dark_mode", false)
                    } else {
                        (resources.configuration.uiMode and
                            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                            android.content.res.Configuration.UI_MODE_NIGHT_YES
                    }
                }
            }
        }
    private val colors by lazy { ConversationColors(dark) }
    private val smsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) = scheduleRefresh()
    }
    private val inboxReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = scheduleRefresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recipient = savedInstanceState?.getString(STATE_ADDRESS) ?: SmsAddresses.fromIntent(intent)
        buildScreen()
        if (savedInstanceState != null) {
            if (recipient.isBlank()) recipientInput.setText(savedInstanceState.getString(STATE_RECIPIENT).orEmpty())
            composer.setText(savedInstanceState.getString(STATE_DRAFT).orEmpty())
        } else {
            val body = SmsAddresses.bodyFromIntent(intent)
            if (body.isNotBlank()) composer.setText(body)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recipient = SmsAddresses.fromIntent(intent)
        val body = SmsAddresses.bodyFromIntent(intent)
        if (body.isNotBlank() && ::composer.isInitialized && composer.text.isNullOrBlank()) composer.setText(body)
        showCurrentThread()
    }

    override fun onStart() {
        super.onStart()
        if (!watching) {
            SmsDatabase.register(this, smsObserver)
            InboxEvents.register(this, inboxReceiver)
            watching = true
        }
    }

    override fun onResume() {
        super.onResume()
        showCurrentThread()
    }

    override fun onPause() {
        val open = ActiveThread.address
        if (open != null && (recipient.isBlank() || SmsAddresses.same(this, open, recipient))) {
            ActiveThread.address = null
        }
        super.onPause()
    }

    override fun onStop() {
        if (watching) {
            SmsDatabase.unregister(this, smsObserver)
            runCatching { unregisterReceiver(inboxReceiver) }
            watching = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(refreshRunnable)
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ADDRESS, recipient)
        if (::recipientInput.isInitialized) outState.putString(STATE_RECIPIENT, recipientInput.text.toString())
        if (::composer.isInitialized) outState.putString(STATE_DRAFT, composer.text.toString())
    }

    private fun showCurrentThread() {
        ActiveThread.address = recipient.takeIf { it.isNotBlank() }
        if (recipient.isNotBlank()) SmsNotifier(this).cancel(recipient)
        if (::messageAdapter.isInitialized) refreshMessages()
    }

    private fun scheduleRefresh() {
        if (isFinishing) return
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.postDelayed(refreshRunnable, 120)
    }

    private fun buildScreen() {
        configureSystemBars()
        val screen = FrameLayout(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            setBackgroundColor(colors.background)
        }
        screenContent = root
        headerView = createHeader()
        selectionToolbar = createSelectionToolbar().apply { visibility = View.GONE }
        root.addView(headerView)
        root.addView(selectionToolbar)
        recipientInput = EditText(this).apply {
            hint = "Search contacts or enter a number"
            setText(recipient)
            textSize = 16f
            setTextColor(colors.text)
            setHintTextColor(colors.muted)
            inputType = InputType.TYPE_CLASS_TEXT
            background = rounded(colors.surfaceVariant, 16)
            setPadding(dp(16), 0, dp(16), 0)
            isSingleLine = true
            visibility = if (recipient.isBlank()) View.VISIBLE else View.GONE
        }
        root.addView(recipientInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(16) })
        contactResults = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(contactResults, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        recipientInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(value: Editable?) = searchContacts(value?.toString().orEmpty())
        })
        layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        messageAdapter = MessageAdapter()
        transcript = RecyclerView(this).apply {
            layoutManager = this@ConversationActivity.layoutManager
            adapter = messageAdapter
            clipToPadding = false
            setPadding(0, dp(18), dp(4), dp(10))
            itemAnimator = null
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    stickToBottom = !recyclerView.canScrollVertically(1)
                    val firstVisible = this@ConversationActivity.layoutManager.findFirstVisibleItemPosition()
                    if (dy < 0 && firstVisible in 0..2 &&
                        renderedRecipient == recipient && loadedMessages.isNotEmpty() &&
                        hasMoreOlderMessages && !loadingOlderMessages
                    ) loadOlderMessages()
                }
            })
        }
        root.addView(transcript, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(createComposer(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        screen.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        overlayLayer = FrameLayout(this).apply { visibility = View.INVISIBLE }
        screen.addView(overlayLayer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setContentView(screen)
    }

    private fun createHeader() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
        addView(ImageButton(this@ConversationActivity).apply {
            contentDescription = "Back"
            setImageDrawable(iosIcon("back", colors.text))
            background = rounded(colors.surfaceVariant, 20)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        titleView = TextView(this@ConversationActivity).apply {
            text = headerTitle()
            textSize = 20f
            setTextColor(colors.text)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(14), 0, 0, 0)
        }
        addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun createSelectionToolbar() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(colors.surface, 18, colors.outline)
        setPadding(dp(6), dp(3), dp(6), dp(3))
        addView(toolbarAction("Copy") {
            selectedMessage?.let { message ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("SMS", message.body))
                Toast.makeText(this@ConversationActivity, "Message copied", Toast.LENGTH_SHORT).show()
            }
            clearMessageSelection()
        })
        addView(toolbarAction("Delete") {
            if (selectedMessage != null) showMessageDeleteConfirmation()
        })
    }

    private fun showMessageDeleteConfirmation() {
        selectionToolbar.removeAllViews()
        selectionToolbar.addView(toolbarAction("Cancel") {
            selectedMessage?.let {
                selectionToolbar.removeAllViews()
                selectionToolbar.addView(toolbarAction("Copy") {
                    getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("SMS", it.body))
                    Toast.makeText(this@ConversationActivity, "Message copied", Toast.LENGTH_SHORT).show()
                    clearMessageSelection()
                })
                selectionToolbar.addView(toolbarAction("Delete") { showMessageDeleteConfirmation() })
            }
        })
        selectionToolbar.addView(TextView(this).apply {
            text = "Delete message"
            textSize = 14f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = rounded(Color.rgb(211, 47, 47), 14)
            setOnClickListener { selectedMessage?.let(::performMessageDelete) }
        })
        selectionToolbar.animate().cancel()
        selectionToolbar.animate().scaleX(1.03f).scaleY(1.03f).setDuration(120)
            .withEndAction {
                selectionToolbar.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }.start()
    }

    private fun performMessageDelete(message: SmsRecord) {
        val visualTarget = focusImage ?: selectedAnchor
        val deleteAfterAnimation: (restoreTarget: () -> Unit) -> Unit = { restoreTarget ->
            uiScope.launch {
                val removed = withContext(Dispatchers.IO) {
                    runCatching { SystemSmsStore(this@ConversationActivity).deleteMessage(message.id) }
                        .getOrDefault(false)
                }
                if (!removed) {
                    restoreTarget()
                    Toast.makeText(
                        this@ConversationActivity,
                        "MsgGuard needs to be the default SMS app to delete messages.",
                        Toast.LENGTH_LONG
                    ).show()
                    showMessageDeleteConfirmation()
                } else {
                    finishMessageFocus()
                    loadedMessages.removeAll { it.id == message.id }
                    messageAdapter.submitMessages(loadedMessages.toList())
                }
            }
        }
        if (visualTarget != null) DustDeleteAnimator.play(visualTarget, deleteAfterAnimation)
        else deleteAfterAnimation {}
    }

    private fun toolbarAction(label: String, action: () -> Unit) =
        TextView(this).apply {
            text = label
            textSize = 14f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(colors.brand)
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { action() }
        }

    private fun createComposer() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colors.surface, 24, colors.outline)
        setPadding(dp(14), dp(5), dp(6), dp(5))
        composer = EditText(this@ConversationActivity).apply {
            hint = "Text message"
            textSize = 16f
            setTextColor(colors.text)
            setHintTextColor(colors.muted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            background = null
            maxLines = 4
        }
        addView(composer, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(ImageButton(this@ConversationActivity).apply {
            contentDescription = "Send message"
            setImageResource(android.R.drawable.ic_menu_send)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            background = rounded(colors.brand, 20)
            setOnClickListener { sendMessage() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
    }

   private fun refreshMessages() {
    if (!::messageAdapter.isInitialized) return

    val requestedRecipient = recipient
    val generation = ++conversationGeneration

    recipientInput.visibility = if (recipient.isBlank()) View.VISIBLE else View.GONE
    titleView.text = headerTitle()

    if (requestedRecipient.isBlank()) {
        renderedRecipient = null
        loadedMessages.clear()
        hasMoreOlderMessages = false
        loadingOlderMessages = false
        messageAdapter.setEmptyText("Add a phone number to start a conversation.")
        messageAdapter.submitMessages(emptyList())
        return
    }

    val initialLoad = renderedRecipient != requestedRecipient
    val followTail = initialLoad || stickToBottom

    if (initialLoad) {
        messageAdapter.resetReactionAnimationBaseline()
        loadedMessages.clear()
        hasMoreOlderMessages = true
        loadingOlderMessages = false
        messageAdapter.setEmptyText("")
        messageAdapter.submitMessages(emptyList())
    }

    uiScope.launch(Dispatchers.IO) {
        val store = SystemSmsStore(this@ConversationActivity)

        runCatching { store.markConversationRead(requestedRecipient) }

        val latest = runCatching {
            SmsReactionStore.filterAndRestore(
                this@ConversationActivity,
                store.loadConversationPage(requestedRecipient, limit = PAGE_SIZE)
            )
        }.getOrElse { emptyList() }

        withContext(Dispatchers.Main) {
            if (
                isFinishing ||
                isDestroyed ||
                generation != conversationGeneration ||
                recipient != requestedRecipient
            ) return@withContext

            if (initialLoad) {
                loadedMessages.clear()
                loadedMessages.addAll(latest)
                hasMoreOlderMessages = latest.size == PAGE_SIZE
                renderedRecipient = requestedRecipient
            } else {
                // Merge new messages and refresh existing rows too. Delivery callbacks
                // update STATUS on the same SMS row, so appending only unknown IDs leaves
                // the visible delivery label stale until the conversation is reopened.
                latest.forEach { latestMessage ->
                    val existingIndex = loadedMessages.indexOfFirst { it.id == latestMessage.id }
                    if (existingIndex >= 0) {
                        loadedMessages[existingIndex] = latestMessage
                    } else {
                        loadedMessages.add(latestMessage)
                    }
                }

                loadedMessages.sortWith(
                    compareBy<SmsRecord> { it.date }.thenBy { it.id }
                )
            }

            messageAdapter.setEmptyText("Start the conversation with a message below.")
            messageAdapter.submitMessages(loadedMessages.toList()) {
                if (followTail && loadedMessages.isNotEmpty()) {
                    transcript.scrollToPosition(messageAdapter.itemCount - 1)
                    stickToBottom = true
                }
            }
        }
    }
    }
    private fun loadOlderMessages() {
    if (
        loadingOlderMessages ||
        !hasMoreOlderMessages ||
        loadedMessages.isEmpty() ||
        recipient.isBlank()
    ) return

    loadingOlderMessages = true

    val requestedRecipient = recipient
    val oldestMessage = loadedMessages.first()
    val generation = conversationGeneration

    uiScope.launch(Dispatchers.IO) {
        val older = runCatching {
            val store = SystemSmsStore(this@ConversationActivity)
            SmsReactionStore.filterAndRestore(
                this@ConversationActivity,
                store.loadConversationPage(
                    address = requestedRecipient,
                    before = oldestMessage,
                    limit = PAGE_SIZE
                )
            )
        }.getOrElse { emptyList() }

        withContext(Dispatchers.Main) {
            loadingOlderMessages = false

            if (
                isFinishing ||
                isDestroyed ||
                generation != conversationGeneration ||
                recipient != requestedRecipient
            ) return@withContext

            if (older.isEmpty()) {
                hasMoreOlderMessages = false
                return@withContext
            }

            val firstVisible = layoutManager.findFirstVisibleItemPosition()
            val firstView = layoutManager.findViewByPosition(firstVisible)
            val topOffset = firstView?.top ?: 0

            val existingIds = loadedMessages.mapTo(mutableSetOf()) { it.id }
            val newMessages = older.filter { it.id !in existingIds }
            if (newMessages.isEmpty()) {
                hasMoreOlderMessages = false
                return@withContext
            }

            loadedMessages.addAll(0, newMessages)
            if (older.size < PAGE_SIZE) hasMoreOlderMessages = false
            messageAdapter.rememberExistingReactions(newMessages)

            messageAdapter.submitMessages(loadedMessages.toList()) {
                val restoredPosition = if (firstVisible == RecyclerView.NO_POSITION) newMessages.size
                    else firstVisible + newMessages.size
                layoutManager.scrollToPositionWithOffset(restoredPosition, topOffset)
            }
        }
    }
}
private inner class MessageAdapter :
        RecyclerView.Adapter<MessageViewHolder>() {

        private var messages: List<SmsRecord> = emptyList()
        private var emptyText = "Start the conversation with a message below."
        private val renderedReactions = mutableMapOf<Long, String?>()
        private var hasReactionBaseline = false
        private var animateReactionChanges = false
        private val pendingThumbsUpAnimations = mutableListOf<Long>()
        private var thumbsUpSequenceRunning = false
        private val pendingHeartAnimations = mutableListOf<Long>()
        private var heartSequenceRunning = false
        private val pendingLaughAnimations = mutableListOf<Long>()
        private var laughSequenceRunning = false

        private fun markThumbsUpAnimationSeen(messageId: Long): Boolean {
            val preferences = getSharedPreferences("reaction_animation_seen", MODE_PRIVATE)
            val seen = preferences.getStringSet("thumbs_up_message_ids", emptySet())
                ?.toMutableSet() ?: mutableSetOf()
            if (!seen.add(messageId.toString())) return false
            preferences.edit().putStringSet("thumbs_up_message_ids", seen).apply()
            return true
        }

        private fun markHeartAnimationSeen(messageId: Long): Boolean {
            val preferences = getSharedPreferences("reaction_animation_seen", MODE_PRIVATE)
            val seen = preferences.getStringSet("heart_message_ids", emptySet())
                ?.toMutableSet() ?: mutableSetOf()
            if (!seen.add(messageId.toString())) return false
            preferences.edit().putStringSet("heart_message_ids", seen).apply()
            return true
        }

        private fun queueThumbsUpAnimation(messageId: Long, force: Boolean = false) {
            if ((force || markThumbsUpAnimationSeen(messageId)) && messageId !in pendingThumbsUpAnimations) {
                pendingThumbsUpAnimations.add(messageId)
            }
            playNextThumbsUpAnimation()
        }

        private fun queueHeartAnimation(messageId: Long, force: Boolean = false) {
            if ((force || markHeartAnimationSeen(messageId)) && messageId !in pendingHeartAnimations) {
                pendingHeartAnimations.add(messageId)
            }
            playNextHeartAnimation()
        }

        private fun markLaughAnimationSeen(messageId: Long): Boolean {
            val preferences = getSharedPreferences("reaction_animation_seen", MODE_PRIVATE)
            val seen = preferences.getStringSet("laugh_message_ids", emptySet())
                ?.toMutableSet() ?: mutableSetOf()
            if (!seen.add(messageId.toString())) return false
            preferences.edit().putStringSet("laugh_message_ids", seen).apply()
            return true
        }

        private fun queueLaughAnimation(messageId: Long, force: Boolean = false) {
            if ((force || markLaughAnimationSeen(messageId)) && messageId !in pendingLaughAnimations) {
                pendingLaughAnimations.add(messageId)
            }
            playNextLaughAnimation()
        }

        private fun playNextHeartAnimation() {
            if (heartSequenceRunning || thumbsUpSequenceRunning || laughSequenceRunning || pendingHeartAnimations.isEmpty()) return
            val messageId = pendingHeartAnimations.removeAt(0)
            val position = messages.indexOfFirst { it.id == messageId }
            if (position == -1) {
                playNextHeartAnimation()
                return
            }
            val holder = transcript.findViewHolderForAdapterPosition(position) as? MessageViewHolder
            val badge = holder?.reaction
            val animation = holder?.reactionAnimation
            val surface = holder?.surface
            if (holder == null || badge == null || animation == null || surface == null || !holder.itemView.isAttachedToWindow) {
                pendingHeartAnimations.add(0, messageId)
                return
            }
            heartSequenceRunning = true
            playHeartSequence(badge, animation, surface) {
                heartSequenceRunning = false
                playNextThumbsUpAnimation()
                playNextHeartAnimation()
                playNextLaughAnimation()
            }
        }

        private fun playNextThumbsUpAnimation() {
            if (thumbsUpSequenceRunning || heartSequenceRunning || laughSequenceRunning || pendingThumbsUpAnimations.isEmpty()) return
            val messageId = pendingThumbsUpAnimations.removeAt(0)
            val position = messages.indexOfFirst { it.id == messageId }
            if (position == -1) {
                playNextThumbsUpAnimation()
                return
            }
            val holder = transcript.findViewHolderForAdapterPosition(position) as? MessageViewHolder
            val badge = holder?.reaction
            val animation = holder?.reactionAnimation
            val surface = holder?.surface
            if (holder == null || badge == null || animation == null || surface == null || !holder.itemView.isAttachedToWindow) {
                // The row may be in the middle of a RecyclerView layout pass. Try again
                // after the next bind rather than marking a detached view as animated.
                pendingThumbsUpAnimations.add(0, messageId)
                return
            }
            thumbsUpSequenceRunning = true
            playThumbsUpSequence(badge, animation, surface) {
                thumbsUpSequenceRunning = false
                playNextHeartAnimation()
                playNextThumbsUpAnimation()
                playNextLaughAnimation()
            }
        }

        private fun playNextLaughAnimation() {
            if (laughSequenceRunning || thumbsUpSequenceRunning || heartSequenceRunning || pendingLaughAnimations.isEmpty()) return
            val messageId = pendingLaughAnimations.removeAt(0)
            val position = messages.indexOfFirst { it.id == messageId }
            if (position == -1) {
                playNextLaughAnimation()
                return
            }
            val holder = transcript.findViewHolderForAdapterPosition(position) as? MessageViewHolder
            val badge = holder?.reaction
            val surface = holder?.surface
            if (holder == null || badge == null || surface == null || !holder.itemView.isAttachedToWindow) {
                pendingLaughAnimations.add(0, messageId)
                return
            }
            laughSequenceRunning = true
            playLaughSequence(badge, surface) {
                laughSequenceRunning = false
                playNextHeartAnimation()
                playNextThumbsUpAnimation()
                playNextLaughAnimation()
            }
        }

        fun resetReactionAnimationBaseline() {
            renderedReactions.clear()
            hasReactionBaseline = false
            animateReactionChanges = false
        }

        fun rememberExistingReactions(items: List<SmsRecord>) {
            items.forEach { message ->
                if (!renderedReactions.containsKey(message.id)) {
                    renderedReactions[message.id] =
                        SmsReactionStore.reactionFor(this@ConversationActivity, message.id)
                }
            }
        }

        fun prepareReactionAnimation(messageId: Long) {
            // The chat row is hidden behind the focus snapshot while the picker
            // is open. Mark the new value as known so binding won't animate invisibly.
            val reaction = SmsReactionStore.reactionFor(this@ConversationActivity, messageId)
            renderedReactions[messageId] = reaction
            if (reaction == "👍") markThumbsUpAnimationSeen(messageId)
            if (reaction == "❤️") markHeartAnimationSeen(messageId)
            if (reaction == "😂") markLaughAnimationSeen(messageId)
        }

        fun animateReactionForMessage(messageId: Long) {
            val position = messages.indexOfFirst { it.id == messageId }
            if (position == -1) return
            val holder = transcript.findViewHolderForAdapterPosition(position) as? MessageViewHolder ?: return
            val badge = holder.reaction ?: return
            val surface = holder.surface ?: return
            val reaction = SmsReactionStore.reactionFor(this@ConversationActivity, messageId)
            if (reaction.isNullOrBlank()) return
            badge.visibility = View.VISIBLE
            if (reaction == "👍") {
                val animation = holder.reactionAnimation ?: return
                holder.reactionText?.visibility = View.GONE
                animation.visibility = View.VISIBLE
                if (!animation.isAnimating) animation.playAnimation()
                thumbsUpSequenceRunning = true
                playThumbsUpSequence(badge, animation, surface) {
                    thumbsUpSequenceRunning = false
                    playNextHeartAnimation()
                    playNextThumbsUpAnimation()
                }
            } else if (reaction == "❤️") {
                val animation = holder.reactionAnimation ?: return
                holder.reactionText?.visibility = View.GONE
                animation.setAnimation(R.raw.reaction_heart)
                animation.tag = R.raw.reaction_heart
                animation.repeatCount = 0
                animation.visibility = View.VISIBLE
                heartSequenceRunning = true
                playHeartSequence(badge, animation, surface) {
                    heartSequenceRunning = false
                    playNextThumbsUpAnimation()
                    playNextHeartAnimation()
                }
            } else if (reaction == "😂") {
                val animation = holder.reactionAnimation ?: return
                animation.setAnimation(R.raw.laughing_emoji_reaction)
                animation.tag = R.raw.laughing_emoji_reaction
                animation.repeatCount = LottieDrawable.INFINITE
                holder.reactionText?.visibility = View.GONE
                animation.visibility = View.VISIBLE
                if (!animation.isAnimating) animation.playAnimation()
                laughSequenceRunning = true
                playLaughSequence(badge, surface) {
                    laughSequenceRunning = false
                    playNextHeartAnimation()
                    playNextThumbsUpAnimation()
                    playNextLaughAnimation()
                }
            } else {
                holder.reactionText?.text = reaction
                holder.reactionText?.visibility = View.VISIBLE
                animateReactionBadge(badge, surface)
                showReactionEffect(badge, reaction)
            }
        }

        fun setEmptyText(value: String) {
            if (emptyText == value) return
            emptyText = value
            if (messages.isEmpty()) notifyItemChanged(0)
        }

        fun submitMessages(newMessages: List<SmsRecord>, onCommitted: (() -> Unit)? = null) {
            // This adapter exposes a synthetic row while empty. DiffUtil cannot safely
            // model that row as a real item, so use a full refresh to avoid RecyclerView
            // position inconsistencies when switching between the empty and populated states.
            val establishBaseline = !hasReactionBaseline && newMessages.isNotEmpty()
            if (establishBaseline) {
                rememberExistingReactions(newMessages)
                hasReactionBaseline = true
                animateReactionChanges = true
            }
            messages = newMessages.toList()
            notifyDataSetChanged()
            if (onCommitted != null) transcript.post { onCommitted() }
        }

        override fun getItemCount(): Int = maxOf(1, messages.size)

        override fun getItemViewType(position: Int): Int =
            if (messages.isEmpty()) VIEW_TYPE_EMPTY else VIEW_TYPE_MESSAGE

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
            if (viewType == VIEW_TYPE_EMPTY) {
                return MessageViewHolder(emptyLabel(emptyText), null, null, null, null, null, null, null, null)
            }

            val row = LinearLayout(this@ConversationActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(7), 0, 0)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val bubble = LinearLayout(this@ConversationActivity).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            val surface = LinearLayout(this@ConversationActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(8))
            }
            val body = TextView(this@ConversationActivity).apply { textSize = 16f }
            val linkPreview = LinearLayout(this@ConversationActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(dp(9), dp(8), dp(9), dp(8))
                background = rounded(Color.WHITE, 12, Color.argb(55, 0, 0, 0))
                isClickable = true
                isFocusable = true
            }
            val time = TextView(this@ConversationActivity).apply {
                textSize = 11f
                gravity = Gravity.END
                setPadding(0, dp(4), 0, 0)
            }
            val reaction = FrameLayout(this@ConversationActivity).apply {
                clipChildren = false
                clipToPadding = false
                elevation = dp(2).toFloat()
                visibility = View.GONE
                background = rounded(colors.surface, 18, colors.outline)
            }
            val reactionText = TextView(this@ConversationActivity).apply {
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(colors.text)
                visibility = View.GONE
            }
            val reactionAnimation = LottieAnimationView(this@ConversationActivity).apply {
                setAnimation(R.raw.reaction_thumbs_up)
                tag = R.raw.reaction_thumbs_up
                repeatCount = LottieDrawable.INFINITE
                scaleType = ImageView.ScaleType.FIT_CENTER
                visibility = View.GONE
            }
            reaction.addView(reactionText, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            reaction.addView(reactionAnimation, FrameLayout.LayoutParams(
                dp(42), dp(42), Gravity.CENTER
            ))
            surface.addView(body)
            surface.addView(linkPreview, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(7) })
            surface.addView(time)
            bubble.addView(surface, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            bubble.addView(reaction, LinearLayout.LayoutParams(
                dp(46), dp(42)
            ).apply { topMargin = dp(3) })
            // Keep each message bubble content-sized and let the row align it
            // to the sender's side. This preserves the original chat appearance.
            row.addView(bubble, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            return MessageViewHolder(row, bubble, surface, body, linkPreview, time, reaction, reactionText, reactionAnimation)
        }

        override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
            if (messages.isEmpty()) {
                (holder.itemView as TextView).text = emptyText
                return
            }

            val message = messages[position]
            val outgoing = message.isOutgoing()
            val bubble = holder.bubble ?: return
            val surface = holder.surface ?: return
            val body = holder.body ?: return
            val time = holder.time ?: return
            val reactionView = holder.reaction ?: return
            val reactionText = holder.reactionText ?: return
            val reactionAnimation = holder.reactionAnimation ?: return
            val bubbleMax = (resources.displayMetrics.widthPixels * 0.74f).toInt()

            surface.background = rounded(if (outgoing) colors.brand else colors.surfaceVariant, 18)
            val reaction = SmsReactionStore.reactionFor(this@ConversationActivity, message.id)
            val previousReaction = renderedReactions.put(message.id, reaction)
            val hasIncomingReaction = SmsReactionStore.consumeIncomingAnimation(this@ConversationActivity, message.id)
            val hasNewReaction = (animateReactionChanges && !reaction.isNullOrBlank() && previousReaction != reaction) || hasIncomingReaction
            body.text = message.body
            Linkify.addLinks(body, Linkify.WEB_URLS)
            body.movementMethod = LinkMovementMethod.getInstance()
            body.linksClickable = true
            body.setLinkTextColor(if (outgoing) Color.WHITE else Color.rgb(25, 118, 210))
            // LinkMovementMethod handles taps on URLs, so put the long-press action
            // directly on the text view instead of relying only on the row parent.
            body.setOnLongClickListener {
                showMessageActions(message, bubble)
                true
            }
            bubble.setOnLongClickListener {
                showMessageActions(message, bubble)
                true
            }
            holder.linkPreview?.let { preview ->
                bindLinkPreview(message, preview, outgoing, bubbleMax)
                preview.setOnLongClickListener {
                    showMessageActions(message, bubble)
                    true
                }
            }
            // Give the resting heart badge more visual weight without changing
            // the full-screen reaction sequence or its hero animation.
            val isHeartReaction = reaction == "❤️"
            reactionView.layoutParams = (reactionView.layoutParams as LinearLayout.LayoutParams).apply {
                width = dp(if (isHeartReaction) 44 else 46)
                height = dp(if (isHeartReaction) 40 else 42)
            }
            reactionAnimation.layoutParams = FrameLayout.LayoutParams(
                dp(if (isHeartReaction) 52 else 42),
                dp(if (isHeartReaction) 52 else 42),
                Gravity.CENTER
            )
            reactionAnimation.scaleX = if (isHeartReaction) 1.25f else 1f
            reactionAnimation.scaleY = if (isHeartReaction) 1.25f else 1f
            if (reaction == "👍" || reaction == "❤️" || reaction == "😂") {
                val animationResource = when (reaction) {
                    "❤️" -> R.raw.reaction_heart
                    "😂" -> R.raw.laughing_emoji_reaction
                    else -> R.raw.reaction_thumbs_up
                }
                if (reactionAnimation.tag != animationResource) {
                    reactionAnimation.setAnimation(animationResource)
                    reactionAnimation.tag = animationResource
                }
                reactionAnimation.repeatCount = LottieDrawable.INFINITE
                reactionText.visibility = View.GONE
                reactionAnimation.visibility = View.VISIBLE
                reactionView.visibility = View.VISIBLE
                if (reactionAnimation.isAttachedToWindow && reactionAnimation.isShown && !reactionAnimation.isAnimating) {
                    reactionAnimation.playAnimation()
                }
                if (hasNewReaction) {
                    when (reaction) {
                        "❤️" -> queueHeartAnimation(message.id, force = hasIncomingReaction)
                        "😂" -> queueLaughAnimation(message.id, force = hasIncomingReaction)
                        else -> queueThumbsUpAnimation(message.id, force = hasIncomingReaction)
                    }
                }
            } else {
                reactionAnimation.cancelAnimation()
                reactionAnimation.visibility = View.GONE
                reactionText.text = reaction.orEmpty()
                reactionText.visibility = if (reaction.isNullOrBlank()) View.GONE else View.VISIBLE
                reactionView.visibility = if (reaction.isNullOrBlank()) View.GONE else View.VISIBLE
                reactionView.animate().cancel()
                reactionView.scaleX = 1f
                reactionView.scaleY = 1f
                reactionView.alpha = 1f
                reactionView.translationY = 0f
                surface.animate().cancel()
                surface.scaleX = 1f
                surface.scaleY = 1f
                if (hasNewReaction) {
                    if (reaction == "😂") queueLaughAnimation(message.id, force = hasIncomingReaction)
                    else {
                        animateReactionBadge(reactionView, surface)
                        showReactionEffect(reactionView, reaction.orEmpty())
                    }
                }
            }
            (reactionView.layoutParams as? LinearLayout.LayoutParams)?.gravity = if (outgoing) Gravity.RIGHT else Gravity.LEFT
            bubble.gravity = if (outgoing) Gravity.RIGHT else Gravity.LEFT
            body.maxWidth = bubbleMax
            body.setTextColor(if (outgoing) Color.WHITE else colors.text)
            time.text = caption(message)
            time.maxWidth = bubbleMax
            time.setTextColor(
                if (message.type == Telephony.Sms.MESSAGE_TYPE_FAILED) Color.parseColor("#FFD18C")
                else if (outgoing) Color.parseColor("#DDEBFF") else colors.muted
            )
            val row = holder.itemView as LinearLayout
            // The row is horizontal, so its gravity positions the bubble horizontally.
            // Use absolute LEFT/RIGHT so the result is consistent in RTL and LTR locales.
            row.gravity = Gravity.CENTER_VERTICAL or if (outgoing) Gravity.RIGHT else Gravity.LEFT
            row.requestLayout()
            holder.itemView.post {
                playNextHeartAnimation()
                playNextThumbsUpAnimation()
                playNextLaughAnimation()
            }
            reactionView.setOnClickListener {
                val currentReaction = SmsReactionStore.reactionFor(this@ConversationActivity, message.id)
                when (currentReaction) {
                    "👍" -> {
                        thumbsUpSequenceRunning = true
                        playThumbsUpSequence(reactionView, reactionAnimation, surface, animateFromBadge = true) {
                            thumbsUpSequenceRunning = false
                            playNextHeartAnimation()
                            playNextThumbsUpAnimation()
                        }
                    }
                    "❤️" -> {
                        reactionAnimation.setAnimation(R.raw.reaction_heart)
                        reactionAnimation.tag = R.raw.reaction_heart
                        heartSequenceRunning = true
                        playHeartSequence(reactionView, reactionAnimation, surface, animateFromBadge = true) {
                            heartSequenceRunning = false
                            playNextThumbsUpAnimation()
                            playNextHeartAnimation()
                            playNextLaughAnimation()
                        }
                    }
                    "😂" -> {
                        laughSequenceRunning = true
                        playLaughSequence(reactionView, surface, animateFromBadge = true) {
                            laughSequenceRunning = false
                            playNextHeartAnimation()
                            playNextThumbsUpAnimation()
                            playNextLaughAnimation()
                        }
                    }
                    else -> if (!currentReaction.isNullOrBlank()) showReactionEffect(reactionView, currentReaction)
                }
            }
            holder.itemView.setOnLongClickListener {
                showMessageActions(message, holder.bubble ?: holder.itemView)
                true
            }
        }

        override fun onViewAttachedToWindow(holder: MessageViewHolder) {
            super.onViewAttachedToWindow(holder)
            val position = holder.bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION || messages.isEmpty() || position !in messages.indices) return
            val message = messages[position]
            val reaction = SmsReactionStore.reactionFor(this@ConversationActivity, message.id)
            if (reaction != "👍" && reaction != "❤️" && reaction != "😂") return
            val animation = holder.reactionAnimation ?: return
            val resource = when (reaction) {
                "❤️" -> R.raw.reaction_heart
                "😂" -> R.raw.laughing_emoji_reaction
                else -> R.raw.reaction_thumbs_up
            }
            if (animation.tag != resource) {
                animation.setAnimation(resource)
                animation.tag = resource
            }
            if (animation.isShown && !animation.isAnimating) animation.playAnimation()
            when (reaction) {
                "❤️" -> queueHeartAnimation(message.id)
                "😂" -> queueLaughAnimation(message.id)
                else -> queueThumbsUpAnimation(message.id)
            }
        }

        override fun onViewDetachedFromWindow(holder: MessageViewHolder) {
            holder.reactionAnimation?.pauseAnimation()
            super.onViewDetachedFromWindow(holder)
        }

        override fun onViewRecycled(holder: MessageViewHolder) {
            holder.reactionAnimation?.apply {
                cancelAnimation()
                progress = 0f
            }
            super.onViewRecycled(holder)
        }
    }

    /**
     * A short pop-and-settle animation inspired by Google Messages reactions.
     * It only animates the local badge; SMS delivery and persistence stay unchanged.
     */
    private fun animateReactionBadge(badge: View, messageSurface: View) {
        badge.animate().cancel()
        messageSurface.animate().cancel()
        badge.visibility = View.VISIBLE
        badge.scaleX = 0.35f
        badge.scaleY = 0.35f
        badge.alpha = 0f
        badge.translationY = dp(7).toFloat()

        badge.animate()
            .scaleX(1.12f)
            .scaleY(1.12f)
            .alpha(1f)
            .translationY(0f)
            .setDuration(340)
            .setInterpolator(OvershootInterpolator(2.1f))
            .withEndAction {
                badge.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(110)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            .start()

        messageSurface.scaleX = 0.985f
        messageSurface.scaleY = 0.985f
        messageSurface.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220)
            .setInterpolator(OvershootInterpolator(1.4f))
            .start()
    }


    /**
     * For a user-tapped reaction, first fly the hero from its actual badge
     * position to the center of the overlay. The celebration starts only after
     * the travel animation finishes.
     */
    private fun animateHeroFromBadge(
        hero: View,
        badge: View,
        onArrived: () -> Unit
    ) {
        hero.post {
            val badgeLocation = IntArray(2)
            val overlayLocation = IntArray(2)
            badge.getLocationOnScreen(badgeLocation)
            overlayLayer.getLocationOnScreen(overlayLocation)
            val startX = badgeLocation[0] - overlayLocation[0] + badge.width / 2f
            val startY = badgeLocation[1] - overlayLocation[1] + badge.height / 2f
            hero.translationX = startX - overlayLayer.width / 2f
            hero.translationY = startY - overlayLayer.height / 2f
            hero.scaleX = 0.28f
            hero.scaleY = 0.28f
            hero.animate()
                .translationX(0f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(360)
                .setInterpolator(OvershootInterpolator(1.15f))
                .withEndAction(onArrived)
                .start()
        }
    }

    /**
     * Plays the thumbs-up celebration as a two-layer Lottie sequence, then
     * moves the large thumb toward the message and reveals its continuously
     * looping in-bubble animation.
     */
    private fun playThumbsUpSequence(
        badge: FrameLayout,
        badgeAnimation: LottieAnimationView,
        messageSurface: View,
        animateFromBadge: Boolean = false,
        onFinished: () -> Unit
    ) {
        if (!badge.isAttachedToWindow || !::overlayLayer.isInitialized) {
            badge.visibility = View.VISIBLE
            if (!badgeAnimation.isAnimating) badgeAnimation.playAnimation()
            onFinished()
            return
        }

        overlayLayer.removeAllViews()
        val stage = FrameLayout(this)
        val flying = LottieAnimationView(this).apply {
            setAnimation(R.raw.thumbsupflying)
            repeatCount = 0
            renderMode = RenderMode.HARDWARE
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val hero = LottieAnimationView(this).apply {
            setAnimation(R.raw.reaction_thumbs_up)
            repeatCount = 0
            renderMode = RenderMode.HARDWARE
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        stage.addView(flying, FrameLayout.LayoutParams(dp(270), dp(520), Gravity.CENTER))
        stage.addView(hero, FrameLayout.LayoutParams(dp(176), dp(224), Gravity.CENTER))
        overlayLayer.addView(stage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        // Suspend other visible looping badges while the full-screen sequence runs.
        // This avoids several Lottie compositions competing for the UI/GPU at once.
        val pausedBadgeAnimations = mutableListOf<LottieAnimationView>()
        for (index in 0 until transcript.childCount) {
            val child = transcript.getChildAt(index)
            val holder = transcript.getChildViewHolder(child) as? MessageViewHolder ?: continue
            val otherAnimation = holder.reactionAnimation ?: continue
            if (otherAnimation !== badgeAnimation && otherAnimation.isAnimating) {
                otherAnimation.pauseAnimation()
                pausedBadgeAnimations.add(otherAnimation)
            }
        }

        overlayLayer.visibility = View.VISIBLE
        overlayLayer.alpha = 1f
        badge.visibility = View.INVISIBLE
        badgeAnimation.pauseAnimation()

        var completedAnimations = 0
        var hasFinished = false
        val completionListener = object : Animator.AnimatorListener {
            override fun onAnimationStart(animation: Animator) = Unit
            override fun onAnimationRepeat(animation: Animator) = Unit
            override fun onAnimationCancel(animation: Animator) = finishIfReady()
            override fun onAnimationEnd(animation: Animator) = finishIfReady()

            private fun finishIfReady() {
                completedAnimations++
                if (completedAnimations < 2 || hasFinished) return
                hasFinished = true

                val badgeLocation = IntArray(2)
                val overlayLocation = IntArray(2)
                badge.getLocationOnScreen(badgeLocation)
                overlayLayer.getLocationOnScreen(overlayLocation)
                val destinationX = badgeLocation[0] - overlayLocation[0] + badge.width / 2f
                val destinationY = badgeLocation[1] - overlayLocation[1] + badge.height / 2f

                hero.animate()
                    .translationX(destinationX - overlayLayer.width / 2f)
                    .translationY(destinationY - overlayLayer.height / 2f)
                    .scaleX(0.28f)
                    .scaleY(0.28f)
                    .setDuration(320)
                    .setInterpolator(OvershootInterpolator(1.15f))
                    .withEndAction {
                        overlayLayer.removeAllViews()
                        overlayLayer.visibility = View.INVISIBLE
                        badge.visibility = View.VISIBLE
                        badgeAnimation.progress = 0f
                        badgeAnimation.repeatCount = LottieDrawable.INFINITE
                        badgeAnimation.playAnimation()
                        pausedBadgeAnimations.forEach { paused ->
                            if (paused.isAttachedToWindow && paused.isShown) paused.resumeAnimation()
                        }
                        messageSurface.animate().cancel()
                        messageSurface.scaleX = 0.985f
                        messageSurface.scaleY = 0.985f
                        messageSurface.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(220)
                            .setInterpolator(OvershootInterpolator(1.4f))
                            .start()
                        onFinished()
                    }
                    .start()
            }
        }
        hero.addAnimatorListener(completionListener)
        flying.addAnimatorListener(completionListener)
        val startCelebration = {
            hero.playAnimation()
            flying.playAnimation()
        }
        if (animateFromBadge) animateHeroFromBadge(hero, badge, startCelebration)
        else startCelebration()
    }

    /**
     * Plays the supplied laughing emoji Lottie animation behind the laughing emoji, then
     * moves the emoji into the message's normal reaction badge.
     */
    /**
     * Plays the user's laughing Lottie in front of the animated HA text burst,
     * then moves the Lottie hero back into the message's normal reaction badge.
     */
    private fun playLaughSequence(
        badge: FrameLayout,
        messageSurface: View,
        animateFromBadge: Boolean = false,
        onFinished: () -> Unit
    ) {
        if (!badge.isAttachedToWindow || !::overlayLayer.isInitialized) {
            badge.visibility = View.VISIBLE
            onFinished()
            return
        }

        overlayLayer.removeAllViews()
        val stage = FrameLayout(this)
        val background = LaughingHaBurstView(this)
        val hero = LottieAnimationView(this).apply {
            setAnimation(R.raw.laughing_emoji_reaction)
            repeatCount = 0
            renderMode = RenderMode.HARDWARE
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        stage.addView(background, FrameLayout.LayoutParams(dp(270), dp(520), Gravity.CENTER))
        stage.addView(hero, FrameLayout.LayoutParams(dp(220), dp(220), Gravity.CENTER))
        overlayLayer.addView(stage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val pausedBadgeAnimations = mutableListOf<LottieAnimationView>()
        for (index in 0 until transcript.childCount) {
            val child = transcript.getChildAt(index)
            val holder = transcript.getChildViewHolder(child) as? MessageViewHolder ?: continue
            val other = holder.reactionAnimation ?: continue
            if (other.isAnimating) {
                other.pauseAnimation()
                pausedBadgeAnimations.add(other)
            }
        }

        overlayLayer.visibility = View.VISIBLE
        overlayLayer.alpha = 1f
        badge.visibility = View.INVISIBLE

        var finished = false
        var heroFinished = false
        var backgroundFinished = false

        fun returnHeroToBadge() {
            if (finished || !heroFinished || !backgroundFinished) return
            finished = true
            val badgeLocation = IntArray(2)
            val overlayLocation = IntArray(2)
            badge.getLocationOnScreen(badgeLocation)
            overlayLayer.getLocationOnScreen(overlayLocation)
            val destinationX = badgeLocation[0] - overlayLocation[0] + badge.width / 2f
            val destinationY = badgeLocation[1] - overlayLocation[1] + badge.height / 2f
            hero.animate()
                .translationX(destinationX - overlayLayer.width / 2f)
                .translationY(destinationY - overlayLayer.height / 2f)
                .scaleX(0.28f)
                .scaleY(0.28f)
                .setDuration(320)
                .setInterpolator(OvershootInterpolator(1.15f))
                .withEndAction {
                    overlayLayer.removeAllViews()
                    overlayLayer.visibility = View.INVISIBLE
                    badge.visibility = View.VISIBLE
                    pausedBadgeAnimations.forEach { paused ->
                        if (paused.isAttachedToWindow && paused.isShown) paused.resumeAnimation()
                    }
                    messageSurface.animate().cancel()
                    messageSurface.scaleX = 0.985f
                    messageSurface.scaleY = 0.985f
                    messageSurface.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(220)
                        .setInterpolator(OvershootInterpolator(1.4f))
                        .start()
                    onFinished()
                }
                .start()
        }

        hero.addAnimatorListener(object : Animator.AnimatorListener {
            override fun onAnimationStart(animation: Animator) = Unit
            override fun onAnimationRepeat(animation: Animator) = Unit
            override fun onAnimationCancel(animation: Animator) {
                heroFinished = true
                returnHeroToBadge()
            }
            override fun onAnimationEnd(animation: Animator) {
                heroFinished = true
                returnHeroToBadge()
            }
        })

        val startCelebration = {
            hero.playAnimation()
            background.start {
                backgroundFinished = true
                returnHeroToBadge()
            }
        }
        if (animateFromBadge) animateHeroFromBadge(hero, badge, startCelebration)
        else startCelebration()
    }

    /**
     * Plays the heart burst in the background while the main heart animation
     * grows, then moves the heart into its persistent reaction badge.
     */
    private fun playHeartSequence(
        badge: FrameLayout,
        badgeAnimation: LottieAnimationView,
        messageSurface: View,
        animateFromBadge: Boolean = false,
        onFinished: () -> Unit
    ) {
        if (!badge.isAttachedToWindow || !::overlayLayer.isInitialized) {
            badge.visibility = View.VISIBLE
            badgeAnimation.repeatCount = LottieDrawable.INFINITE
            if (!badgeAnimation.isAnimating) badgeAnimation.playAnimation()
            onFinished()
            return
        }

        overlayLayer.removeAllViews()
        val stage = FrameLayout(this)
        val background = LottieAnimationView(this).apply {
            setAnimation(R.raw.hearts_moving_from_center)
            repeatCount = 0
            renderMode = RenderMode.HARDWARE
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val hero = LottieAnimationView(this).apply {
            setAnimation(R.raw.reaction_heart)
            repeatCount = 0
            renderMode = RenderMode.HARDWARE
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        stage.addView(background, FrameLayout.LayoutParams(dp(270), dp(520), Gravity.CENTER))
        stage.addView(hero, FrameLayout.LayoutParams(dp(176), dp(224), Gravity.CENTER))
        overlayLayer.addView(stage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val pausedBadgeAnimations = mutableListOf<LottieAnimationView>()
        for (index in 0 until transcript.childCount) {
            val child = transcript.getChildAt(index)
            val holder = transcript.getChildViewHolder(child) as? MessageViewHolder ?: continue
            val other = holder.reactionAnimation ?: continue
            if (other !== badgeAnimation && other.isAnimating) {
                other.pauseAnimation()
                pausedBadgeAnimations.add(other)
            }
        }

        overlayLayer.visibility = View.VISIBLE
        overlayLayer.alpha = 1f
        badge.visibility = View.INVISIBLE
        badgeAnimation.pauseAnimation()

        var completed = 0
        var finished = false
        val listener = object : Animator.AnimatorListener {
            override fun onAnimationStart(animation: Animator) = Unit
            override fun onAnimationRepeat(animation: Animator) = Unit
            override fun onAnimationCancel(animation: Animator) = completeIfReady()
            override fun onAnimationEnd(animation: Animator) = completeIfReady()

            private fun completeIfReady() {
                completed++
                if (completed < 2 || finished) return
                finished = true
                val badgeLocation = IntArray(2)
                val overlayLocation = IntArray(2)
                badge.getLocationOnScreen(badgeLocation)
                overlayLayer.getLocationOnScreen(overlayLocation)
                val destinationX = badgeLocation[0] - overlayLocation[0] + badge.width / 2f
                val destinationY = badgeLocation[1] - overlayLocation[1] + badge.height / 2f

                hero.animate()
                    .translationX(destinationX - overlayLayer.width / 2f)
                    .translationY(destinationY - overlayLayer.height / 2f)
                    .scaleX(0.28f)
                    .scaleY(0.28f)
                    .setDuration(320)
                    .setInterpolator(OvershootInterpolator(1.15f))
                    .withEndAction {
                        overlayLayer.removeAllViews()
                        overlayLayer.visibility = View.INVISIBLE
                        badge.visibility = View.VISIBLE
                        badgeAnimation.progress = 0f
                        badgeAnimation.repeatCount = LottieDrawable.INFINITE
                        badgeAnimation.playAnimation()
                        pausedBadgeAnimations.forEach { paused ->
                            if (paused.isAttachedToWindow && paused.isShown) paused.resumeAnimation()
                        }
                        messageSurface.animate().cancel()
                        messageSurface.scaleX = 0.985f
                        messageSurface.scaleY = 0.985f
                        messageSurface.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(220)
                            .setInterpolator(OvershootInterpolator(1.4f))
                            .start()
                        onFinished()
                    }
                    .start()
            }
        }
        hero.addAnimatorListener(listener)
        background.addAnimatorListener(listener)
        val startCelebration = {
            hero.playAnimation()
            background.playAnimation()
        }
        if (animateFromBadge) animateHeroFromBadge(hero, badge, startCelebration)
        else startCelebration()
    }

    /**
     * Plays a reaction-specific burst above the real message badge after the
     * focus overlay has closed. The effect is local UI only; SMS fallback data
     * and the set of supported reactions remain unchanged.
     */
    private fun showReactionEffect(badge: View, emoji: String) {
        if (!::overlayLayer.isInitialized || !badge.isAttachedToWindow) return

        val badgeLocation = IntArray(2)
        val overlayLocation = IntArray(2)
        badge.getLocationOnScreen(badgeLocation)
        overlayLayer.getLocationOnScreen(overlayLocation)

        val effectSize = dp(152)
        val centerX = badgeLocation[0] - overlayLocation[0] + badge.width / 2
        val centerY = badgeLocation[1] - overlayLocation[1] + badge.height / 2
        val effect = ReactionEffectView(this, emoji) { finished ->
            overlayLayer.removeView(finished)
            if (overlayLayer.childCount == 0) overlayLayer.visibility = View.INVISIBLE
        }

        overlayLayer.addView(effect, FrameLayout.LayoutParams(effectSize, effectSize).apply {
            leftMargin = centerX - effectSize / 2
            topMargin = centerY - effectSize / 2
        })
        overlayLayer.visibility = View.VISIBLE
        effect.start()
    }

    private fun searchContacts(query: String) {
        val generation = ++contactSearchGeneration
        if (recipient.isNotBlank() || query.trim().isBlank()) {
            if (::contactResults.isInitialized) contactResults.removeAllViews()
            return
        }
        uiScope.launch(Dispatchers.IO) {
            val results = ContactDirectory(this@ConversationActivity).search(query)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || generation != contactSearchGeneration || recipient.isNotBlank()) return@withContext
                showContactResults(results)
            }
        }
    }

    private fun showContactResults(results: List<ContactEntry>) {
        contactResults.removeAllViews()
        results.forEach { entry ->
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = rounded(colors.surface, 16, colors.outline)
                setOnClickListener {
                    recipient = entry.number
                    recipientInput.setText(entry.number)
                    recipientInput.visibility = View.GONE
                    contactResults.removeAllViews()
                    titleView.text = entry.name
                    stickToBottom = true
                    refreshMessages()
                }
            }
            row.addView(TextView(this).apply {
                text = entry.name.first().uppercaseChar().toString()
                gravity = Gravity.CENTER
                textSize = 15f
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(colors.brand)
                background = rounded(colors.surfaceVariant, 16)
            }, LinearLayout.LayoutParams(dp(36), dp(36)))
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
                addView(TextView(this@ConversationActivity).apply { text = entry.name; textSize = 16f; setTextColor(colors.text); setTypeface(Typeface.DEFAULT, Typeface.BOLD) })
                addView(TextView(this@ConversationActivity).apply { text = entry.number; textSize = 13f; setTextColor(colors.muted); setPadding(0, dp(2), 0, 0) })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            contactResults.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
    }

    private fun messageBubble(message: SmsRecord) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(8))
        val outgoing = message.isOutgoing()
        val bubbleMax = (resources.displayMetrics.widthPixels * 0.74f).toInt()
        background = rounded(if (outgoing) colors.brand else colors.surfaceVariant, 18)
        addView(TextView(this@ConversationActivity).apply {
            text = message.body
            textSize = 16f
            maxWidth = bubbleMax
            setTextColor(if (outgoing) Color.WHITE else colors.text)
        })
        addView(TextView(this@ConversationActivity).apply {
            text = caption(message)
            textSize = 11f
            maxWidth = bubbleMax
            setTextColor(if (message.type == Telephony.Sms.MESSAGE_TYPE_FAILED) Color.parseColor("#FFD18C") else if (outgoing) Color.parseColor("#DDEBFF") else colors.muted)
            gravity = Gravity.END
            setPadding(0, dp(4), 0, 0)
        })
        setOnLongClickListener {
            showMessageActions(message, this)
            true
        }
    }

    private fun showMessageActions(message: SmsRecord, anchor: View) {
        if (selectedMessage != null) finishMessageFocus()

        selectedMessage = message
        selectedAnchor = anchor
        selectionToolbar.visibility = View.VISIBLE
        // A long-press is delivered only after this row has been laid out.
        // Start the focus effect immediately; the focus method itself waits only
        // if the full-screen overlay has not completed layout yet.
        showMessageFocusAfterLayout(anchor, message)
    }

    private fun showMessageFocusAfterLayout(anchor: View, message: SmsRecord) {
        if (!::overlayLayer.isInitialized || !anchor.isAttachedToWindow || anchor.width <= 0 || anchor.height <= 0) return
        if (overlayLayer.width <= 0 || overlayLayer.height <= 0) {
            overlayLayer.post { showMessageFocusAfterLayout(anchor, message) }
            return
        }

        val bitmap = Bitmap.createBitmap(anchor.width, anchor.height, Bitmap.Config.ARGB_8888)
        anchor.draw(Canvas(bitmap))
        focusBitmap = bitmap
        anchor.alpha = 0f

        val scrim = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            setOnClickListener { clearMessageSelection() }
        }
        overlayLayer.removeAllViews()
        overlayLayer.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val image = ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            setOnClickListener { clearMessageSelection() }
        }
        focusImage = image

        val location = IntArray(2)
        val overlayLocation = IntArray(2)
        anchor.getLocationOnScreen(location)
        overlayLayer.getLocationOnScreen(overlayLocation)
        val sourceX = (location[0] - overlayLocation[0]).toFloat()
        val sourceY = (location[1] - overlayLocation[1]).toFloat()

        // Use layout margins for the starting position instead of setting a translation
        // before the ImageView's first layout pass. This prevents the first-use jump.
        overlayLayer.addView(image, FrameLayout.LayoutParams(anchor.width, anchor.height).apply {
            leftMargin = sourceX.toInt()
            topMargin = sourceY.toInt()
        })
        image.translationX = 0f
        image.translationY = 0f

        // Keep the selected message centered while the background dims around it.
        val availableWidth = (overlayLayer.width - dp(48)).coerceAtLeast(dp(120))
        val targetWidth = minOf((anchor.width * 1.06f).toInt(), availableWidth)
        val targetHeight = (anchor.height * targetWidth.toFloat() / anchor.width).toInt()
        val targetScaleX = targetWidth.toFloat() / anchor.width
        val targetScaleY = targetHeight.toFloat() / anchor.height
        val targetCenterX = sourceX + anchor.width / 2f
        val targetCenterY = overlayLayer.height * 0.50f
        val sourceCenterY = sourceY + anchor.height / 2f

        val picker = createReactionPicker(message)
        picker.measure(
            View.MeasureSpec.makeMeasureSpec(overlayLayer.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(overlayLayer.height, View.MeasureSpec.AT_MOST)
        )
        val pickerWidth = picker.measuredWidth
        val pickerHeight = picker.measuredHeight
        val targetTop = targetCenterY - targetHeight / 2f
        val pickerLeft = (targetCenterX - pickerWidth / 2f)
            .toInt().coerceIn(dp(8), (overlayLayer.width - pickerWidth - dp(8)).coerceAtLeast(dp(8)))
        overlayLayer.addView(picker, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = pickerLeft
            topMargin = (targetTop - pickerHeight - dp(14)).toInt().coerceAtLeast(dp(64))
        })

        selectionToolbar.measure(
            View.MeasureSpec.makeMeasureSpec(overlayLayer.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(overlayLayer.height, View.MeasureSpec.AT_MOST)
        )
        val toolbarWidth = selectionToolbar.measuredWidth
        val toolbarLeft = (targetCenterX - toolbarWidth / 2f)
            .toInt().coerceIn(dp(8), (overlayLayer.width - toolbarWidth - dp(8)).coerceAtLeast(dp(8)))
        (selectionToolbar.parent as? ViewGroup)?.removeView(selectionToolbar)
        overlayLayer.addView(selectionToolbar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = toolbarLeft
            topMargin = (targetTop + targetHeight + dp(12)).toInt()
        })

        overlayLayer.visibility = View.VISIBLE
        scrim.animate().alpha(0.62f).setDuration(180).start()
        val dx = 0f
        val dy = targetCenterY - sourceCenterY
        focusStartX = sourceX
        focusStartY = sourceY

        image.animate()
            .translationXBy(dx)
            .translationYBy(dy)
            .scaleX(targetScaleX)
            .scaleY(targetScaleY)
            .setDuration(260)
            .setInterpolator(DecelerateInterpolator())
            .start()
        picker.alpha = 0f
        picker.animate().alpha(1f).setStartDelay(100).setDuration(180).start()
    }

    private fun createReactionPicker(message: SmsRecord) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = rounded(colors.surface, 28, colors.outline)
        elevation = dp(12).toFloat()
        setPadding(dp(8), dp(6), dp(8), dp(6))
        val emojis = arrayOf("👍", "❤️", "😂", "‼️", "❓", "👎")
        emojis.forEach { emoji ->
            addView(TextView(this@ConversationActivity).apply {
                text = emoji
                textSize = 25f
                gravity = Gravity.CENTER
                setPadding(dp(7), dp(4), dp(7), dp(4))
                setOnClickListener {
                    val destination = recipient
                    if (destination.isBlank()) {
                        Toast.makeText(this@ConversationActivity, "Choose a recipient first.", Toast.LENGTH_SHORT).show()
                        clearMessageSelection()
                        return@setOnClickListener
                    }
                    SmsReactionStore.sendFallback(this@ConversationActivity, destination, message, emoji)
                        .onSuccess {
                            messageAdapter.prepareReactionAnimation(message.id)
                            pendingReactionAnimationMessageId = message.id
                            refreshMessages()
                        }
                        .onFailure { error ->
                            Toast.makeText(this@ConversationActivity, error.message ?: "Couldn't send reaction.", Toast.LENGTH_LONG).show()
                        }
                    clearMessageSelection()
                }
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
        }
    }

    private fun clearMessageSelection() {
        if (!::overlayLayer.isInitialized || overlayLayer.visibility != View.VISIBLE) {
            restoreSelectionState()
            return
        }

        val image = focusImage
        if (image == null) {
            finishMessageFocus()
            return
        }

        image.animate().cancel()
        // The snapshot's original position is already encoded in its layout margins.
        // Return only its temporary translation to zero; applying sourceX/sourceY again
        // would offset it a second time and make the bubble jump away from its anchor.
        image.animate()
            .translationX(0f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { finishMessageFocus() }
            .start()

        overlayLayer.animate().alpha(0.0f).setDuration(200).start()
    }

    private fun finishMessageFocus() {
        selectedAnchor?.alpha = 1f
        focusImage?.setImageDrawable(null)
        focusImage = null
        focusBitmap?.recycle()
        focusBitmap = null
        overlayLayer.animate().cancel()
        overlayLayer.alpha = 1f
        overlayLayer.removeAllViews()
        overlayLayer.visibility = View.INVISIBLE

        (selectionToolbar.parent as? ViewGroup)?.removeView(selectionToolbar)
        val toolbarIndex = if (screenContent.childCount > 1) 1 else screenContent.childCount
        screenContent.addView(selectionToolbar, toolbarIndex)
        restoreSelectionState()

        // Play the reaction animation only after the focus snapshot is gone,
        // otherwise the actual RecyclerView bubble is hidden underneath it.
        val messageId = pendingReactionAnimationMessageId
        pendingReactionAnimationMessageId = null
        if (messageId != null) {
            transcript.post {
                messageAdapter.animateReactionForMessage(messageId)
            }
        }
    }

    private fun restoreSelectionState() {
        selectedAnchor?.alpha = 1f
        selectedAnchor = null
        selectedMessage = null
        if (::headerView.isInitialized) headerView.visibility = View.VISIBLE
        if (::selectionToolbar.isInitialized) selectionToolbar.visibility = View.GONE
    }




    private val linkPreviewCache = mutableMapOf<String, LinkPreviewData?>()

    private fun bindLinkPreview(message: SmsRecord, container: LinearLayout, outgoing: Boolean, maxWidth: Int) {
        val matcher = Patterns.WEB_URL.matcher(message.body)
        if (!matcher.find()) {
            container.visibility = View.GONE
            container.removeAllViews()
            container.tag = null
            container.setOnClickListener(null)
            return
        }
        val rawUrl = matcher.group().trimEnd('.', ',', '!', '?', ')', ']', '}')
        val url = if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) rawUrl else "https://$rawUrl"
        container.tag = url
        container.visibility = View.GONE
        container.removeAllViews()
        val cached = linkPreviewCache[url]
        if (cached != null) {
            showLinkPreview(container, cached, outgoing, maxWidth, url)
            return
        }
        if (linkPreviewCache.containsKey(url)) return
        uiScope.launch {
            val preview = withContext(Dispatchers.IO) { LinkPreviewLoader.load(url) }
            linkPreviewCache[url] = preview
            if (container.tag == url && preview != null) showLinkPreview(container, preview, outgoing, maxWidth, url)
        }
    }

    private fun showLinkPreview(
        container: LinearLayout,
        preview: LinkPreviewData,
        outgoing: Boolean,
        maxWidth: Int,
        url: String
    ) {
        if (container.tag != url) return
        container.removeAllViews()
        container.visibility = View.VISIBLE
        container.background = rounded(
            if (outgoing) Color.argb(38, 255, 255, 255) else colors.surface,
            12,
            if (outgoing) Color.argb(65, 255, 255, 255) else colors.outline
        )
        preview.image?.let { bitmap ->
            container.addView(ImageView(this).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(116))
                    .apply { bottomMargin = dp(7) }
            })
        }
        container.addView(TextView(this).apply {
            text = preview.title
            textSize = 14f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(if (outgoing) Color.WHITE else colors.text)
            maxLines = 2
            setMaxWidth(maxWidth)
        })
        if (preview.description.isNotBlank()) {
            container.addView(TextView(this).apply {
                text = preview.description
                textSize = 12f
                setTextColor(if (outgoing) Color.argb(220, 255, 255, 255) else colors.muted)
                maxLines = 3
                setMaxWidth(maxWidth)
                setPadding(0, dp(3), 0, 0)
            })
        }
        container.addView(TextView(this).apply {
            text = preview.site
            textSize = 11f
            setTextColor(if (outgoing) Color.argb(190, 255, 255, 255) else colors.brand)
            setPadding(0, dp(5), 0, 0)
            maxLines = 1
            setMaxWidth(maxWidth)
        })
        container.setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
        }
    }

    private fun caption(message: SmsRecord): String {
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(message.date)
        return when {
            message.type == Telephony.Sms.MESSAGE_TYPE_FAILED -> "Not sent"
            message.isOutgoing() && message.status == Telephony.Sms.STATUS_COMPLETE -> "Delivered · $time"
            else -> time
        }
    }

    private fun headerTitle(): String = when {
        recipient.isBlank() -> "New message"
        else -> ContactDirectory(this).nameFor(recipient)
    }

    private fun emptyLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(colors.muted)
        gravity = Gravity.CENTER
        setPadding(dp(20), dp(56), dp(20), dp(20))
    }

    private fun sendMessage() {
        if (sendInFlight) return
        val destination = SmsAddresses.forSending(recipientInput.text.toString())
        val text = composer.text.toString().trim()
        if (destination.isBlank() || text.isBlank()) {
            Toast.makeText(this, "Add a recipient and a message.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!DefaultSmsRole.isDefault(this)) {
            Toast.makeText(this, "Set MsgGuard as the default SMS app before sending.", Toast.LENGTH_LONG).show()
            val started = DefaultSmsRole.request(this, REQUEST_DEFAULT_SMS_ROLE)
            if (!started) Toast.makeText(this, "This device can't switch the default SMS app.", Toast.LENGTH_LONG).show()
            return
        }
        sendInFlight = true
        SmsGateway(applicationContext).send(destination, text)
            .onSuccess {
                recipient = destination
                recipientInput.setText(destination)
                composer.text.clear()
                stickToBottom = true
                ActiveThread.address = destination
                refreshMessages()
            }
            .onFailure { error ->
                Toast.makeText(this, error.message ?: "Couldn't send the message.", Toast.LENGTH_LONG).show()
            }
        sendInFlight = false
    }

    private fun configureSystemBars() {
        window.statusBarColor = colors.background
        window.navigationBarColor = colors.background
        val light = !dark
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && light) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    private fun iosIcon(symbol: String, color: Int): Drawable = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun draw(canvas: Canvas) {
            val bounds = bounds
            val save = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
            if (symbol == "back") {
                val chevron = Path().apply {
                    moveTo(14.5f, 5f)
                    lineTo(7.5f, 12f)
                    lineTo(14.5f, 19f)
                }
                canvas.drawPath(chevron, paint)
            }
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Android")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun getIntrinsicWidth(): Int = dp(24)
        override fun getIntrinsicHeight(): Int = dp(24)
    }

    private fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private data class ConversationColors(val dark: Boolean) {
        val background = Color.parseColor(if (dark) "#10131A" else "#F8F9FF")
        val surface = Color.parseColor(if (dark) "#1C2029" else "#FFFFFF")
        val surfaceVariant = Color.parseColor(if (dark) "#2A303B" else "#EDF1F9")
        val text = Color.parseColor(if (dark) "#E5EAF5" else "#1A1B20")
        val muted = Color.parseColor(if (dark) "#BFC5D2" else "#5B606C")
        val outline = Color.parseColor(if (dark) "#323946" else "#E2E6EE")
        val brand = Color.parseColor(if (dark) "#A8C7FA" else "#0B57D0")
    }

    private companion object {
        const val REQUEST_DEFAULT_SMS_ROLE = 101
        const val PAGE_SIZE = 30
        const val VIEW_TYPE_EMPTY = 0
        const val VIEW_TYPE_MESSAGE = 1
        const val STATE_ADDRESS = "address_state"
        const val STATE_RECIPIENT = "recipient_state"
        const val STATE_DRAFT = "draft_state"
    }
}
