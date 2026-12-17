package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi

/** [ComposeUiTest.setContent] with test tags on, as an app's tests get them from `stapel-ui-testing`. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.setStapelContent(content: @Composable () -> Unit) {
    setContent { CompositionLocalProvider(LocalStapelTestTags provides true, content = content) }
}
