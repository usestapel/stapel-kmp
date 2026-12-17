package stapel.app.di

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun Modifier.testTagRoot(on: Boolean): Modifier = if (on) semantics { testTagsAsResourceId = true } else this
