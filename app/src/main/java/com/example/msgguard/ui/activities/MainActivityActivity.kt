package com.example.msgguard.ui.activities

import com.example.msgguard.R
import com.example.msgguard.ui.animation.DustDeleteAnimator

import android.Manifest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.view.ViewTreeObserver

import androidx.appcompat.app.AppCompatActivity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.animation.ValueAnimator
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.msgguard.data.local.MessageClassificationStore
import com.example.msgguard.data.local.ContactDirectory
import com.example.msgguard.data.local.SmsHistoryStore
import com.example.msgguard.data.local.StoredSms
import com.example.msgguard.data.local.SystemSmsStore
import com.example.msgguard.sms.DefaultSmsRole
import com.example.msgguard.sms.InboxEvents
import com.example.msgguard.sms.SmsAddresses
import com.example.msgguard.sms.SmsReactionStore
import com.example.msgguard.sms.SmsDatabase
import com.example.msgguard.worker.BackfillClassifyWorker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.DateFormat
import java.util.Calendar

/** A private inbox for SMS messages that have been checked on this device. */
class MainActivityActivity : AppCompatActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var watching = false
    private var inboxLoadInFlight = false
    private var inboxRefreshPending = false
    private var refreshInProgress = false
    private var refreshPageCount = 1

    private var currentPage = 0
    private val pageSize = 30
    private var hasMoreInbox = true

    private var cachedInbox: List<InboxItem>? = null
    private lateinit var searchInput: EditText
    private var searchGeneration = 0
    private var searchQuery = ""
    private val searchRunnable = Runnable {
        if (searchQuery.isBlank()) return@Runnable
        val container = findInboxContent()
        if (container != null) performSearch(searchQuery, container)
    }
    private var restoreScrollY: Int? = null
    private lateinit var overlayLayer: FrameLayout
    private var focusedConversation: InboxItem? = null
    private var focusedCard: View? = null
    private var moreMenuExpanded = false
    private var selectionMode = false
    private val selectedAddresses = linkedSetOf<String>()
    private var focusImage: ImageView? = null
    private var focusBitmap: Bitmap? = null

    private val refreshRunnable = Runnable { refreshInbox() }

    private var selectedFilter = MessageFilter.ALL
    private lateinit var palette: Palette
    private lateinit var scrollView: ScrollView
    private var scrollY = 0
    private var resetScroll = false
    private val scrollObserver = ViewTreeObserver.OnScrollChangedListener {
    if (
        ::scrollView.isInitialized &&
        scrollView.scrollY + scrollView.height >=
        scrollView.getChildAt(0).height - dp(500)
    ) {
        loadInboxIfNeeded()
    }
}

    private val smsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) = scheduleRefresh()
    }
    private val inboxReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = scheduleRefresh()
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(STATE_FILTER)?.let { name ->
            selectedFilter = MessageFilter.entries.firstOrNull { it.name == name } ?: MessageFilter.ALL
        }
        scrollY = savedInstanceState?.getInt(STATE_SCROLL) ?: 0
        if (savedInstanceState == null) handleExternalIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalIntent(intent)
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
        refreshInbox()
        if (!isDefaultSmsApp()) {
            maybeRequestDefaultRole()
            return
        }
        maybeRequestExtraPermissions()
        maybeBackfill()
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
        mainHandler.removeCallbacks(searchRunnable)
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_FILTER, selectedFilter.name)
        outState.putInt(STATE_SCROLL, if (::scrollView.isInitialized) scrollView.scrollY else scrollY)
    }

    private fun scheduleRefresh() {
        if (isFinishing || isDestroyed) return
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.postDelayed(refreshRunnable, 350)
    }

    private fun refreshInbox() {
        if (isFinishing || isDestroyed) return
        if (inboxLoadInFlight) {
            inboxRefreshPending = true
            return
        }

        // Keep the currently rendered list visible while a fresh snapshot is loaded.
        refreshPageCount = currentPage.coerceAtLeast(1)
        refreshInProgress = true
        currentPage = 0
        hasMoreInbox = true
        loadInboxIfNeeded()
    }

    private fun handleExternalIntent(intent: Intent?) {
        val scheme = intent?.data?.scheme?.lowercase()
        val smsScheme = scheme == "sms" || scheme == "smsto" || scheme == "mms" || scheme == "mmsto"
        if (intent?.action == Intent.ACTION_SENDTO || smsScheme) {
            openConversation(SmsAddresses.fromIntent(intent), SmsAddresses.bodyFromIntent(intent))
        }
    }

    private fun maybeRequestDefaultRole() {
        val preferences = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        if (preferences.getBoolean(ASKED_DEFAULT_ROLE, false)) return
        if (DefaultSmsRole.request(this, REQUEST_DEFAULT_SMS_ROLE)) {
            preferences.edit().putBoolean(ASKED_DEFAULT_ROLE, true).apply()
        }
    }

    private fun maybeRequestExtraPermissions() {
        val preferences = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        if (preferences.getBoolean(ASKED_EXTRA_PERMISSIONS, false)) return
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.READ_CONTACTS
        }
        listOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH
        ).forEach { permission ->
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) needed += permission
        }
        if (needed.isEmpty()) return
        preferences.edit().putBoolean(ASKED_EXTRA_PERMISSIONS, true).apply()
        requestPermissions(needed.toTypedArray(), REQUEST_APP_PERMISSIONS)
    }

    private fun maybeBackfill() {
        if (BackfillClassifyWorker.isDone(this)) return
        if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return
        WorkManager.getInstance(this).enqueueUniqueWork(
            BackfillClassifyWorker.WORK_NAME,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<BackfillClassifyWorker>().build()
        )
    }

    private fun renderInbox() {
        val y = if (resetScroll) 0 else (restoreScrollY ?: if (::scrollView.isInitialized) scrollView.scrollY else scrollY)
        resetScroll = false
        palette = Palette(isDarkMode())
        configureSystemBars()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(30))
            background = rounded(palette.background, 0)
        }
        content.addView(createTopBar())
        content.addView(createTitleRow(), marginParams(top = 28))
        val searchBar = createSearchInput()
        searchInput.setText(searchQuery)
        content.addView(searchBar, marginParams(top = 18))
        content.addView(createFilterBar(), marginParams(top = 14))
        val inboxContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(inboxContent)
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(value: Editable?) {
                searchQuery = value?.toString().orEmpty().trim()
                if (searchQuery.isBlank()) {
                    searchGeneration++
                    cachedInbox?.let { populateInbox(inboxContent, it) }
                } else {
                    mainHandler.removeCallbacks(searchRunnable)
                    mainHandler.postDelayed(searchRunnable, SEARCH_DEBOUNCE_MS)
                }
            }
        })
        if (searchQuery.isNotBlank()) {
            mainHandler.removeCallbacks(searchRunnable)
            mainHandler.postDelayed(searchRunnable, SEARCH_DEBOUNCE_MS)
        }
        scrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.background)
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scrollView.viewTreeObserver.addOnScrollChangedListener(scrollObserver)
        scrollY = y
        val screen = FrameLayout(this)
        screen.addView(scrollView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            // Reserve room for the fixed bulk-action bar while selecting chats.
            if (selectionMode) bottomMargin = dp(88)
        })
        if (selectionMode) {
            screen.addView(createSelectionToolbar(), FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(16)
                rightMargin = dp(16)
                bottomMargin = dp(16)
            })
        }
        overlayLayer = FrameLayout(this).apply { visibility = View.INVISIBLE }
        screen.addView(overlayLayer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setContentView(screen)
        if (restoreScrollY != null) {
            restoreInboxScrollPosition()
        } else if (y > 0) {
            scrollView.post { scrollView.scrollTo(0, y) }
        }

        val inbox = cachedInbox
        if (inbox != null) {
            populateInbox(inboxContent, inbox)
        } else if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            inboxContent.addView(createEmptyState(false), marginParams(top = 12))
        } else {
            // Load silently in the background; don't show a loading placeholder.
            loadInboxIfNeeded()
        }
    }

    private fun findInboxContent(): LinearLayout? {
        if (!::scrollView.isInitialized) return null
        val root = scrollView.getChildAt(0) as? LinearLayout ?: return null
        // The inbox list is the final content child, after the title, search and filters.
        return root.getChildAt(root.childCount - 1) as? LinearLayout
    }

    private fun restoreInboxScrollPosition() {
        val target = restoreScrollY ?: return
        if (!::scrollView.isInitialized) return
        scrollView.post {
            if (isFinishing || isDestroyed || restoreScrollY != target) return@post
            val maxScroll = (scrollView.getChildAt(0).height - scrollView.height).coerceAtLeast(0)
            scrollView.scrollTo(0, minOf(target, maxScroll))
            if (target > maxScroll && hasMoreInbox) {
                loadInboxIfNeeded()
            } else {
                restoreScrollY = null
                scrollY = target.coerceAtMost(maxScroll)
            }
        }
    }

    private fun loadInboxIfNeeded() {
        if (inboxLoadInFlight || !hasMoreInbox) return
        inboxLoadInFlight = true
        val activeFilter = selectedFilter
        val requestedPage = currentPage
        uiScope.launch(Dispatchers.IO) {
            val classifiedMessages = SmsHistoryStore(this@MainActivityActivity).load()
            val starredOnly = activeFilter == MessageFilter.STARRED
            val refreshing = refreshInProgress
            val requestedPageSize = when {
                starredOnly -> Int.MAX_VALUE
                refreshing -> refreshPageCount * pageSize
                else -> pageSize
            }
            val newItems = loadInboxMessages(
                classifiedMessages,
                if (refreshing) 0 else requestedPage,
                requestedPageSize,
                starredOnly = starredOnly
            )
            withContext(Dispatchers.Main) {
                inboxLoadInFlight = false
                if (isFinishing || isDestroyed) return@withContext

                if (inboxRefreshPending) {
                    inboxRefreshPending = false
                    refreshInbox()
                    return@withContext
                }

                if (refreshInProgress) {
                    val previousItems = cachedInbox.orEmpty()
                    val refreshedAddresses = newItems.mapTo(hashSetOf()) { it.address }
                    // Replace updated conversations, add new ones, and retain older
                    // paginated rows that were not part of this refresh snapshot.
                    cachedInbox = newItems + previousItems.filter { it.address !in refreshedAddresses }
                    currentPage = if (newItems.isEmpty()) 0
                        else ((newItems.size + pageSize - 1) / pageSize)
                    hasMoreInbox = !starredOnly && newItems.size == requestedPageSize
                    refreshInProgress = false
                    refreshVisibleInbox()
                } else {
                    val currentList = cachedInbox.orEmpty()
                    hasMoreInbox = !starredOnly && newItems.size == pageSize
                    if (newItems.isNotEmpty()) {
                        cachedInbox = currentList + newItems
                        currentPage++
                        refreshVisibleInbox()
                    } else if (cachedInbox == null) {
                        cachedInbox = emptyList()
                        refreshVisibleInbox()
                    }
                }
            }
        }
    }


    private fun refreshVisibleInbox() {
        if (searchQuery.isNotBlank()) {
            mainHandler.removeCallbacks(searchRunnable)
            mainHandler.post(searchRunnable)
            return
        }
        val container = findInboxContent()
        val inbox = cachedInbox ?: return
        if (container != null) populateInbox(container, inbox) else renderInbox()
    }

    private fun populateInbox(container: LinearLayout, inbox: List<InboxItem>) {
        val filtered = inbox.filter { message ->
            when (selectedFilter) {
                MessageFilter.ALL -> true
                MessageFilter.ADVERTISEMENTS -> message.isAdvertisement == true
                MessageFilter.KEEP -> message.isAdvertisement == false
                MessageFilter.STARRED -> isStarred(message.address)
            }
        }.sortedWith(compareByDescending<InboxItem> { isPinned(it.address) }.thenByDescending { it.receivedAt })

        // Capture the current positions before changing the child list. ChangeBounds
        // then moves surviving cards into the vacated space instead of leaving a gap.
        container.layoutTransition = null
        TransitionManager.beginDelayedTransition(container, AutoTransition().apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
        })

        val sectionText = when {
            selectedFilter != MessageFilter.ALL -> "${selectedFilter.title} · ${filtered.size}"
            filtered.size == 1 -> "1 message"
            else -> "${filtered.size} messages"
        }
        val section = (container.getChildAt(0) as? TextView)?.takeIf { it.tag == "inbox-section" }
            ?: createSectionLabel(filtered.size).also {
                it.tag = "inbox-section"
                container.addView(it, 0, marginParams(top = 26, bottom = 4))
            }
        section.text = sectionText

        val existing = container.childrenSnapshot()
            .filter { it.tag is InboxItem }
            .associateBy { (it.tag as InboxItem).address }

        // Remove rows that disappeared; the transition above animates survivors upward.
        existing.filterKeys { address -> filtered.none { it.address == address } }
            .values.forEach(container::removeView)

        if (filtered.isEmpty()) {
            container.childrenSnapshot().filter { it.tag is InboxItem || it.tag == "inbox-empty" }
                .forEach(container::removeView)
            if (container.childrenSnapshot().none { it.tag == "inbox-empty" }) {
                container.addView(createEmptyState(inbox.isNotEmpty()).apply { tag = "inbox-empty" },
                    1, marginParams(top = 12))
            }
            return
        }

        container.childrenSnapshot().filter { it.tag == "inbox-empty" }.forEach(container::removeView)

        filtered.forEachIndexed { index, message ->
            val oldView = existing[message.address]
            val oldItem = oldView?.tag as? InboxItem
            val row = if (oldView != null && oldItem == message) {
                oldView
            } else {
                if (oldView != null) container.removeView(oldView)
                createMessageCard(message).apply {
                    alpha = 0f
                    translationY = dp(8).toFloat()
                }
            }
            val targetIndex = index + 1
            if (row.parent === container) {
                val currentIndex = container.indexOfChild(row)
                if (currentIndex != targetIndex) {
                    container.removeView(row)
                    container.addView(row, targetIndex, marginParams(top = if (index == 0) 8 else 12))
                } else {
                    (row.layoutParams as? LinearLayout.LayoutParams)?.let {
                        it.topMargin = dp(if (index == 0) 8 else 12)
                        row.layoutParams = it
                    }
                }
            } else {
                container.addView(row, targetIndex, marginParams(top = if (index == 0) 8 else 12))
                row.animate().alpha(1f).translationY(0f).setDuration(240)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
        }
    }

    private fun ViewGroup.childrenSnapshot(): List<View> =
        (0 until childCount).map { getChildAt(it) }

    private fun createTopBar(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(this@MainActivityActivity).apply {
            text = "M"
            gravity = Gravity.CENTER
            textSize = 19f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = rounded(palette.brand, 18)
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        addView(label("MsgGuard", 20f, palette.text, Typeface.BOLD).apply { setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(ImageButton(this@MainActivityActivity).apply {
            contentDescription = "New message"
            setImageResource(R.drawable.border_color_24)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = rounded(palette.brand, 18)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { openConversation("") }
        }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(8) })
        addView(ImageButton(this@MainActivityActivity).apply {
            contentDescription = "Open settings"
            setImageResource(R.drawable.settings_24)
            imageTintList = ColorStateList.valueOf(palette.textSecondary)
            background = rounded(palette.surfaceVariant, 18)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { showSettings() }
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
    }

    private fun createTitleRow(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label("Messages", 32f, palette.text, Typeface.BOLD))
        addView(label("Your personal, spam-aware inbox", 15f, palette.textSecondary).apply { setPadding(0, dp(5), 0, 0) })
    }

    private fun createFilterBar(): View = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(this@MainActivityActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            MessageFilter.entries.forEachIndexed { index, filter ->
                addView(createFilterChip(filter), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { if (index > 0) marginStart = dp(8) })
            }
        })
    }

    private fun createFilterChip(filter: MessageFilter): TextView {
        val active = filter == selectedFilter
        return label(filter.title, 14f, if (active) Color.WHITE else palette.textSecondary, Typeface.BOLD).apply {
            gravity = Gravity.CENTER
            minWidth = dp(74)
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(if (active) palette.brand else palette.surfaceVariant, 20)
            contentDescription = "Show ${filter.title.lowercase()} messages"
            setOnClickListener {
                selectedFilter = filter
                resetScroll = true
                // Each filter must start from its own complete source list. In
                // particular, Stars cannot be derived from only the first inbox page.
                cachedInbox = null
                currentPage = 0
                hasMoreInbox = true
                if (inboxLoadInFlight) inboxRefreshPending = true
                renderInbox()
            }
        }
    }

    private fun createSectionLabel(count: Int) = label(
        when {
            selectedFilter != MessageFilter.ALL -> "${selectedFilter.title} · $count"
            count == 1 -> "1 message"
            else -> "$count messages"
        },
        13f, palette.textSecondary, Typeface.BOLD
    ).apply { letterSpacing = .05f }

    private fun createMessageCard(message: InboxItem): View = LinearLayout(this).apply {
        tag = message
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = rounded(palette.surface, 22, palette.outline)
        elevation = dp(1).toFloat()
        setOnClickListener { if (selectionMode) toggleSelected(message.address) else openConversation(message.address) }
        setOnLongClickListener {
            if (selectionMode) toggleSelected(message.address) else showConversationFocus(message, this)
            true
        }
        if (message.address in selectedAddresses) background = rounded(palette.brandContainer, 22, palette.brand)
        addView(LinearLayout(this@MainActivityActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL

            addView(TextView(this@MainActivityActivity).apply {
                text = initial(message.title)
                gravity = Gravity.CENTER
                textSize = 16f
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = rounded(avatarColor(message.title), 18)
            }, LinearLayout.LayoutParams(dp(44), dp(44)))

            if (message.unread > 0) {
                addView(label(if (message.unread > 99) "99+" else message.unread.toString(), 10f,
                    if (palette.dark) Color.rgb(16, 19, 26) else Color.WHITE, Typeface.BOLD).apply {
                    gravity = Gravity.CENTER
                    minWidth = dp(22)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = rounded(if (palette.dark) Color.rgb(168, 199, 250) else Color.rgb(11, 87, 208), 12)
                    contentDescription = "${message.unread} unread messages"
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(5)
                })
            }
        }, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT))
        if (isStarred(message.address)) addView(label("★", 14f, Color.rgb(245, 183, 0), Typeface.BOLD).apply { gravity = Gravity.CENTER })
        if (isPinned(message.address)) addView(label("📌", 13f, palette.textSecondary).apply {
            gravity = Gravity.CENTER
            setPadding(dp(2), 0, dp(2), 0)
            contentDescription = "Pinned conversation"
        })
        val details = LinearLayout(this@MainActivityActivity).apply { orientation = LinearLayout.VERTICAL }
            details.addView(LinearLayout(this@MainActivityActivity).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL

            addView(
                label(message.title, 16f, palette.text, Typeface.BOLD),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )

            addView(
                createStatusPill(message.isAdvertisement)
            )
        })
        details.addView(label(message.preview, 14f, if (message.unread > 0) palette.text else palette.textSecondary, if (message.unread > 0) Typeface.BOLD else Typeface.NORMAL).apply {
            maxLines = 2
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(4), 0, dp(10))
        })        
        addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
    }


    private fun createSearchInput(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(palette.surface, 18, palette.outline)
        setPadding(dp(14), 0, dp(14), 0)
        addView(ImageView(this@MainActivityActivity).apply {
            setImageResource(R.drawable.search_24)
            imageTintList = ColorStateList.valueOf(palette.textSecondary)
            contentDescription = "Search"
        }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) })
        searchInput = EditText(this@MainActivityActivity).apply {
            hint = "Search conversations or messages"
            textSize = 15f
            setTextColor(palette.text)
            setHintTextColor(palette.textSecondary)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            background = null
            setPadding(0, dp(12), 0, dp(12))
            contentDescription = "Search conversations and SMS messages"
        }
        addView(searchInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun performSearch(query: String, container: LinearLayout) {
        val generation = ++searchGeneration
        val activeFilter = selectedFilter
        container.removeAllViews()
        container.addView(label("Searching contacts…", 14f, palette.textSecondary), marginParams(top = 16))

        uiScope.launch(Dispatchers.IO) {
            // Search the contacts provider first and render its matches before touching SMS history.
            val matchingContacts = ContactDirectory(this@MainActivityActivity).search(query, 50)
            val history = SmsHistoryStore(this@MainActivityActivity)
            val manualLabels = history.manualClassifications()
            val classified = history.load()
            val aiLabels = runCatching {
                MessageClassificationStore(this@MainActivityActivity).latestBySender()
            }.getOrDefault(emptyList())

            fun classificationFor(address: String): Boolean? {
                manualLabels[address.trim().lowercase()]?.let { return it }
                aiLabels.firstOrNull { (sender, _) ->
                    SmsAddresses.same(this@MainActivityActivity, sender, address)
                }?.second?.let { return it }
                return classified.firstOrNull { message ->
                    message.isAdvertisement != null &&
                        SmsAddresses.same(this@MainActivityActivity, message.sender, address)
                }?.isAdvertisement
            }

            fun contactItem(contact: com.example.msgguard.data.local.ContactEntry): InboxItem? {
                val classification = classificationFor(contact.number)
                val visible = when (activeFilter) {
                    MessageFilter.ALL -> true
                    MessageFilter.KEEP -> classification == false
                    MessageFilter.ADVERTISEMENTS -> classification == true
                    MessageFilter.STARRED -> isStarred(contact.number)
                }
                if (!visible) return null
                val latest = classified.firstOrNull {
                    SmsAddresses.same(this@MainActivityActivity, it.sender, contact.number)
                }
                return InboxItem(
                    address = contact.number,
                    title = contact.name,
                    preview = contact.number,
                    receivedAt = latest?.receivedAt ?: 0L,
                    isAdvertisement = classification,
                    unread = 0
                )
            }

            val contactRows = matchingContacts.mapNotNull(::contactItem)
                .sortedByDescending { it.receivedAt }

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || generation != searchGeneration ||
                    searchQuery != query || selectedFilter != activeFilter
                ) return@withContext

                container.removeAllViews()
                if (contactRows.isNotEmpty()) {
                    container.addView(
                        label("CONTACTS & NUMBERS · ${contactRows.size}", 12f, palette.textSecondary, Typeface.BOLD),
                        marginParams(top = 22, bottom = 4)
                    )
                    contactRows.forEachIndexed { index, item ->
                        container.addView(createMessageCard(item), marginParams(top = if (index == 0) 8 else 10))
                    }
                }
            }

            // Keep the contact section in place. Message matches are appended in small batches
            // while the provider cursor is still being read, rather than rendered at the end.
            var messageCount = 0
            val messageHeader = withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || generation != searchGeneration ||
                    searchQuery != query || selectedFilter != activeFilter
                ) return@withContext null
                label("SEARCHING MESSAGES…", 12f, palette.textSecondary, Typeface.BOLD).also {
                    container.addView(it, marginParams(top = 24, bottom = 4))
                }
            } ?: return@launch

            val seenMessageIds = hashSetOf<Long>()
            suspend fun appendBatch(records: List<com.example.msgguard.data.local.SmsRecord>) {
                val rows = records.asSequence()
                    .filter { seenMessageIds.add(it.id) }
                    .mapNotNull { message ->
                        val classification = classificationFor(message.address)
                        val visible = when (activeFilter) {
                            MessageFilter.ALL -> true
                            MessageFilter.KEEP -> classification == false
                            MessageFilter.ADVERTISEMENTS -> classification == true
                            MessageFilter.STARRED -> isStarred(message.address)
                        }
                        if (!visible) return@mapNotNull null
                        InboxItem(
                            address = message.address,
                            title = matchingContacts.firstOrNull {
                                SmsAddresses.same(this@MainActivityActivity, it.number, message.address)
                            }?.name ?: message.address,
                            preview = message.body,
                            receivedAt = message.date,
                            isAdvertisement = classification,
                            unread = 0
                        )
                    }.toList()

                if (rows.isEmpty()) return
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed || generation != searchGeneration ||
                        searchQuery != query || selectedFilter != activeFilter
                    ) return@withContext
                    messageCount += rows.size
                    messageHeader.text = "MESSAGES · $messageCount"
                    rows.forEach { item ->
                        container.addView(createMessageCard(item), marginParams(top = 10))
                    }
                }
            }

            val store = SystemSmsStore(this@MainActivityActivity)
            runCatching {
                store.searchMessagesBatched(query, limit = 500, batchSize = 10, onBatch = ::appendBatch)
                // A contact-name match should also reveal recent messages from that contact.
                store.loadRecentMessagesForAddressesBatched(
                    matchingContacts.map { it.number },
                    perAddressLimit = 5,
                    batchSize = 10,
                    onBatch = ::appendBatch
                )
            }

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || generation != searchGeneration ||
                    searchQuery != query || selectedFilter != activeFilter
                ) return@withContext
                if (messageCount == 0) {
                    messageHeader.text = "NO MATCHING MESSAGES"
                    if (contactRows.isEmpty()) {
                        container.addView(createEmptyState(false), marginParams(top = 10))
                    }
                } else {
                    messageHeader.text = "MESSAGES · $messageCount"
                }
            }
        }
    }

    private fun showConversationFocus(item: InboxItem, anchor: View) {
        if (!::overlayLayer.isInitialized) return
        if (overlayLayer.visibility == View.VISIBLE) finishConversationFocus()
        focusedConversation = item
        focusedCard = anchor
        // The inbox card is already laid out when it receives a long-press.
        // Avoid posting through the view queue, which could drop the action if
        // the inbox is refreshed or the row is detached before the callback runs.
        showConversationFocusAfterLayout(item, anchor)
    }

    private fun showConversationFocusAfterLayout(item: InboxItem, anchor: View) {
        if (!anchor.isAttachedToWindow || anchor.width <= 0 || anchor.height <= 0) return
        if (overlayLayer.width <= 0 || overlayLayer.height <= 0) {
            overlayLayer.post { showConversationFocusAfterLayout(item, anchor) }
            return
        }
        val bitmap = Bitmap.createBitmap(anchor.width, anchor.height, Bitmap.Config.ARGB_8888)
        anchor.draw(Canvas(bitmap))
        focusBitmap = bitmap
        anchor.alpha = 0f

        overlayLayer.removeAllViews()
        val scrim = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            setOnClickListener { clearConversationFocus() }
        }
        overlayLayer.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        val image = ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            setOnClickListener { clearConversationFocus() }
        }
        focusImage = image

        val anchorLocation = IntArray(2)
        val overlayLocation = IntArray(2)
        anchor.getLocationOnScreen(anchorLocation)
        overlayLayer.getLocationOnScreen(overlayLocation)
        val sourceX = anchorLocation[0] - overlayLocation[0]
        val sourceY = anchorLocation[1] - overlayLocation[1]
        overlayLayer.addView(image, FrameLayout.LayoutParams(anchor.width, anchor.height).apply {
            leftMargin = sourceX
            topMargin = sourceY
        })
        val targetCenterY = overlayLayer.height * 0.48f
        val dy = targetCenterY - (sourceY + anchor.height / 2f)

        moreMenuExpanded = false
        lateinit var toolbar: LinearLayout
        toolbar = LinearLayout(this).apply {
            val menuContainer = this
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                if (palette.dark) intArrayOf(
                    Color.argb(238, 43, 49, 62),
                    Color.argb(224, 25, 30, 42)
                ) else intArrayOf(
                    Color.argb(238, 255, 255, 255),
                    Color.argb(222, 239, 245, 255)
                )
            ).apply {
                cornerRadius = dp(22).toFloat()
            }
            elevation = dp(16).toFloat()
            setPadding(dp(8), dp(6), dp(8), dp(6))
            var expandedMenu: String? = null
            var menuSizeAnimator: ValueAnimator? = null

            fun animateMenuChange(change: () -> Unit) {
                // Cancel any active size/content animations before switching views.
                menuSizeAnimator?.cancel()
                menuContainer.animate().cancel()
                for (index in 0 until menuContainer.childCount) {
                    menuContainer.getChildAt(index).animate().cancel()
                }
                menuContainer.removeAllViews()
                change()

                val incoming = menuContainer.getChildAt(0) ?: return
                if (!menuContainer.isAttachedToWindow) {
                    incoming.alpha = 1f
                    incoming.translationY = 0f
                    return
                }

                // Keep the primary actions comfortably wide, but let vertical
                // submenus shrink to fit their widest action.
                val maxWidth = (overlayLayer.width - dp(32)).coerceAtLeast(dp(180))
                if (expandedMenu == null) {
                    incoming.measure(
                        View.MeasureSpec.makeMeasureSpec(dp(264), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                    )
                } else {
                    incoming.measure(
                        View.MeasureSpec.makeMeasureSpec(maxWidth - dp(16), View.MeasureSpec.AT_MOST),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                    )
                }

                val targetWidth = if (expandedMenu == null) dp(280)
                    else (incoming.measuredWidth + dp(16)).coerceIn(dp(176), maxWidth)
                val targetHeight = incoming.measuredHeight + dp(12)
                val params = menuContainer.layoutParams as? FrameLayout.LayoutParams
                val startWidth = menuContainer.width.takeIf { it > 0 } ?: dp(280)
                val startHeight = menuContainer.height.takeIf { it > 0 } ?: targetHeight

                incoming.alpha = 0f
                incoming.translationY = dp(3).toFloat()

                if (params != null) {
                    menuSizeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 260
                        interpolator = DecelerateInterpolator(1.5f)
                        addUpdateListener { animator ->
                            val fraction = animator.animatedValue as Float
                            params.width = (startWidth + (targetWidth - startWidth) * fraction).toInt()
                            params.height = (startHeight + (targetHeight - startHeight) * fraction).toInt()
                            menuContainer.layoutParams = params
                        }
                        start()
                    }
                }

                incoming.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
            }
            fun showSubmenu(kind: String?) {
                animateMenuChange {
                    expandedMenu = kind
                    moreMenuExpanded = kind == "more"
                    menuContainer.removeAllViews()

                    if (kind == null) {
                        val primary = LinearLayout(this@MainActivityActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER
                            addView(focusAction("Classify") { showSubmenu("classify") },
                                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            addView(focusAction("Delete") { showSubmenu("delete") },
                                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            addView(focusAction("More  ⋯") { showSubmenu("more") },
                                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        }
                        menuContainer.addView(primary)
                    } else {
                        val submenu = LinearLayout(this@MainActivityActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            addView(focusAction(if (kind == "delete") "Cancel" else "‹  Back") {
                                showSubmenu(null)
                            }.apply {
                                textSize = 13f
                                setTextColor(palette.textSecondary)
                            })
                            if (kind == "delete") {
                                addView(label("Delete this conversation?", 14f, palette.textSecondary, Typeface.BOLD).apply {
                                    gravity = Gravity.CENTER
                                    setPadding(dp(12), dp(10), dp(12), dp(8))
                                })
                                addView(TextView(this@MainActivityActivity).apply {
                                    text = "Delete conversation"
                                    textSize = 14f
                                    setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                                    setTextColor(Color.WHITE)
                                    gravity = Gravity.CENTER
                                    setPadding(dp(18), dp(11), dp(18), dp(11))
                                    background = rounded(Color.rgb(211, 47, 47), 14)
                                    setOnClickListener {
                                        deleteConversationWithAnimation(item, focusedCard)
                                    }
                                }, LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { setMargins(dp(8), dp(6), dp(8), dp(8)) })
                            } else if (kind == "classify") {
                                addView(focusAction("Advertisement") {
                                    SmsHistoryStore(this@MainActivityActivity).setManualClassification(item.address, true)
                                    clearConversationFocus()
                                    mainHandler.postDelayed({ refreshInbox() }, 230)
                                })
                                addView(focusAction("Safe") {
                                    SmsHistoryStore(this@MainActivityActivity).setManualClassification(item.address, false)
                                    clearConversationFocus()
                                    mainHandler.postDelayed({ refreshInbox() }, 230)
                                })
                            } else {
                                addView(focusAction("Select") {
                                    clearConversationFocus()
                                    selectionMode = true
                                    selectedAddresses.clear()
                                    selectedAddresses += item.address
                                    renderInbox()
                                })
                                addView(focusAction(if (isStarred(item.address)) "★  Unstar" else "☆  Star") {
                                    toggleStar(item.address)
                                    showUndo("Favorite updated") { toggleStar(item.address); renderInbox() }
                                    clearConversationFocus()
                                    mainHandler.postDelayed({ renderInbox() }, 230)
                                })
                                addView(focusAction(if (isPinned(item.address)) "Unpin" else "Pin") {
                                    togglePin(item.address)
                                    showUndo("Pin updated") { togglePin(item.address); renderInbox() }
                                    clearConversationFocus()
                                    mainHandler.postDelayed({ renderInbox() }, 230)
                                })
                            }
                        }
                        menuContainer.addView(submenu)
                    }
                }
            }

            showSubmenu(null)
        }
        overlayLayer.addView(toolbar, FrameLayout.LayoutParams(
            dp(280),
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = (targetCenterY + anchor.height / 2f + dp(14)).toInt()
        })

        overlayLayer.visibility = View.VISIBLE
        scrim.animate().alpha(0.62f).setDuration(180).start()
        image.translationY = 0f
        image.animate()
            .translationY(dy)
            .scaleX(1.02f)
            .scaleY(1.02f)
            .setDuration(260)
            .setInterpolator(DecelerateInterpolator())
            .start()
        toolbar.alpha = 0f
        toolbar.animate().alpha(1f).setStartDelay(100).setDuration(180).start()
    }

    private fun createSelectionToolbar(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(palette.surface, 18, palette.outline)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        addView(label("${selectedAddresses.size} selected", 14f, palette.text, Typeface.BOLD), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(focusAction("Classify") { bulkClassify() })
        addView(focusAction("Delete") { confirmBulkDelete() })
        addView(focusAction("Cancel") { selectionMode = false; selectedAddresses.clear(); renderInbox() })
    }

    private fun toggleSelected(address: String) {
        if (!selectedAddresses.add(address)) selectedAddresses.remove(address)
        if (selectedAddresses.isEmpty()) selectionMode = false
        renderInbox()
    }

    private fun bulkClassify() {
        val targets = selectedAddresses.toList()
        val choices = arrayOf("Advertisement", "Safe")
        MaterialAlertDialogBuilder(this).setTitle("Classify ${targets.size} conversations")
            .setItems(choices) { _, which ->
                targets.forEach { SmsHistoryStore(this).setManualClassification(it, which == 0) }
                selectionMode = false; selectedAddresses.clear(); refreshInbox()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmBulkDelete() {
        val targets = selectedAddresses.toList()
        MaterialAlertDialogBuilder(this).setTitle("Delete ${targets.size} conversations?")
            .setMessage("This will delete all SMS messages in the selected conversations.")
            .setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ ->
                val store = SystemSmsStore(this)
                val removed = targets.filter { store.deleteThread(it) }
                selectionMode = false; selectedAddresses.clear(); refreshInbox()
                if (removed.isNotEmpty()) showUndo("Deleted ${removed.size} conversations") {
                    Toast.makeText(this, "Deleted SMS conversations cannot be restored from MsgGuard.", Toast.LENGTH_LONG).show()
                }
            }.show()
    }

    private fun starPrefs() = getSharedPreferences("inbox_favorites", MODE_PRIVATE)
    private fun isStarred(address: String) = starPrefs().getStringSet("stars", emptySet())?.contains(address) == true
    private fun isPinned(address: String) = starPrefs().getStringSet("pins", emptySet())?.contains(address) == true
    private fun toggleStar(address: String) {
        val values = starPrefs().getStringSet("stars", emptySet())?.toMutableSet() ?: mutableSetOf()
        if (!values.add(address)) values.remove(address)
        starPrefs().edit().putStringSet("stars", values).apply()
    }
    private fun togglePin(address: String) {
        val values = starPrefs().getStringSet("pins", emptySet())?.toMutableSet() ?: mutableSetOf()
        if (!values.add(address)) values.remove(address)
        starPrefs().edit().putStringSet("pins", values).apply()
    }
    private fun showUndo(message: String, undo: () -> Unit) {
        com.google.android.material.snackbar.Snackbar.make(
            findViewById(android.R.id.content), message, com.google.android.material.snackbar.Snackbar.LENGTH_LONG
        ).setAction("Undo") { undo() }.show()
    }

    private fun focusAction(title: String, action: () -> Unit) = TextView(this).apply {
        text = title
        textSize = 14f
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(palette.brand)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(10), dp(12), dp(10))
        setOnClickListener { action() }
    }

    private fun clearConversationFocus() {
        val image = focusImage
        if (image == null) {
            finishConversationFocus()
            return
        }
        image.animate().cancel()
        image.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { finishConversationFocus() }
            .start()
        overlayLayer.animate().alpha(0f).setDuration(200).start()
    }

    private fun finishConversationFocus() {
        focusedCard?.alpha = 1f
        focusedCard = null
        focusedConversation = null
        focusImage?.setImageDrawable(null)
        focusImage = null
        focusBitmap?.recycle()
        focusBitmap = null
        overlayLayer.animate().cancel()
        overlayLayer.alpha = 1f
        overlayLayer.removeAllViews()
        overlayLayer.visibility = View.INVISIBLE
    }

    private fun deleteConversationWithAnimation(message: InboxItem, target: View?) {
        val deleteAfterAnimation: (restoreTarget: () -> Unit) -> Unit = { restoreTarget ->
            uiScope.launch {
                val removed = withContext(Dispatchers.IO) {
                    runCatching { SystemSmsStore(this@MainActivityActivity).deleteThread(message.address) }
                        .getOrDefault(false)
                }
                if (!removed) {
                    restoreTarget()
                    Toast.makeText(
                        this@MainActivityActivity,
                        "MsgGuard needs to be the default SMS app to delete messages.",
                        Toast.LENGTH_LONG
                    ).show()
                    showConversationFocus(message, target ?: return@launch)
                } else {
                    // The dust overlay has finished. Remove the hidden card from the
                    // actual inbox hierarchy immediately so the next cards can slide
                    // into its place while the fresh SMS snapshot is being loaded.
                    val row = target
                    val parent = row?.parent as? ViewGroup
                    if (parent != null) {
                        TransitionManager.beginDelayedTransition(parent, AutoTransition().apply {
                            duration = 280L
                            interpolator = DecelerateInterpolator()
                        })
                        parent.removeView(row)
                    }
                    cachedInbox = cachedInbox?.filterNot { it.address == message.address }
                    refreshInbox()
                }
            }
        }

        clearConversationFocus()
        if (target != null) {
            // Let the focused-card snapshot return to its original inbox position first.
            mainHandler.postDelayed({
                if (target.isAttachedToWindow) DustDeleteAnimator.play(target, deleteAfterAnimation)
                else deleteAfterAnimation {}
            }, 220L)
        } else {
            mainHandler.postDelayed({ deleteAfterAnimation {} }, 220L)
        }
    }

    private fun createStatusPill(isAdvertisement: Boolean?): View {
        val pill = if (isAdvertisement == false) {
            LinearLayout(this).apply {
                gravity = Gravity.CENTER
                addView(ImageView(this@MainActivityActivity).apply {
                    setImageResource(R.drawable.verified_user_24)
                    imageTintList = ColorStateList.valueOf(palette.success)
                    contentDescription = "Safe"
                }, LinearLayout.LayoutParams(dp(18), dp(18)))
            }
        } else {
            val (text, color) = if (isAdvertisement == true) {
                "Ad" to palette.warning
            } else {
                "SMS conversation" to palette.brand
            }
            label(text, 12f, color, Typeface.BOLD).apply { gravity = Gravity.CENTER }
        }
        pill.setPadding(dp(9), dp(5), dp(9), dp(5))
        pill.background = rounded(statusBackground(isAdvertisement), 12)
        pill.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return pill
    }

    private fun createEmptyState(hasAnyMessages: Boolean): View {
        val needsRole = !isDefaultSmsApp()
        val denied = checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED
        val headline = when {
            hasAnyMessages -> "Nothing in this view"
            denied && !needsRole -> "SMS access is off"
            else -> "Your inbox is ready"
        }
        val detail = when {
            needsRole && !hasAnyMessages -> "Tap here and set MsgGuard as the default SMS app to send and receive."
            denied && !hasAnyMessages -> "Tap here to allow SMS access."
            hasAnyMessages -> "Try another filter to see your classified messages."
            else -> "New messages will appear here after MsgGuard checks them."
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(34), dp(24), dp(34))
            background = rounded(palette.surface, 24, palette.outline)
            addView(TextView(this@MainActivityActivity).apply {
                text = if (hasAnyMessages) "⌕" else "✦"
                textSize = 32f
                gravity = Gravity.CENTER
                setTextColor(palette.brand)
                background = rounded(palette.brandContainer, 22)
            }, LinearLayout.LayoutParams(dp(54), dp(54)))
            addView(label(headline, 18f, palette.text, Typeface.BOLD).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(6))
            })
            addView(label(detail, 14f, palette.textSecondary).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
            })
            if ((needsRole || denied) && !hasAnyMessages) {
                setOnClickListener {
                    if (needsRole) requestDefaultSmsRole()
                    else {
                        getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE).edit().putBoolean(ASKED_EXTRA_PERMISSIONS, false).apply()
                        maybeRequestExtraPermissions()
                    }
                }
            }
        }
    }

    private fun createLoadingState(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(24), dp(34), dp(24), dp(34))
        background = rounded(palette.surface, 24, palette.outline)
        addView(label("Loading your messages…", 16f, palette.text, Typeface.BOLD))
        addView(label("Preparing your inbox", 14f, palette.textSecondary).apply { setPadding(0, dp(6), 0, 0) })
    }

    private fun showSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun configureSystemBars() {
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (palette.isLight) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && palette.isLight) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    private fun isDarkMode(): Boolean {
        val preferences = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        val mode = preferences.getString(THEME_MODE_KEY, null) ?: run {
            if (preferences.contains(DARK_MODE_KEY)) {
                if (preferences.getBoolean(DARK_MODE_KEY, false)) "dark" else "light"
            } else {
                "system"
            }
        }
        return when (mode) {
            "dark" -> true
            "light" -> false
            else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
    }
    private fun isDefaultSmsApp() = DefaultSmsRole.isDefault(this)

    private fun requestDefaultSmsRole() {
        if (isDefaultSmsApp()) return
        val started = DefaultSmsRole.request(this, REQUEST_DEFAULT_SMS_ROLE)
        if (!started) Toast.makeText(this, "This device can't switch the default SMS app.", Toast.LENGTH_LONG).show()
    }

    private fun openConversation(address: String, body: String = "") {
        if (::scrollView.isInitialized) {
            restoreScrollY = scrollView.scrollY
            scrollY = scrollView.scrollY
        }
        startActivity(
            Intent(this, ConversationActivity::class.java)
                .putExtra(SmsAddresses.EXTRA_ADDRESS, address)
                .putExtra(SmsAddresses.EXTRA_BODY, body)
        )
    }

    private fun loadInboxMessages(
        classified: List<StoredSms>,
        page: Int,
        pageSize: Int,
        starredOnly: Boolean = false,
        resolveContactNames: Boolean = true
    ): List<InboxItem> {
        val directory = ContactDirectory(this)
        val manualLabels = SmsHistoryStore(this).manualClassifications()
        val aiLabels = runCatching { MessageClassificationStore(this).latestBySender() }.getOrDefault(emptyList())
        return runCatching {
            SystemSmsStore(this).loadThreads()
                .sortedByDescending { it.date }
                .let { threads ->
                    if (starredOnly) threads.filter { isStarred(it.address) } else threads
                }
                .drop(page * pageSize)
                .take(pageSize)
                .map { thread ->
                    // A Tapback compatibility SMS has no independent spam label.
                    // Keep the conversation's most recent actual classification instead.
                    val result = classified.firstOrNull { message ->
                        message.isAdvertisement != null &&
                            SmsAddresses.same(this, message.sender, thread.address)
                    }
                    val reaction = SmsReactionStore.reactionEmoji(thread.lastMessage.body)
                    InboxItem(
                        address = thread.address,
                        title = if (resolveContactNames) directory.nameFor(thread.address) else thread.address,
                        preview = reaction?.let { "Reacted with $it" } ?: thread.preview,
                        receivedAt = thread.date,
                        isAdvertisement = manualLabels[thread.address.trim().lowercase()]
                            ?: aiLabels.firstOrNull { (sender, _) ->
                                SmsAddresses.same(this, sender, thread.address)
                            }?.second
                            ?: result?.isAdvertisement,
                        unread = thread.unreadCount
                    )
                }
        }.getOrElse {
            emptyList()
        }
    }

    private fun statusColor(isAdvertisement: Boolean?) = when (isAdvertisement) {
        false -> palette.success
        true -> palette.warning
        null -> palette.brand
    }

    private fun statusBackground(isAdvertisement: Boolean?) = when (isAdvertisement) {
        false -> palette.successContainer
        true -> palette.warningContainer
        null -> palette.brandContainer
    }

    private fun initial(sender: String) = sender.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    private fun formatTime(time: Long): String {
        val today = Calendar.getInstance()
        val date = Calendar.getInstance().apply { timeInMillis = time }
        return if (today.get(Calendar.YEAR) == date.get(Calendar.YEAR) && today.get(Calendar.DAY_OF_YEAR) == date.get(Calendar.DAY_OF_YEAR)) {
            DateFormat.getTimeInstance(DateFormat.SHORT).format(time)
        } else {
            DateFormat.getDateInstance(DateFormat.MEDIUM).format(time)
        }
    }

    private fun avatarColor(name: String): Int {
        val colors = intArrayOf(
            Color.rgb(66, 133, 244),   // Blue
            Color.rgb(234, 67, 53),    // Red
            Color.rgb(251, 188, 5),    // Yellow
            Color.rgb(52, 168, 83),    // Green
            Color.rgb(171, 71, 188),   // Purple
            Color.rgb(0, 150, 136),    // Teal
            Color.rgb(239, 108, 0),    // Orange
            Color.rgb(63, 81, 181),    // Indigo
            Color.rgb(216, 27, 96),    // Pink
            Color.rgb(0, 121, 107)     // Dark teal
        )

        val firstLetter = name.trim().firstOrNull()?.uppercaseChar()?.code ?: 0

        return colors[Math.floorMod(firstLetter, colors.size)]
    }

    private fun label(text: String, size: Float, color: Int, style: Int = Typeface.NORMAL) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setTypeface(Typeface.DEFAULT, style)
    }

    private fun iosIcon(symbol: String, color: Int): Drawable = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun draw(canvas: Canvas) {
            val bounds = bounds
            val save = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f)

            when (symbol) {
                "compose" -> {
                    canvas.drawRoundRect(RectF(4f, 4f, 17f, 20f), 2f, 2f, paint)
                    val pencil = Path().apply {
                        moveTo(8f, 16f)
                        lineTo(17.5f, 6.5f)
                        lineTo(20f, 9f)
                        lineTo(10.5f, 18.5f)
                        lineTo(7.5f, 19.5f)
                        close()
                    }
                    canvas.drawPath(pencil, paint)
                }
                "settings" -> {
                    canvas.drawCircle(12f, 12f, 6.7f, paint)
                    canvas.drawCircle(12f, 12f, 2.6f, paint)
                    for (angle in 0 until 360 step 45) {
                        val radians = Math.toRadians(angle.toDouble())
                        val x1 = 12f + (8.2 * kotlin.math.cos(radians)).toFloat()
                        val y1 = 12f + (8.2 * kotlin.math.sin(radians)).toFloat()
                        val x2 = 12f + (10.4 * kotlin.math.cos(radians)).toFloat()
                        val y2 = 12f + (10.4 * kotlin.math.sin(radians)).toFloat()
                        canvas.drawLine(x1, y1, x2, y2, paint)
                    }
                }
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

    private fun rounded(color: Int, radius: Int, strokeColor: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        strokeColor?.let { setStroke(dp(1), it) }
    }

    private fun marginParams(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(0, dp(top), 0, dp(bottom)) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private data class InboxItem(
        val address: String,
        val title: String,
        val preview: String,
        val receivedAt: Long,
        val isAdvertisement: Boolean?,
        val unread: Int
    )

    private enum class MessageFilter(val title: String) { ALL("All"), KEEP("Safe"), ADVERTISEMENTS("Filtered"), STARRED("Stars") }

    private data class Palette(val dark: Boolean) {
        val isLight = !dark
        val background = Color.parseColor(if (dark) "#10131A" else "#F8F9FF")
        val surface = Color.parseColor(if (dark) "#1C2029" else "#FFFFFF")
        val surfaceVariant = Color.parseColor(if (dark) "#2A303B" else "#EDF1F9")
        val text = Color.parseColor(if (dark) "#E5EAF5" else "#1A1B20")
        val textSecondary = Color.parseColor(if (dark) "#BFC5D2" else "#5B606C")
        val outline = Color.parseColor(if (dark) "#323946" else "#E2E6EE")
        val brand = Color.parseColor(if (dark) "#A8C7FA" else "#0B57D0")
        val brandContainer = Color.parseColor(if (dark) "#273A58" else "#D3E3FD")
        val success = Color.parseColor(if (dark) "#8BE0B2" else "#137333")
        val successContainer = Color.parseColor(if (dark) "#183B2B" else "#D7F5E2")
        val warning = Color.parseColor(if (dark) "#FFD18C" else "#A84300")
        val warningContainer = Color.parseColor(if (dark) "#4A3117" else "#FFF0DB")
    }

    private fun showManualClassificationDialog(message: InboxItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Classify Conversation")
            .setMessage("Select the classification for ${message.title}")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Advertisement") { _, _ ->
                SmsHistoryStore(this).setManualClassification(message.address, true)
                refreshInbox()
            }
            .setNeutralButton("Safe") { _, _ ->
                SmsHistoryStore(this).setManualClassification(message.address, false)
                refreshInbox()
            }
            .show()
    }

    private companion object {
        const val REQUEST_APP_PERMISSIONS = 100
        const val REQUEST_DEFAULT_SMS_ROLE = 101
        const val PREFERENCES_NAME = "ui_preferences"
        const val DARK_MODE_KEY = "dark_mode"
        const val THEME_MODE_KEY = "theme_mode"
        const val MAX_VISIBLE_THREADS = 30
        const val SEARCH_DEBOUNCE_MS = 250L

        const val ASKED_DEFAULT_ROLE = "asked_default_sms_role"
        const val ASKED_EXTRA_PERMISSIONS = "asked_extra_permissions"
        const val STATE_FILTER = "filter"
        const val STATE_SCROLL = "scroll"
    }
}
