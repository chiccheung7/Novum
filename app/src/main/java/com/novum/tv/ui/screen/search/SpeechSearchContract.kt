package com.novum.tv.ui.screen.search

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.result.contract.ActivityResultContract
import com.novum.tv.core.designsystem.R

/** Uses the system recognition activity, which owns recording and its permission flow. */
internal class SpeechSearchContract : ActivityResultContract<Unit, SpeechSearchResult>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.search_voice_prompt))
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

    override fun parseResult(resultCode: Int, intent: Intent?): SpeechSearchResult {
        if (resultCode != Activity.RESULT_OK) return SpeechSearchResult.Cancelled
        val query = intent?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull { it.isNotBlank() }?.trim()
        return if (query == null) SpeechSearchResult.Empty else SpeechSearchResult.Recognized(query)
    }
}

internal sealed interface SpeechSearchResult {
    data class Recognized(val query: String) : SpeechSearchResult
    data object Cancelled : SpeechSearchResult
    data object Empty : SpeechSearchResult
}

internal fun isSpeechSearchAvailable(context: Context): Boolean =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .resolveActivity(context.packageManager) != null
