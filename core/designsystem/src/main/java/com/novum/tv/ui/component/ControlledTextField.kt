package com.novum.tv.ui.component

import androidx.compose.foundation.text.KeyboardActionScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction

/** State-based editor with the shared fields' existing controlled String contract. */
class ControlledTextField internal constructor(
    val state: TextFieldState,
    val inputTransformation: InputTransformation,
)

@Composable
fun rememberControlledTextField(
    value: String,
    onValueChange: (String) -> Unit,
    inputTransformation: InputTransformation? = null,
): ControlledTextField {
    val state = remember { TextFieldState(value) }
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentTransformation by rememberUpdatedState(inputTransformation)
    val field = remember(state) {
        ControlledTextField(state, InputTransformation {
            currentTransformation?.let { with(it) { transformInput() } }
            if (!asCharSequence().contentEquals(originalText)) {
                // IME actions can arrive before another frame; publish accepted user input now.
                currentOnValueChange(asCharSequence().toString())
            }
        })
    }
    // Observe local edits too, so a caller rejecting an edit can restore its unchanged value.
    val text = state.text.toString()
    SideEffect {
        if (text != value) {
            state.edit {
                val cursor = selection
                replace(0, length, value)
                selection = TextRange(cursor.start.coerceAtMost(length), cursor.end.coerceAtMost(length))
            }
        }
    }
    return field
}

/** Keeps custom actions and KeyboardActionScope.defaultKeyboardAction available to callers. */
@Composable
fun KeyboardActions.asKeyboardActionHandler(imeAction: ImeAction): KeyboardActionHandler {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return KeyboardActionHandler { performDefaultAction ->
        val action = when (imeAction) {
            ImeAction.Done -> onDone
            ImeAction.Go -> onGo
            ImeAction.Next -> onNext
            ImeAction.Previous -> onPrevious
            ImeAction.Search -> onSearch
            ImeAction.Send -> onSend
            else -> null
        }
        if (action == null) performDefaultAction()
        else action(object : KeyboardActionScope {
            override fun defaultKeyboardAction(imeAction: ImeAction) {
                when (imeAction) {
                    ImeAction.Next -> { focus.moveFocus(FocusDirection.Next) }
                    ImeAction.Previous -> { focus.moveFocus(FocusDirection.Previous) }
                    ImeAction.Done -> keyboard?.hide()
                }
            }
        })
    }
}
