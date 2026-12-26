package com.example.msgguard.ui.activities

import android.Manifest
import android.content.Context
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.msgguard.worker.DeleteAdvertisementMessagesWorker
import com.example.msgguard.worker.FullClassificationWorker

/** Dedicated settings screen for appearance and device-wide message actions. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var palette: Palette
    private lateinit var content: LinearLayout
    private lateinit var classificationProgress: ProgressBar
    private lateinit var classificationStatus: TextView
    private lateinit var deleteProgress: ProgressBar
    private lateinit var deleteStatus: TextView
    private lateinit var deleteConfirmation: LinearLayout
    private lateinit var deleteButton: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        renderPage()
        observeBackgroundWork()
    }

    private fun renderPage() {
        palette = Palette(isDarkMode())
        configureSystemBars()

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(32))
            setBackgroundColor(palette.background)
        }

        content.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            addView(TextView(this@SettingsActivity).apply {
                text = "‹"
                textSize = 34f
                gravity = Gravity.CENTER
                setTextColor(palette.text)
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(dp(42), dp(48)))
            addView(text("Settings", 28f, palette.text, Typeface.BOLD).apply {
                setPadding(dp(8), 0, 0, 0)
            })
        })

        content.addView(text("Appearance", 18f, palette.text, Typeface.BOLD), params(top = 24, bottom = 10))
        content.addView(appearanceCard())
        content.addView(languageCard(), params(top = 14))
        content.addView(iconCard(), params(top = 14))

        content.addView(text("Message management", 18f, palette.text, Typeface.BOLD), params(top = 28, bottom = 10))
        content.addView(classificationCard())
        content.addView(deleteAdsCard(), params(top = 14))

        content.addView(text(
            if (isDefaultSmsApp()) "MsgGuard is your default SMS app" else "Set MsgGuard as your default SMS app to manage and delete messages",
            13f, palette.secondary
        ).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(24), dp(12), dp(4))
        })

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.background)
            addView(content, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        })
    }

    private fun appearanceCard(): View = card().apply {
        addView(text("Theme", 16f, palette.text, Typeface.BOLD))
        addView(text("Choose a theme or follow your phone's appearance.", 13f, palette.secondary), params(top = 4, bottom = 14))
        val selected = getThemeMode()
        addView(LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEachIndexed { index, item ->
                addView(text(item.second, 13f, if (selected == item.first) Color.WHITE else palette.text, Typeface.BOLD).apply {
                    gravity = Gravity.CENTER
                    background = rounded(if (selected == item.first) palette.accent else palette.surfaceVariant, 14)
                    setPadding(dp(8), dp(11), dp(8), dp(11))
                    setOnClickListener {
                        getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                            .edit().putString(THEME_MODE_KEY, item.first).apply()
                        renderPage()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = dp(8)
                })
            }
        })
    }

    
    private fun languageCard(): View = card().apply {
        addView(text(getString(com.example.msgguard.R.string.language_title), 16f, palette.text, Typeface.BOLD))
        addView(text(getString(com.example.msgguard.R.string.language_description), 13f, palette.secondary), params(top = 4, bottom = 14))

        val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
            .substringBefore("-").ifBlank { "en" }
        val options = listOf(
            "en" to getString(com.example.msgguard.R.string.language_english),
            "fa" to getString(com.example.msgguard.R.string.language_persian),
            "hy" to getString(com.example.msgguard.R.string.language_armenian)
        )
        addView(LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            options.forEach { (code, label) ->
                addView(text(
                    (if (current == code) "✓  " else "") + label,
                    14f,
                    if (current == code) palette.accent else palette.text,
                    if (current == code) Typeface.BOLD else Typeface.NORMAL
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    background = rounded(
                        if (current == code) palette.surfaceVariant else palette.surface,
                        12,
                        if (current == code) palette.accent else palette.outline
                    )
                    setOnClickListener {
                        if (current != code) {
                            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(code))
                        }
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (code != "en") topMargin = dp(8) })
            }
        })
    }

    private fun iconCard(): View = card().apply {
        addView(text("App icon", 16f, palette.text, Typeface.BOLD))
        addView(text("Choose which icon appears on your home screen.", 13f, palette.secondary), params(top = 4, bottom = 14))
        val aiSelected = isAiLauncherEnabled()
        addView(LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf("AI icon" to true, "Classic icon" to false).forEachIndexed { index, option ->
                addView(text(option.first, 13f, if (aiSelected == option.second) Color.WHITE else palette.text, Typeface.BOLD).apply {
                    gravity = Gravity.CENTER
                    background = rounded(if (aiSelected == option.second) palette.accent else palette.surfaceVariant, 14)
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                    setOnClickListener {
                        setLauncherIcon(option.second)
                        renderPage()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = dp(8)
                })
            }
        })
    }

    private fun isAiLauncherEnabled(): Boolean {
        val component = ComponentName(this, "$packageName.ui.activities.LauncherAi")
        return packageManager.getComponentEnabledSetting(component) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    private fun setLauncherIcon(useAi: Boolean) {
        val aiComponent = ComponentName(this, "$packageName.ui.activities.LauncherAi")
        val originalComponent = ComponentName(this, "$packageName.ui.activities.LauncherOriginal")
        val selected = if (useAi) aiComponent else originalComponent
        val other = if (useAi) originalComponent else aiComponent

        packageManager.setComponentEnabledSetting(
            selected,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
        packageManager.setComponentEnabledSetting(
            other,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
        Toast.makeText(this, "App icon updated. Your launcher may take a moment to refresh.", Toast.LENGTH_LONG).show()
    }

    private fun classificationCard(): View = card().apply {
        addView(text("Classify all messages with AI", 16f, palette.text, Typeface.BOLD))
        addView(text(
            "Check every incoming SMS on this device using MsgGuard's on-device AI. This runs in the background, and progress stays visible in your notifications.",
            13f, palette.secondary
        ), params(top = 5, bottom = 14))
        addView(actionText("Start classification") {
            if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this@SettingsActivity, "Allow SMS access in Android app permissions first.", Toast.LENGTH_LONG).show()
                return@actionText
            }
            val request = OneTimeWorkRequestBuilder<FullClassificationWorker>().build()
            WorkManager.getInstance(this@SettingsActivity).enqueueUniqueWork(
                FullClassificationWorker.WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
            classificationProgress.visibility = View.VISIBLE
            classificationStatus.visibility = View.VISIBLE
            classificationStatus.text = "Preparing messages…"
        })
        classificationProgress = ProgressBar(this@SettingsActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }
        addView(classificationProgress, params(top = 14))
        classificationStatus = text("", 12f, palette.secondary).apply { visibility = View.GONE }
        addView(classificationStatus, params(top = 6))
    }

    private fun deleteAdsCard(): View = card().apply {
        addView(text("Delete all detected ad messages", 16f, palette.text, Typeface.BOLD))
        addView(text(
            "Run AI classification first, then permanently remove every SMS classified as an advertisement. Deleted messages cannot be recovered.",
            13f, palette.secondary
        ), params(top = 5, bottom = 14))
        deleteButton = actionText("Delete ad messages") {
            deleteConfirmation.visibility = View.VISIBLE
        }
        addView(deleteButton)
        deleteConfirmation = LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = rounded(palette.warningSurface, 14, palette.warning)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(text("Are you sure you want to permanently delete all ad messages? This cannot be undone.", 14f, palette.text, Typeface.BOLD))
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                addView(actionText("No") { deleteConfirmation.visibility = View.GONE }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) })
                addView(actionText("Yes, delete") {
                    if (!isDefaultSmsApp()) {
                        deleteStatus.text = "Set MsgGuard as the default SMS app first."
                        deleteStatus.visibility = View.VISIBLE
                    } else {
                        deleteConfirmation.visibility = View.GONE
                        val request = OneTimeWorkRequestBuilder<DeleteAdvertisementMessagesWorker>().build()
                        WorkManager.getInstance(this@SettingsActivity).enqueueUniqueWork(
                            DeleteAdvertisementMessagesWorker.WORK_NAME,
                            ExistingWorkPolicy.KEEP,
                            request
                        )
                        deleteProgress.visibility = View.VISIBLE
                        deleteStatus.visibility = View.VISIBLE
                        deleteStatus.text = "Preparing ad messages…"
                    }
                }, LinearLayout.LayoutParams(0, dp(42), 1f))
            }, params(top = 10))
        }
        addView(deleteConfirmation, params(top = 12))
        deleteProgress = ProgressBar(this@SettingsActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }
        addView(deleteProgress, params(top = 14))
        deleteStatus = text("", 12f, palette.secondary).apply { visibility = View.GONE }
        addView(deleteStatus, params(top = 6))
    }

    private fun observeBackgroundWork() {
        val manager = WorkManager.getInstance(this)
        manager.getWorkInfosForUniqueWorkLiveData(FullClassificationWorker.WORK_NAME).observe(this) { infos ->
            val info = infos.firstOrNull() ?: return@observe
            val progress = if (info.state == WorkInfo.State.SUCCEEDED) info.outputData else info.progress
            val percent = progress.getInt(FullClassificationWorker.KEY_PERCENT, 0)
            val processed = progress.getInt(FullClassificationWorker.KEY_PROCESSED, 0)
            val total = progress.getInt(FullClassificationWorker.KEY_TOTAL, 0)
            classificationProgress.visibility = View.VISIBLE
            classificationStatus.visibility = View.VISIBLE
            classificationProgress.progress = percent
            classificationStatus.text = when (info.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Waiting to start…"
                WorkInfo.State.RUNNING -> "$processed of $total incoming messages classified ($percent%)"
                WorkInfo.State.SUCCEEDED -> "Completed: $processed of $total incoming messages classified."
                WorkInfo.State.FAILED -> "Classification failed. You can try again."
                WorkInfo.State.CANCELLED -> "Classification cancelled."
            }
        }

        manager.getWorkInfosForUniqueWorkLiveData(DeleteAdvertisementMessagesWorker.WORK_NAME).observe(this) { infos ->
            val info = infos.firstOrNull() ?: return@observe
            val progress = if (info.state == WorkInfo.State.SUCCEEDED) info.outputData else info.progress
            val percent = progress.getInt(DeleteAdvertisementMessagesWorker.KEY_PERCENT, 0)
            val deleted = progress.getInt(DeleteAdvertisementMessagesWorker.KEY_DELETED, 0)
            val total = progress.getInt(DeleteAdvertisementMessagesWorker.KEY_TOTAL, 0)
            deleteProgress.visibility = View.VISIBLE
            deleteStatus.visibility = View.VISIBLE
            deleteProgress.progress = percent
            deleteStatus.text = when (info.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Waiting to delete…"
                WorkInfo.State.RUNNING -> "$deleted of $total ad messages deleted ($percent%)"
                WorkInfo.State.SUCCEEDED -> "Finished: $deleted of $total ad messages deleted."
                WorkInfo.State.FAILED -> "Deletion failed. Check that MsgGuard is the default SMS app."
                WorkInfo.State.CANCELLED -> "Deletion cancelled."
            }
        }
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = rounded(palette.surface, 20, palette.outline)
    }

    private fun actionText(title: String, action: () -> Unit) = text(
        title, 14f, Color.WHITE, Typeface.BOLD
    ).apply {
        gravity = Gravity.CENTER
        background = rounded(palette.accent, 13)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setOnClickListener { action() }
    }

    private fun text(value: String, size: Float, color: Int, style: Int = Typeface.NORMAL) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setTypeface(Typeface.DEFAULT, style)
        }

    private fun params(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(0, dp(top), 0, dp(bottom)) }

    private fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun getThemeMode(): String {
        val preferences = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        if (preferences.contains(THEME_MODE_KEY)) return preferences.getString(THEME_MODE_KEY, "system") ?: "system"
        if (preferences.contains(LEGACY_DARK_MODE_KEY)) {
            return if (preferences.getBoolean(LEGACY_DARK_MODE_KEY, false)) "dark" else "light"
        }
        return "system"
    }

    private fun isDarkMode(): Boolean = when (getThemeMode()) {
        "dark" -> true
        "light" -> false
        else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private fun isDefaultSmsApp() = android.provider.Telephony.Sms.getDefaultSmsPackage(this) == packageName

    private fun configureSystemBars() {
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (palette.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !palette.dark) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private data class Palette(val dark: Boolean) {
        val background = Color.parseColor(if (dark) "#10131A" else "#F8F9FF")
        val surface = Color.parseColor(if (dark) "#1C2029" else "#FFFFFF")
        val surfaceVariant = Color.parseColor(if (dark) "#2A303B" else "#EDF1F9")
        val text = Color.parseColor(if (dark) "#E5EAF5" else "#1A1B20")
        val secondary = Color.parseColor(if (dark) "#BFC5D2" else "#5B606C")
        val outline = Color.parseColor(if (dark) "#323946" else "#E2E6EE")
        val accent = Color.parseColor(if (dark) "#3769A8" else "#0B57D0")
        val warning = Color.parseColor(if (dark) "#FFD18C" else "#A84300")
        val warningSurface = Color.parseColor(if (dark) "#4A3117" else "#FFF0DB")
    }

    companion object {
        private const val PREFERENCES_NAME = "ui_preferences"
        private const val THEME_MODE_KEY = "theme_mode"
        private const val LEGACY_DARK_MODE_KEY = "dark_mode"
    }
}
