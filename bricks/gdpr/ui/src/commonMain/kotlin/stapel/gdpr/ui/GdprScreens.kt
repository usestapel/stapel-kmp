package stapel.gdpr.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.datetime.TimeZone
import stapel.gdpr.SignInClosure
import stapel.gdpr.presentation.CloseAccountIntent
import stapel.gdpr.presentation.CloseAccountState
import stapel.gdpr.presentation.SignInClosureIntent

/**
 * The screen table: every closure screen as a stateless composable of the presenter's state. A project replaces one
 * by delegation: `object MyScreens : GdprScreens by DefaultGdprScreens { … }`.
 */
@Stable
public interface GdprScreens {
    /** The privacy page. */
    @Composable
    public fun Privacy(state: CloseAccountState, onIntent: (CloseAccountIntent) -> Unit)

    /** The question before the account is closed, over the page. */
    @Composable
    public fun Confirm(state: CloseAccountState, onIntent: (CloseAccountIntent) -> Unit)

    /** What the sign-in screen says of a closure; draws nothing for [SignInClosure.None]. */
    @Composable
    public fun OnSignIn(state: SignInClosure, onIntent: (SignInClosureIntent) -> Unit)
}

/** This library's screens. */
public object DefaultGdprScreens : GdprScreens {
    /** [PrivacyScreen]. */
    @Composable
    override fun Privacy(state: CloseAccountState, onIntent: (CloseAccountIntent) -> Unit) {
        PrivacyScreen(state, onIntent)
    }

    /** [ConfirmCloseDialog]. */
    @Composable
    override fun Confirm(state: CloseAccountState, onIntent: (CloseAccountIntent) -> Unit) {
        ConfirmCloseDialog(state, onIntent)
    }

    /** [SignInClosurePanel]. */
    @Composable
    override fun OnSignIn(state: SignInClosure, onIntent: (SignInClosureIntent) -> Unit) {
        SignInClosurePanel(state, onIntent)
    }
}

/** The screen table the bindings draw through; [DefaultGdprScreens] unless a project provides its own. */
public val LocalGdprScreens: ProvidableCompositionLocal<GdprScreens> = staticCompositionLocalOf { DefaultGdprScreens }

/** The time zone the closing date is shown in; the brick provides the person's. */
public val LocalGdprTimeZone: ProvidableCompositionLocal<TimeZone> = staticCompositionLocalOf { TimeZone.UTC }

/** Stable test tags of the default screens. */
public object GdprTestTags {
    /** The privacy page root. */
    public const val PRIVACY: String = "gdpr.privacy"

    /** Opens the question. */
    public const val CLOSE: String = "gdpr.closure.close"

    /** The question. */
    public const val CONFIRM: String = "gdpr.closure.confirm"

    /** "I understand". */
    public const val CONFIRM_UNDERSTOOD: String = "gdpr.closure.confirm.understood"

    /** Confirms. */
    public const val CONFIRM_OK: String = "gdpr.closure.confirm.ok"

    /** Keeps the account. */
    public const val CONFIRM_CANCEL: String = "gdpr.closure.confirm.cancel"

    /** What came of the closing, or why it did not start. */
    public const val STATUS: String = "gdpr.closure.status"

    /** Asks what became of a closing without an answer. */
    public const val RECHECK: String = "gdpr.closure.recheck"

    /** The panel on the sign-in screen. */
    public const val ON_SIGN_IN: String = "gdpr.sign_in"

    /** Cancels the closure there. */
    public const val CANCEL: String = "gdpr.sign_in.cancel"

    /** Why the last attempt to cancel failed. */
    public const val CANCEL_ERROR: String = "gdpr.sign_in.error"
}
