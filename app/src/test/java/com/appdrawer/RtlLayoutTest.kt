package com.appdrawer

import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import com.appdrawer.ui.AppDrawerTheme
import com.appdrawer.ui.InfoCard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression: on a Hebrew phone the home card read "apps · all up to date 1" (the whole UI was mirrored
 * right-to-left, and English lines starting with a number came out reversed).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text layout, so bidi ordering is what a phone does
@Config(qualifiers = "iw-rIL", sdk = [34], application = android.app.Application::class)
class RtlLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun uiStaysLeftToRightOnAHebrewPhone() {
        compose.setContent {
            AppDrawerTheme { Text(LocalLayoutDirection.current.name, Modifier.testTag("dir")) }
        }
        compose.onNodeWithText("Ltr").assertExists()
    }

    @Test fun homeCardSubtitleIsNotReversed() {
        compose.setContent {
            AppDrawerTheme { InfoCard("Connected to GitHub", "1 apps · all up to date") }
        }
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("1 apps · all up to date").fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertEquals(ResolvedTextDirection.Ltr, results.single().getParagraphDirection(0))
        // The number stays at the start of the line, on the left.
        assertEquals(true, results.single().getHorizontalPosition(0, true) < results.single().getHorizontalPosition(3, true))
    }
}
