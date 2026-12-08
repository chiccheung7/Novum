package com.novum.tv.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import com.novum.tv.ui.theme.NovumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-mdpi")
class NovumTextFieldTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun controlledFilteringRejectionAndExternalResetRemainAuthoritative() {
        val value = mutableStateOf("")
        val changes = mutableListOf<String>()
        composeRule.setContent {
            NovumTheme {
                NovumTextField(value.value, {
                    changes += it
                    value.value = it.filter(Char::isLetter).take(3)
                }, "输入")
            }
        }
        val field = composeRule.onNodeWithContentDescription("输入")
        field.performTextInput("abc123")
        field.assertTextEquals("abc")
        field.performTextInput("9")
        field.assertTextEquals("abc")
        composeRule.runOnIdle {
            assertEquals(listOf("abc123", "abc9"), changes)
            value.value = "预填"
        }
        field.assertTextEquals("预填")
        composeRule.runOnIdle {
            assertEquals("External values must not echo into onValueChange", 2, changes.size)
            value.value = ""
        }
        field.assertTextEquals("")
    }

    @Test
    fun acceptingAnEditInTheMiddlePreservesItsCursor() {
        val value = mutableStateOf("abcd")
        composeRule.setContent {
            NovumTheme { NovumTextField(value.value, { value.value = it }, "输入") }
        }
        val field = composeRule.onNodeWithContentDescription("输入")
        field.performTextInputSelection(TextRange(2))
        field.performTextInput("X")
        field.assertTextEquals("abXcd")
        assertEquals(TextRange(3), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        field.performTextInput("Y")
        field.assertTextEquals("abXYcd")
    }

    @Test
    fun searchImmediatelyAfterInputInTheSameFrameSeesTheNewValue() {
        val value = mutableStateOf("")
        val searches = mutableListOf<String>()
        composeRule.setContent {
            NovumTheme {
                NovumTextField(value.value, { value.value = it }, "搜索", imeAction = ImeAction.Search,
                    keyboardActions = KeyboardActions(onSearch = { searches += value.value }))
            }
        }
        val config = composeRule.onNodeWithContentDescription("搜索").fetchSemanticsNode().config
        val setText = checkNotNull(config[SemanticsActions.SetText].action)
        val search = checkNotNull(config[SemanticsActions.OnImeAction].action)
        composeRule.runOnUiThread {
            setText(AnnotatedString("最新内容"))
            search()
            assertEquals(listOf("最新内容"), searches)
        }
    }

    @Test
    fun passwordsRemainFullyHiddenAndDefaultNextMovesFocus() {
        val password = mutableStateOf("")
        composeRule.setContent {
            NovumTheme {
                Column {
                    NovumTextField(password.value, { password.value = it }, "密码", isPassword = true)
                    NovumTextField("", {}, "下一项")
                }
            }
        }
        val field = composeRule.onNodeWithContentDescription("密码")
        field.performTextInput("secret")
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        val layouts = mutableListOf<TextLayoutResult>()
        field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.isNotEmpty())
        assertFalse("The last typed password character must not be revealed",
            layouts.single().layoutInput.text.text.any { it in "secret" })
        field.performSemanticsAction(SemanticsActions.RequestFocus).performImeAction()
        composeRule.onNodeWithContentDescription("下一项").assertIsFocused()
        composeRule.runOnIdle { assertEquals("secret", password.value) }
    }
}
