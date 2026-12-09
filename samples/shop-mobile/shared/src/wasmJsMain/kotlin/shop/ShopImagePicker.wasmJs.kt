package shop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import stapel.ui.BrowserImagePicker
import stapel.ui.StapelImagePicker

/** The web: the browser's file dialog, plus pictures dropped on the page or pasted into it (stapel-ui). */
@Composable
actual fun platformImagePicker(): StapelImagePicker = remember { BrowserImagePicker() }
