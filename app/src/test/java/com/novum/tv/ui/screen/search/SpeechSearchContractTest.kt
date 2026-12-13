package com.novum.tv.ui.screen.search

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.speech.RecognizerIntent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SpeechSearchContractTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val contract = SpeechSearchContract()

    @Test
    fun delegatesRecordingToAnOptionalSystemActivity() {
        assertFalse(isSpeechSearchAvailable(context))
        installTestSpeechRecognizer(context)
        assertTrue(isSpeechSearchAvailable(context))
        val intent = contract.createIntent(context, Unit)
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, intent.action)
        assertEquals(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM, intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))
        assertEquals(1, intent.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0))
        assertEquals("请说出片名或剧名", intent.getStringExtra(RecognizerIntent.EXTRA_PROMPT))
        assertTrue("No microphone permission belongs to this activity-based integration", context.packageManager
            .getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().none { it == android.Manifest.permission.RECORD_AUDIO })
    }

    @Test
    fun returnsTheFirstUsablePhraseAndPreservesCancellationAsASeparateOutcome() {
        val data = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(" ", "  三体  ", "另一种结果"))
        assertEquals(SpeechSearchResult.Recognized("三体"), contract.parseResult(Activity.RESULT_OK, data))
        assertEquals(SpeechSearchResult.Cancelled, contract.parseResult(Activity.RESULT_CANCELED, data))
        assertEquals(SpeechSearchResult.Empty, contract.parseResult(Activity.RESULT_OK, null))
        assertEquals(SpeechSearchResult.Empty, contract.parseResult(Activity.RESULT_OK, Intent()
            .putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("", " "))))
    }
}

internal fun installTestSpeechRecognizer(context: android.content.Context) {
    shadowOf(context.packageManager).addResolveInfoForIntent(
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH),
        ResolveInfo().apply {
            isDefault = true
            activityInfo = ActivityInfo().apply {
                packageName = "com.novum.test.speech"
                name = "com.novum.test.speech.RecognitionActivity"
                exported = true
                enabled = true
                applicationInfo = ApplicationInfo().apply { packageName = "com.novum.test.speech"; enabled = true }
            }
        },
    )
}
