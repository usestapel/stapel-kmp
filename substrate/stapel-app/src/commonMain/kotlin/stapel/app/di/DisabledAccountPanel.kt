package stapel.app.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import stapel.session.SignInIdentifier

/**
 * What a brick shows on the sign-in screen about a disabled account, e.g. a closure that can still be cancelled.
 * The brick binds one in its modules; the brick that owns sign-in draws it at every step, when there is one.
 */
@Stable
public interface DisabledAccountPanel {
    /**
     * The panel; draws nothing when it has nothing to say.
     *
     * @param refused what was typed into the sign-in the server has just refused because the account is disabled;
     *   null while none is. A panel may also speak of the session that has just ended.
     * @param onResolved the account is no longer disabled: the sign-in screen drops the refusal.
     */
    @Composable
    public fun Content(refused: SignInIdentifier?, onResolved: () -> Unit)
}
