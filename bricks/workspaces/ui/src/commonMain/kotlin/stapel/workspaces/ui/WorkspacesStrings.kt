package stapel.workspaces.ui

import stapel.i18n.I18nBundle
import stapel.i18n.PluralKey
import stapel.i18n.StringKey
import stapel.result.text.ErrorCatalog
import stapel.workspaces.api.error.WorkspacesErrorCatalog

/** Typed keys of this library's copy; the names are the web pair's, `workspaces.ui.*` is this library's own. */
public object WorkspacesStrings {
    /** "Workspaces": the title of the list. */
    public val Title: StringKey = StringKey("workspaces.nav.workspaces")

    /** "Active workspace": what the switcher is. */
    public val SwitcherLabel: StringKey = StringKey("workspaces.switcher.label")

    /** "Workspaces could not be loaded. Try again": the switcher after a failed read. */
    public val SwitcherFailed: StringKey = StringKey("workspaces.switcher.failed")

    /** "Loading workspaces…". */
    public val Loading: StringKey = StringKey("workspaces.list.loading")

    /** "{count} members". */
    public val Members: PluralKey = PluralKey("workspaces.list.member_count")

    /** "Create workspace". */
    public val Create: StringKey = StringKey("workspaces.list.create")

    /** "New workspace": the title of the form. */
    public val CreateTitle: StringKey = StringKey("workspaces.list.create_dialog.title")

    /** "Name". */
    public val CreateName: StringKey = StringKey("workspaces.list.create_dialog.name_label")

    /** An example of a name. */
    public val CreateNamePlaceholder: StringKey = StringKey("workspaces.list.create_dialog.name_placeholder")

    /** "Create workspace": sends the form. */
    public val CreateSubmit: StringKey = StringKey("workspaces.list.create_dialog.submit")

    /** "Enter a name.": why the form cannot be sent yet. */
    public val CreateNoName: StringKey = StringKey("workspaces.list.create_dialog.blocked.no_name")

    /** "You are not in a workspace yet". */
    public val NoneTitle: StringKey = StringKey("workspaces.active.none.title")

    /** What to do without a workspace when one can be created. */
    public val NoneHint: StringKey = StringKey("workspaces.active.none.hint")

    /** What to do without a workspace when none can be created. */
    public val NoneClosed: StringKey = StringKey("workspaces.list.instance_closed")

    /** What a guest is told. */
    public val GuestNotice: StringKey = StringKey("workspaces.list.guest_notice")

    /** "This workspace asks for a second factor". */
    public val SecondFactorTitle: StringKey = StringKey("workspaces.ui.second_factor.title")

    /** What to do about it. */
    public val SecondFactorHint: StringKey = StringKey("workspaces.ui.second_factor.hint")

    /** "Confirm": starts the host's second-factor step. */
    public val SecondFactorConfirm: StringKey = StringKey("workspaces.ui.second_factor.confirm")

    /** "Choose another workspace". */
    public val ChooseAnother: StringKey = StringKey("workspaces.ui.choose_another")

    /** The person is in a workspace that does not let them in. */
    public val NotAdmitted: StringKey = StringKey("workspaces.ui.not_admitted")

    /** What to do about it. */
    public val NotAdmittedHint: StringKey = StringKey("workspaces.ui.not_admitted.hint")

    /** "No access right now": a listed workspace that refused the person. */
    public val NoAccess: StringKey = StringKey("workspaces.ui.no_access")

    /** "Asks for a second factor": the same, with a way in. */
    public val AsksSecondFactor: StringKey = StringKey("workspaces.ui.asks_second_factor")

    /** "Membership suspended", when the reason is not one of those below. */
    public val Suspended: StringKey = StringKey("workspaces.ui.suspended")

    /** "Ask an owner of the workspace…": what can be done about a suspension. */
    public val SuspendedHint: StringKey = StringKey("workspaces.ui.suspended.hint")

    /** What to say of a membership suspended for [reason]; [Suspended] for a reason unknown here. */
    public fun suspended(reason: String?): StringKey =
        StringKey("workspaces.ui.suspended.$reason").takeIf { it.key in EN && it != SuspendedHint } ?: Suspended

    /** The label of the built-in role [key], or null for a role the installation added. */
    public fun role(key: String): StringKey? = StringKey("workspaces.role.$key").takeIf { it.key in EN }
}

