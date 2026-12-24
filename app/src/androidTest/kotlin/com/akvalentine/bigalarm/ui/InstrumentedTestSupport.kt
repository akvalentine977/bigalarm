package com.akvalentine.bigalarm.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.akvalentine.bigalarm.alarm.SystemAlarms
import kotlinx.coroutines.CompletableDeferred
import org.junit.rules.ExternalResource
import java.util.Locale

/**
 * Runs [content] with US English resources and configuration, so tests that match on the Wear
 * components' localized labels ("Confirm", "January", "Day, 10") do not depend on the device's
 * language. Use together with [EnglishLocaleRule], which covers java.time / java.util formatting.
 */
@Composable
fun InEnglish(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.US) }
    CompositionLocalProvider(
        LocalContext provides context.createConfigurationContext(config),
        LocalConfiguration provides config,
        content = content,
    )
}

/** Sets the JVM default locale to US English for one test and restores it afterwards. */
class EnglishLocaleRule : ExternalResource() {
    private var saved: Locale? = null

    override fun before() {
        saved = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    override fun after() {
        saved?.let(Locale::setDefault)
    }
}

/**
 * [SystemAlarms] that registers nothing with the system and counts calls. If [gate] is set,
 * [rescheduleAll] waits for it, which holds a write "in flight" for as long as a test needs.
 */
class RecordingSystemAlarms(private val gate: CompletableDeferred<Unit>? = null) : SystemAlarms {
    @Volatile var reschedules = 0
        private set
    val cancels = mutableListOf<Long>()

    override suspend fun rescheduleAll() {
        gate?.await()
        reschedules++
    }

    override suspend fun cancel(alarmId: Long) {
        cancels += alarmId
    }
}
