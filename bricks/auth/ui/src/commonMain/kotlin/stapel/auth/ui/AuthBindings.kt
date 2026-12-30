package stapel.auth.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import stapel.auth.StapelAuth
import stapel.app.di.DisabledAccountPanel
import stapel.auth.error.AuthError
import stapel.auth.error.AuthErrorReason
import stapel.auth.model.AuthMethod
import stapel.auth.model.AuthMethodId
import stapel.auth.model.OtpChannel
import stapel.auth.model.RemovedCredential
import stapel.auth.model.SessionDevice
import stapel.auth.model.TotpProof
import stapel.auth.model.DeviceType
import stapel.auth.presentation.AuthEffect
import stapel.auth.presentation.ChallengeIntent
import stapel.auth.presentation.ChallengeStep
import stapel.auth.presentation.GuestIntent
import stapel.auth.presentation.GuestPresenter
import stapel.auth.presentation.GuestState
import stapel.auth.presentation.MethodChooserIntent
import stapel.auth.presentation.MethodChooserPresenter
import stapel.auth.presentation.MethodChooserState
import stapel.auth.presentation.OtpSignInIntent
import stapel.auth.presentation.OtpSignInPresenter
import stapel.auth.presentation.OtpSignInState
import stapel.auth.presentation.PasswordRegisterIntent
import stapel.auth.presentation.PasswordRegisterPresenter
import stapel.auth.presentation.PasswordRegisterState
import stapel.auth.presentation.PasswordRegistration
import stapel.auth.presentation.PasswordSignInIntent
import stapel.auth.presentation.PasswordSignInPresenter
import stapel.auth.presentation.PasswordSignInState
import stapel.auth.presentation.SessionsIntent
import stapel.auth.presentation.SessionsPresenter
import stapel.auth.presentation.SetPasswordIntent
import stapel.auth.presentation.SetPasswordPresenter
import stapel.auth.presentation.SetPasswordState
import stapel.auth.presentation.SignOutIntent
import stapel.auth.presentation.SignOutPresenter
import stapel.auth.presentation.SignOutState
import stapel.auth.session.AuthState
import stapel.auth.session.SignOutReason
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.session.Erasure
import stapel.session.SignInIdentifier
import stapel.result.TransportFailure
import stapel.result.state.map
import stapel.result.state.Resource
import stapel.ui.PaneMeasure
import stapel.ui.StapelPage
import kotlin.reflect.KClass
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Creates this library's presenters for `rememberPresenter` from one [StapelAuth]; other types go
 * to [next] (the app's own factory, e.g. a Koin one). The auth bindings install it themselves, so an
 * app without a presenter factory needs no wiring.
 */
public class AuthPresenterFactory(private val auth: StapelAuth, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The auth presenter of [type] over this factory's [StapelAuth], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        MethodChooserPresenter::class -> MethodChooserPresenter(auth, context)
        OtpSignInPresenter::class -> OtpSignInPresenter(auth, context)
        PasswordSignInPresenter::class -> PasswordSignInPresenter(auth, context)
        PasswordRegisterPresenter::class -> PasswordRegisterPresenter(auth, context)
        GuestPresenter::class -> GuestPresenter(auth, context)
        SignOutPresenter::class -> SignOutPresenter(auth, context)
        SessionsPresenter::class -> SessionsPresenter(auth, context)
        SetPasswordPresenter::class -> SetPasswordPresenter(auth, context)
        else -> next?.create(type, context, args) ?: error("AuthPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides an [AuthPresenterFactory] over [auth] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideAuthPresenters(auth: StapelAuth, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(auth, outer) { AuthPresenterFactory(auth, outer) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/** The notice the sign-in screen shows for how the last session ended. */
public fun SignOutReason.toNotice(): AuthNotice = when (this) {
    SignOutReason.UserRequested -> AuthNotice.SignedOut
    SignOutReason.Revoked, SignOutReason.AccountChanged -> AuthNotice.SignedOutElsewhere
    SignOutReason.AccountDisabled -> AuthNotice.AccountDisabled
    SignOutReason.OtherTab -> AuthNotice.SignedOutInOtherTab
    SignOutReason.StorageLost -> AuthNotice.NotKept
    SignOutReason.Expired, SignOutReason.Other -> AuthNotice.SessionExpired
}

/**
 * The notice the sign-in screen shows: that of the reason, unless a sign-out (in this run or before it) left the sign-in on the
 * device. Null when no session ended.
 */
public fun AuthState.SignedOut.toNotice(): AuthNotice? = when {
    reason != null && reason != SignOutReason.UserRequested -> reason?.toNotice()
    erasure == Erasure.Pending -> AuthNotice.NotErased
    erasure == Erasure.Failed -> AuthNotice.MayReturn
    else -> reason?.toNotice()
}

internal fun AuthMethodId.toSignInMethod(): SignInMethod? = when (this) {
    AuthMethodId.Email -> SignInMethod.Email
    AuthMethodId.Phone -> SignInMethod.Phone
    AuthMethodId.Password -> SignInMethod.Password
    else -> null
}

private fun List<AuthMethod>.methods(): List<SignInMethod> = mapNotNull { it.id.toSignInMethod() }.distinct()

private fun SignInMethod.channel(): OtpChannel = if (this == SignInMethod.Phone) OtpChannel.Phone else OtpChannel.Email

private fun OtpChannel.method(): SignInMethod = if (this == OtpChannel.Phone) SignInMethod.Phone else SignInMethod.Email

internal fun ChallengeStep.toStep(): SignInStep = when (this) {
    is ChallengeStep.Totp -> SignInStep.Totp(TotpChallengeState(submitting = submitting, error = error))
    is ChallengeStep.ForcedPasswordChange -> SignInStep.ForcedPasswordChange(ForcedPasswordChangeState(submitting, error))
    is ChallengeStep.MfaEnrollRequired -> SignInStep.MfaEnrollRequired
}

internal fun OtpSignInState.toStep(method: SignInMethod): SignInStep = when (this) {
    is OtpSignInState.Idle -> SignInStep.Form(identifier = identifier.takeIf { channel.method() == method }.orEmpty())
    is OtpSignInState.Requesting -> SignInStep.Form(busy = true, identifier = identifier)
    is OtpSignInState.RequestFailed -> SignInStep.Form(error = error, fieldErrors = fieldOf(error), identifier = identifier)
    is OtpSignInState.CodeSent -> SignInStep.Code(OtpCodeState(channel.method(), maskedTarget, codeLength, resendIn, isMock, verifying, error))
    is OtpSignInState.Locked -> SignInStep.Locked(LockedState(error, retryIn))
    is OtpSignInState.Challenge -> step.toStep()
    is OtpSignInState.AlreadySignedIn -> SignInStep.AlreadySignedIn(user?.let { it.email ?: it.phone ?: it.username }, busy)
    is OtpSignInState.Done -> SignInStep.Done
}

internal fun PasswordSignInState.toStep(): SignInStep = when (this) {
    PasswordSignInState.Idle -> SignInStep.Form()
    is PasswordSignInState.Authenticating -> SignInStep.Form(busy = true, identifier = login)
    is PasswordSignInState.Failed -> SignInStep.Form(error = error, identifier = login)
    is PasswordSignInState.Challenge -> step.toStep()
    is PasswordSignInState.Done -> SignInStep.Done
}

internal fun PasswordRegisterState.toStep(): SignInStep = when (this) {
    PasswordRegisterState.Checking, PasswordRegisterState.Unavailable, PasswordRegisterState.Idle -> SignInStep.Form()
    PasswordRegisterState.Registering -> SignInStep.Form(busy = true)
    is PasswordRegisterState.Failed -> fieldOf(error).let { f -> SignInStep.Form(error = error.takeIf { f.isEmpty() }, fieldErrors = f) }
    is PasswordRegisterState.Done -> SignInStep.Done
}

private fun fieldOf(error: AuthError): Map<String, stapel.result.StapelError> = error.field?.let { mapOf(it to error) }.orEmpty()

/**
 * The sign-in screen bound to the domain presenters: method chooser over the capabilities, the OTP,
 * password and registration flows, guest entry, and the notice for how the last session ended.
 * [onSignedIn] runs once a session (or a guest session) exists; when there is something the person must be told
 * (the password was removed, a contact was taken off another account), only after they have read it.
 *
 * @param clock not read: every wait is counted by the presenter, with [StapelAuth.clock].
 * @param disabledAccount what another library shows about a disabled account (a closure that can be cancelled); it
 *   is drawn at every step and told which sign-in is refused. Null: only this library's own notice.
 */
@Composable
public fun AuthSignIn(
    auth: StapelAuth,
    onSignedIn: () -> Unit,
    slots: AuthSlots = AuthSlots(),
    clock: Clock = auth.clock,
    disabledAccount: DisabledAccountPanel? = null,
) {
    ProvideAuthPresenters(auth) { BoundSignIn(auth, onSignedIn, slots, disabledAccount) }
}

/** What was typed into a sign-in the server refused because the account is disabled, at the method in use. */
internal fun disabledIdentifier(method: SignInMethod?, otp: OtpSignInState, password: PasswordSignInState): SignInIdentifier? {
    val (typed, error) = when {
        method == null -> return null
        method == SignInMethod.Password -> (password as? PasswordSignInState.Failed)?.let { SignInIdentifier(SignInIdentifier.Kind.EmailOrUsername, it.login) to it.error }
        otp is OtpSignInState.RequestFailed && otp.channel.method() == method -> otp.channel.named(otp.identifier) to otp.error
        otp is OtpSignInState.CodeSent && otp.channel.method() == method -> otp.channel.named(otp.identifier) to otp.error
        else -> null
    } ?: return null
    return typed.takeIf { error?.reason == AuthErrorReason.AccountDisabled }
}

private fun OtpChannel.named(typed: String): SignInIdentifier = SignInIdentifier(
    when (this) {
        OtpChannel.Email -> SignInIdentifier.Kind.Email
        OtpChannel.Phone -> SignInIdentifier.Kind.Phone
    },
    typed,
)

@Composable
private fun BoundSignIn(auth: StapelAuth, onSignedIn: () -> Unit, slots: AuthSlots, disabledAccount: DisabledAccountPanel?) {
    val chooser = rememberPresenter<MethodChooserPresenter>()
    val otp = rememberPresenter<OtpSignInPresenter>()
    val password = rememberPresenter<PasswordSignInPresenter>()
    val register = rememberPresenter<PasswordRegisterPresenter>()
    val guest = rememberPresenter<GuestPresenter>()
    val chooserState by chooser.collectState()
    val otpState by otp.collectState()
    val passwordState by password.collectState()
    val registerState by register.collectState()
    val guestState by guest.collectState()
    val authState by auth.session.state.collectAsState()
    var selected by rememberSaveable { mutableStateOf<SignInMethod?>(null) }
    var variant by rememberSaveable { mutableStateOf(SignInVariant.Login) }
    val scope = rememberCoroutineScope()
    val setPassword = rememberPresenter<SetPasswordPresenter>()
    var noticeDismissed by rememberSaveable { mutableStateOf(false) }
    // The next end has a reason of its own to tell, on a screen that stayed.
    LaunchedEffect(authState is AuthState.SignedOut) { if (authState !is AuthState.SignedOut) noticeDismissed = false }
    var signInAnyway by rememberSaveable { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val unopened = UnopenedSession(asking).takeIf { authState == AuthState.Undetermined && !signInAnyway }

    val removed by auth.removedCredentials.pending.collectAsState()
    val passwordRemoved = RemovedCredential.Password in removed
    val contactReleased by auth.releasedContact.pending.collectAsState()
    AttachNotices(auth)
    // The account the set-password screen was opened for; it closes when another one is signed in.
    var passwordFor by rememberSaveable { mutableStateOf<String?>(null) }
    val account = authState.accountKey()
    val settingPassword = passwordFor != null && passwordFor == account
    LaunchedEffect(account) { if (passwordFor != account) passwordFor = null }
    val telling = passwordRemoved || contactReleased || settingPassword
    var signedInWaiting by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(signedInWaiting, telling) {
        if (signedInWaiting && !telling) {
            signedInWaiting = false
            onSignedIn()
        }
    }
    // Read at the time of the effect: the answer that removed the password posted it before the effect was emitted.
    val signedIn: suspend (AuthEffect) -> Unit = { effect ->
        if (effect is AuthEffect.SignedIn) {
            if (auth.hasNotice()) signedInWaiting = true else onSignedIn()
        }
    }
    otp.CollectEffects(signedIn)
    password.CollectEffects(signedIn)
    register.CollectEffects(signedIn)
    LaunchedEffect(guestState) { if (guestState is GuestState.Done) onSignedIn() }

    val ready = chooserState as? MethodChooserState.Ready
    val loginMethods = ready?.zones?.let { MethodZones(it.main.methods(), it.bottom.methods(), it.overflow.methods()) } ?: MethodZones(emptyList())
    val registerMethods = ready?.zones?.let { z ->
        val codes = z.all.filter { it.canRegister && (it.id == AuthMethodId.Email || it.id == AuthMethodId.Phone) }.methods()
        MethodZones(codes + listOfNotNull(SignInMethod.Password.takeIf { z.passwordRegistration }))
    } ?: MethodZones(emptyList())
    val zones = if (variant == SignInVariant.Register) registerMethods else loginMethods
    val base = SignInState(zones, selected = selected, variant = variant)
    val active = base.activeMethod
    val canSetPassword = passwordManagement(auth)
    val step = when {
        active == null -> SignInStep.Form()
        active == SignInMethod.Password && variant == SignInVariant.Register -> registerState.toStep()
        active == SignInMethod.Password -> passwordState.toStep()
        else -> {
            val otpMethod = when (val s = otpState) {
                is OtpSignInState.Idle -> active
                is OtpSignInState.Requesting -> s.channel.method()
                is OtpSignInState.RequestFailed -> s.channel.method()
                is OtpSignInState.CodeSent -> s.channel.method()
                is OtpSignInState.Locked -> s.channel.method()
                is OtpSignInState.AlreadySignedIn -> s.channel.method()
                else -> active
            }
            if (otpMethod == active) otpState.toStep(active) else SignInStep.Form()
        }
    }
    val notice = (authState as? AuthState.SignedOut)?.toNotice()?.takeUnless { noticeDismissed }
    val state = base.copy(
        canRegister = registerMethods.all.isNotEmpty(),
        guest = GuestEntry(guestState == GuestState.Creating, (guestState as? GuestState.Failed)?.error)
            .takeIf { ready?.zones?.guestAvailable == true && authState !is AuthState.Guest },
        notice = notice,
        loading = chooserState == MethodChooserState.Loading,
        // No verdict on the session yet: "try again", never the form of a visitor unless the person asks for it.
        loadError = (chooserState as? MethodChooserState.Failed)?.error
            ?: AuthError.of(TransportFailure.ConnectionFailed()).takeIf { unopened != null },
        step = step,
        unopened = unopened,
    )
    val onEvent: (SignInEvent) -> Unit = { event ->
        when (event) {
            is SignInEvent.SelectMethod -> selected = event.method
            is SignInEvent.SwitchVariant -> {
                variant = event.variant
                selected = null
            }
            is SignInEvent.RequestCode -> otp.dispatch(OtpSignInIntent.RequestCode(event.method.channel(), event.identifier))
            is SignInEvent.SubmitCode -> otp.dispatch(OtpSignInIntent.SubmitCode(event.code))
            SignInEvent.Resend -> otp.dispatch(OtpSignInIntent.Resend)
            SignInEvent.EditIdentifier -> otp.dispatch(OtpSignInIntent.EditIdentifier)
            is SignInEvent.SignInWithPassword -> password.dispatch(PasswordSignInIntent.SignIn(event.login, event.password))
            is SignInEvent.RegisterWithPassword ->
                register.dispatch(PasswordRegisterIntent.Register(PasswordRegistration(password = event.password, email = event.email)))
            is SignInEvent.SubmitTotp -> {
                val intent = ChallengeIntent.SubmitTotp(if (event.backup) TotpProof.BackupCode(event.code) else TotpProof.Code(event.code))
                if (active == SignInMethod.Password) password.dispatch(intent) else otp.dispatch(intent)
            }
            is SignInEvent.SubmitNewPassword -> {
                val intent = ChallengeIntent.SubmitNewPassword(event.password)
                if (active == SignInMethod.Password) password.dispatch(intent) else otp.dispatch(intent)
            }
            SignInEvent.BackToForm ->
                if (active == SignInMethod.Password) password.dispatch(PasswordSignInIntent.Reset) else otp.dispatch(OtpSignInIntent.EditIdentifier)
            SignInEvent.ContinueAsGuest -> guest.dispatch(GuestIntent.ContinueAsGuest)
            SignInEvent.ContinueSignedIn -> otp.dispatch(OtpSignInIntent.ContinueSignedIn)
            SignInEvent.SignOut -> otp.dispatch(OtpSignInIntent.SignOut)
            SignInEvent.AcknowledgePasswordRemoved -> auth.removedCredentials.acknowledge()
            SignInEvent.DismissNotice -> noticeDismissed = true
            SignInEvent.Retry -> {
                chooser.dispatch(MethodChooserIntent.Refresh)
                if (unopened != null && !asking) {
                    asking = true
                    scope.launch {
                        try {
                            auth.session.recheck()
                        } finally {
                            asking = false
                        }
                    }
                }
            }
            SignInEvent.SignInAnyway -> signInAnyway = true
        }
    }
    val screens = LocalAuthScreens.current
    if (settingPassword) {
        SetPasswordPage(auth) { passwordFor = null }
        return
    }
    val refused = if (variant == SignInVariant.Login) disabledIdentifier(active, otpState, passwordState) else null
    val withAccount = if (disabledAccount == null) slots else AuthSlots(slots.brand, slots.belowForm, slots.footer) {
        slots.account?.invoke()
        disabledAccount.Content(refused) {
            // The refusal no longer holds: back to a form that says nothing of it.
            noticeDismissed = true
            password.dispatch(PasswordSignInIntent.Reset)
            if (otpState is OtpSignInState.RequestFailed || otpState is OtpSignInState.CodeSent) otp.dispatch(OtpSignInIntent.EditIdentifier)
        }
    }
    screens.SignIn(state, onEvent, withAccount)
    // Over the screen, not one of its steps: a replaced sign-in screen need not know of a notice for it to be read.
    val unread = when {
        passwordRemoved -> AccountNotice.PasswordRemoved
        contactReleased -> AccountNotice.ContactReleased
        else -> return
    }
    screens.AccountNotice(
        AccountNoticeState(unread),
        { auth.acknowledge(unread) },
        if (canSetPassword && unread == AccountNotice.PasswordRemoved && account != null) {
            {
                setPassword.dispatch(SetPasswordIntent.Start)
                passwordFor = account
            }
        } else {
            null
        },
    )
}

internal fun SessionDevice.toRow(fallbackTime: kotlin.time.Instant): SessionRowState = SessionRowState(
    id = id,
    name = name,
    details = details,
    ipAddress = ipAddress,
    lastUsedAt = lastUsedAt ?: createdAt ?: fallbackTime,
    isCurrent = isCurrent,
    isSuspicious = isSuspicious,
    kind = when (type) {
        DeviceType.Phone -> SessionDeviceKind.Phone
        DeviceType.Tablet -> SessionDeviceKind.Tablet
        DeviceType.Desktop -> SessionDeviceKind.Desktop
        DeviceType.Api -> SessionDeviceKind.Api
        else -> SessionDeviceKind.Unknown
    },
)

/**
 * The sessions screen bound to the sessions presenter: list, revoke one (confirmed), "this was me" on
 * a suspicious session, sign out every other device (confirmed), refresh.
 */
@Composable
public fun AuthSessions(auth: StapelAuth, clock: Clock = auth.clock) {
    ProvideAuthPresenters(auth) {
        val presenter = rememberPresenter<SessionsPresenter>()
        val s by presenter.collectState()
        var confirm by rememberSaveable { mutableStateOf<String?>(null) }
        var confirmOthers by rememberSaveable { mutableStateOf(false) }
        var errorDismissed by remember(s.error) { mutableStateOf(false) }
        var passwordFor by rememberSaveable { mutableStateOf<String?>(null) }
        val setPassword = rememberPresenter<SetPasswordPresenter>()
        val removed by auth.removedCredentials.pending.collectAsState()
        val contactReleased by auth.releasedContact.pending.collectAsState()
        val authState by auth.session.state.collectAsState()
        AttachNotices(auth)
        val account = authState.accountKey()
        LaunchedEffect(account) { if (passwordFor != account) passwordFor = null }
        // The list of contacts to add is the server's, and it changes elsewhere.
        LaunchedEffect(auth) { auth.session.refreshUser() }
        if (passwordFor != null && passwordFor == account) {
            SetPasswordPage(auth) { passwordFor = null }
            return@ProvideAuthPresenters
        }
        val now = clock.now()
        val state = SessionsState(
            sessions = s.sessions.map { list -> list.map { it.toRow(now) } },
            now = now,
            busy = s.revoking + s.confirming,
            confirmRevoke = confirm,
            confirmRevokeOthers = confirmOthers,
            revokingOthers = s.revokingOthers,
            actionError = s.error?.takeUnless { errorDismissed },
            passwordRemoved = RemovedCredential.Password in removed,
            contactReleased = contactReleased,
            canSetPassword = passwordManagement(auth),
            contactsToConfirm = (authState as? AuthState.SignedIn)?.user?.contactsToConfirm.orEmpty().map { it.method() },
        )
        LocalAuthScreens.current.Sessions(state) { event ->
            when (event) {
                is SessionsEvent.AskRevoke -> confirm = event.id
                SessionsEvent.AskRevokeOthers -> confirmOthers = true
                SessionsEvent.ConfirmRevoke -> {
                    confirm?.let { presenter.dispatch(SessionsIntent.Revoke(it)) } ?: presenter.dispatch(SessionsIntent.RevokeOthers)
                    confirm = null
                    confirmOthers = false
                }
                SessionsEvent.CancelRevoke -> {
                    confirm = null
                    confirmOthers = false
                }
                is SessionsEvent.ConfirmMine -> presenter.dispatch(SessionsIntent.ConfirmMine(event.id))
                SessionsEvent.Refresh -> presenter.dispatch(SessionsIntent.Refresh)
                SessionsEvent.DismissError -> errorDismissed = true
                SessionsEvent.SetPassword -> {
                    setPassword.dispatch(SetPasswordIntent.Start)
                    passwordFor = account
                }
                is SessionsEvent.Acknowledge -> auth.acknowledge(event.notice)
            }
        }
    }
}

/** The account control bound to the session and the sign-out presenter. Draws nothing without a session. */
@Composable
public fun AuthAccountMenu(auth: StapelAuth, modifier: Modifier = Modifier, onOpen: (() -> Unit)? = null) {
    ProvideAuthPresenters(auth) {
        val presenter = rememberPresenter<SignOutPresenter>()
        val signOut by presenter.collectState()
        val state by auth.session.state.collectAsState()
        val user = when (val s = state) {
            is AuthState.SignedIn -> s.user
            is AuthState.Guest -> s.user
            else -> return@ProvideAuthPresenters
        }
        val identity = user?.let { it.email ?: it.phone ?: it.username }.orEmpty()
        PendingAccountNotice(auth)
        AccountMenu(
            identity = identity,
            isGuest = state is AuthState.Guest,
            onSignOut = { presenter.dispatch(SignOutIntent.SignOut) },
            modifier = modifier,
            onOpen = onOpen,
            signingOut = signOut is SignOutState.SigningOut,
        )
    }
}

/** Registers a screen that tells the person about the account: sign-in stays open for it. */
@Composable
private fun AttachNotices(auth: StapelAuth) {
    DisposableEffect(auth) {
        auth.removedCredentials.attach()
        auth.releasedContact.attach()
        onDispose {
            auth.removedCredentials.detach()
            auth.releasedContact.detach()
        }
    }
}

/** An unread notice while no screen that tells it is up (the sign-in screen is gone, or the app was restarted). */
@Composable
private fun PendingAccountNotice(auth: StapelAuth) {
    val removed by auth.removedCredentials.pending.collectAsState()
    val released by auth.releasedContact.pending.collectAsState()
    val removedScreens by auth.removedCredentials.screens.collectAsState()
    val releasedScreens by auth.releasedContact.screens.collectAsState()
    val notice = when {
        RemovedCredential.Password in removed && removedScreens == 0 -> AccountNotice.PasswordRemoved
        released && releasedScreens == 0 -> AccountNotice.ContactReleased
        else -> return
    }
    LocalAuthScreens.current.AccountNotice(AccountNoticeState(notice), { auth.acknowledge(notice) }, null)
}

internal fun StapelAuth.hasNotice(): Boolean = RemovedCredential.Password in removedCredentials.pending.value || releasedContact.pending.value

private fun StapelAuth.acknowledge(notice: AccountNotice) {
    when (notice) {
        AccountNotice.PasswordRemoved -> removedCredentials.acknowledge()
        AccountNotice.ContactReleased -> releasedContact.acknowledge()
    }
}

@Composable
private fun passwordManagement(auth: StapelAuth): Boolean {
    val capabilities by remember(auth) { auth.capabilities.capabilities() }.collectAsState(Resource.Loading)
    return (capabilities as? Resource.Ready)?.data?.passwordManagement == true
}

/** Who is signed in, as something a saved screen can be compared with; "" while the session names nobody. */
private fun AuthState.accountKey(): String? = when (this) {
    is AuthState.SignedIn -> accountId ?: user?.id ?: ""
    is AuthState.Guest -> accountId ?: user?.id ?: ""
    else -> null
}

/** The set-password screen in place of the one it was opened from. */
@Composable
private fun SetPasswordPage(auth: StapelAuth, close: () -> Unit) {
    val presenter = rememberPresenter<SetPasswordPresenter>()
    val screens = LocalAuthScreens.current
    val state = setPasswordState(auth)
    val onPassword = setPasswordEvents(close)
    val authState by auth.session.state.collectAsState()
    StapelPage(measure = PaneMeasure.Narrow) {
        AuthCard {
            screens.SetPassword(state) { event ->
                // Leaving after the password was set ends the notice about the removed one, for that account only.
                val done = presenter.state.value as? SetPasswordState.Done
                if (event == SetPasswordEvent.Close && done != null && done.accountId.orEmpty().equals(authState.accountKey(), ignoreCase = true)) {
                    auth.removedCredentials.acknowledge()
                }
                onPassword(event)
            }
        }
    }
}

/** The set-password presenter's state as the screen's. Opening it dispatches [SetPasswordIntent.Start]. */
@Composable
private fun setPasswordState(auth: StapelAuth): SetPasswordScreenState {
    val presenter = rememberPresenter<SetPasswordPresenter>()
    // Restored open over a new presenter (process death): nothing has started it.
    LaunchedEffect(presenter) { if (presenter.state.value == SetPasswordState.Loading) presenter.dispatch(SetPasswordIntent.Start) }
    val state by presenter.collectState()
    return state.toScreen()
}

@Composable
private fun setPasswordEvents(close: () -> Unit): (SetPasswordEvent) -> Unit {
    val presenter = rememberPresenter<SetPasswordPresenter>()
    return { event ->
        when (event) {
            is SetPasswordEvent.SendCode -> presenter.dispatch(SetPasswordIntent.SendCode(event.method.channel()))
            is SetPasswordEvent.Submit -> presenter.dispatch(SetPasswordIntent.Submit(event.code, event.password))
            SetPasswordEvent.Back -> presenter.dispatch(SetPasswordIntent.Back)
            SetPasswordEvent.Retry -> presenter.dispatch(SetPasswordIntent.Start)
            SetPasswordEvent.Close -> close()
        }
    }
}

internal fun SetPasswordState.toScreen(): SetPasswordScreenState = when (this) {
    SetPasswordState.Loading -> SetPasswordScreenState.Loading
    is SetPasswordState.LoadFailed -> SetPasswordScreenState.LoadFailed(error)
    SetPasswordState.NoContact -> SetPasswordScreenState.NoContact
    is SetPasswordState.Choose -> SetPasswordScreenState.Choose(
        targets.map { SetPasswordTarget(it.channel.method(), it.target.orEmpty()) },
        busy = sending != null,
        error = error,
    )
    is SetPasswordState.CodeSent -> SetPasswordScreenState.Code(maskedTarget, codeLength, submitting, error)
    is SetPasswordState.Done -> SetPasswordScreenState.Done
}

/** The guest wall bound to the sign-in screen's two doors. */
@Composable
public fun AuthGuestWall(onSignIn: () -> Unit, onRegister: () -> Unit, onNotNow: (() -> Unit)?) {
    LocalAuthScreens.current.GuestUpgrade(GuestUpgradeState(canDismiss = onNotNow != null)) { event ->
        when (event) {
            GuestUpgradeEvent.SignIn -> onSignIn()
            GuestUpgradeEvent.Register -> onRegister()
            GuestUpgradeEvent.NotNow -> onNotNow?.invoke()
        }
    }
}

/**
 * Signs out from code (a "sign out" button of the app's own), as [StapelAuth.signOut]. Ignored while one is under way. A sign-out
 * can take some seconds without a connection: [AuthAccountMenu] shows that it goes on, a button of the app's own should too.
 * Leaving the screen does not stop it; while `AuthConfig.confirmSignOut` still asks, it does.
 */
@Composable
public fun rememberSignOut(auth: StapelAuth): () -> Unit {
    val scope = rememberCoroutineScope()
    return remember(auth, scope) {
        var running: Job? = null
        { if (running?.isActive != true) running = scope.launch { auth.signOut() } }
    }
}