private val EN: Map<String, String> = mapOf(
    "workspaces.nav.workspaces" to "Workspaces",
    "workspaces.switcher.label" to "Active workspace",
    "workspaces.switcher.failed" to "Workspaces could not be loaded. Try again",
    "workspaces.list.loading" to "Loading workspaces…",
    "workspaces.list.member_count.one" to "{count} member",
    "workspaces.list.member_count.other" to "{count} members",
    "workspaces.list.create" to "Create workspace",
    "workspaces.list.create_dialog.title" to "New workspace",
    "workspaces.list.create_dialog.name_label" to "Name",
    "workspaces.list.create_dialog.name_placeholder" to "e.g. Engineering",
    "workspaces.list.create_dialog.submit" to "Create workspace",
    "workspaces.list.create_dialog.blocked.no_name" to "Enter a name.",
    "workspaces.list.instance_closed" to "Ask whoever runs this installation for an invitation.",
    "workspaces.list.guest_notice" to
        "You are here as a guest. Guests can open what they were sent, but do not belong to a workspace.",
    "workspaces.active.none.title" to "You are not in a workspace yet",
    "workspaces.active.none.hint" to "Create one, or ask an owner to invite you — then there will be something to manage here.",
    "workspaces.role.owner" to "Owner",
    "workspaces.role.admin" to "Admin",
    "workspaces.role.member" to "Member",
    "workspaces.role.viewer" to "Viewer",
    "workspaces.ui.second_factor.title" to "This workspace asks for a second factor",
    "workspaces.ui.second_factor.hint" to "Confirm it is you to go on, or choose another workspace.",
    "workspaces.ui.second_factor.confirm" to "Confirm",
    "workspaces.ui.choose_another" to "Choose another workspace",
    "workspaces.ui.not_admitted" to "You have not been let in",
    "workspaces.ui.not_admitted.hint" to "This workspace does not admit you. Ask its administrator, then try again.",
    "workspaces.ui.no_access" to "No access right now",
    "workspaces.ui.asks_second_factor" to "Asks for a second factor",
    "workspaces.ui.suspended" to "Membership suspended",
    "workspaces.ui.suspended.no_mfa" to "Suspended until you set up a second factor",
    "workspaces.ui.suspended.account_deactivated" to "Suspended: your account is deactivated",
    "workspaces.ui.suspended.hint" to "Ask an owner of the workspace to restore your membership.",
)

private val RU: Map<String, String> = mapOf(
    "workspaces.nav.workspaces" to "Рабочие пространства",
    "workspaces.switcher.label" to "Текущее пространство",
    "workspaces.switcher.failed" to "Не удалось загрузить пространства. Повторить",
    "workspaces.list.loading" to "Загрузка рабочих пространств…",
    "workspaces.list.member_count.one" to "{count} участник",
    "workspaces.list.member_count.few" to "{count} участника",
    "workspaces.list.member_count.many" to "{count} участников",
    "workspaces.list.member_count.other" to "Участников: {count}",
    "workspaces.list.create" to "Создать рабочее пространство",
    "workspaces.list.create_dialog.title" to "Новое рабочее пространство",
    "workspaces.list.create_dialog.name_label" to "Название",
    "workspaces.list.create_dialog.name_placeholder" to "например, «Инжиниринг»",
    "workspaces.list.create_dialog.submit" to "Создать рабочее пространство",
    "workspaces.list.create_dialog.blocked.no_name" to "Введите название.",
    "workspaces.list.instance_closed" to "Попросите приглашение у того, кто управляет этой установкой.",
    "workspaces.list.guest_notice" to
        "Вы здесь как гость. Гость открывает то, что ему прислали, но не состоит в рабочем пространстве.",
    "workspaces.active.none.title" to "Вы пока не состоите ни в одном пространстве",
    "workspaces.active.none.hint" to
        "Создайте пространство или попросите владельца пригласить вас — тогда здесь появится чем управлять.",
    "workspaces.role.owner" to "Владелец",
    "workspaces.role.admin" to "Администратор",
    "workspaces.role.member" to "Участник",
    "workspaces.role.viewer" to "Наблюдатель",
    "workspaces.ui.second_factor.title" to "Это пространство требует второй фактор",
    "workspaces.ui.second_factor.hint" to "Подтвердите, что это вы, или выберите другое пространство.",
    "workspaces.ui.second_factor.confirm" to "Подтвердить",
    "workspaces.ui.choose_another" to "Выбрать другое пространство",
    "workspaces.ui.not_admitted" to "Вас не пустили в пространство",
    "workspaces.ui.not_admitted.hint" to "Это пространство вас не пускает. Обратитесь к его администратору и повторите.",
    "workspaces.ui.no_access" to "Сейчас нет доступа",
    "workspaces.ui.asks_second_factor" to "Требует второй фактор",
    "workspaces.ui.suspended" to "Участие приостановлено",
    "workspaces.ui.suspended.no_mfa" to "Приостановлено, пока вы не настроите второй фактор",
    "workspaces.ui.suspended.account_deactivated" to "Приостановлено: ваш аккаунт отключён",
    "workspaces.ui.suspended.hint" to "Попросите владельца пространства восстановить ваше участие.",
)

/** This library's copy in English and Russian. */
public val WorkspacesUiBundle: I18nBundle = I18nBundle(namespace = "workspaces", locales = mapOf("en" to { EN }, "ru" to { RU }))

/** The error catalogs of this library: the contract's English texts. */
public fun workspacesErrorCatalogs(): List<ErrorCatalog> = listOf(WorkspacesErrorCatalog)
