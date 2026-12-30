package stapel.listings.seller.ui

import stapel.i18n.I18nBundle
import stapel.i18n.StringKey

/** Typed keys of the seller's copy; the key names are the web pair's where it says the same. */
public object SellerStrings {
    /** The destination where a listing is written. */
    public val NavCompose: StringKey = StringKey("listings.nav.compose")

    /** The short name of [NavCompose]. */
    public val NavComposeShort: StringKey = StringKey("listings.nav.compose.short")

    /** The destination of the seller's own listings. */
    public val NavMine: StringKey = StringKey("listings.nav.mine")

    /** The short name of [NavMine]. */
    public val NavMineShort: StringKey = StringKey("listings.nav.mine.short")

    /** The title of the form for a new listing. */
    public val NewTitle: StringKey = StringKey("listings.compose.new_title")

    /** The title of the form for a listing opened again. */
    public val EditTitle: StringKey = StringKey("listings.compose.edit_title")

    /** Only a member posts a listing. */
    public val ComposeSignIn: StringKey = StringKey("listings.compose.sign_in_hint")

    /** Which step of how many; takes `index` and `total`. */
    public val StepOf: StringKey = StringKey("listings.compose.step_of")

    /** The step of the photos. */
    public val StepPhotos: StringKey = StringKey("listings.compose.photos")

    /** The step of the title and the text. */
    public val StepDescribe: StringKey = StringKey("listings.compose.step.describe")

    /** The step of the category. */
    public val StepCategory: StringKey = StringKey("listings.compose.category")

    /** A step of the category's form that has no name of its own. */
    public val StepDetails: StringKey = StringKey("listings.compose.details")

    /** The step of everything nothing is owed in. */
    public val StepMore: StringKey = StringKey("listings.compose.step.more")

    /** The last step. */
    public val StepFinish: StringKey = StringKey("listings.compose.step.finish")

    /** Past a step in which nothing is owed and nothing was written. */
    public val Skip: StringKey = StringKey("listings.compose.skip")

    /** How much of a folded section is filled in: `{count}`. */
    public val SectionAnswered: StringKey = StringKey("listings.compose.section_answered")

    /** To the first field that is still missing. */
    public val ShowOwed: StringKey = StringKey("listings.compose.show_owed")

    /** To the next step. */
    public val Next: StringKey = StringKey("listings.compose.next")

    /** What the step still owes; takes `fields`. */
    public val Owed: StringKey = StringKey("listings.compose.invalid_summary")

    /** What the photos are for; takes `max`. */
    public val PhotosHint: StringKey = StringKey("listings.compose.photos_hint")

    /** Opens the picker. */
    public val PhotoAdd: StringKey = StringKey("listings.compose.photo.add")

    /** Marks the first photo. */
    public val PhotoCover: StringKey = StringKey("listings.compose.photo.cover")

    /** Moves a photo one place earlier. */
    public val PhotoEarlier: StringKey = StringKey("listings.compose.photo.earlier")

    /** Moves a photo one place later. */
    public val PhotoLater: StringKey = StringKey("listings.compose.photo.later")

    /** Opens the editor on a photo. */
    public val PhotoEdit: StringKey = StringKey("listings.compose.photo.edit")

    /** Stores a failed photo again. */
    public val PhotoRetry: StringKey = StringKey("listings.compose.photo.retry")

    /** The name of a photo's menu; takes `index`. */
    public val PhotoActions: StringKey = StringKey("listings.compose.photo.actions")

    /** A photo is on its way. */
    public val PhotoUploading: StringKey = StringKey("listings.compose.photo.uploading")

    /** A photo was not stored. */
    public val PhotoFailed: StringKey = StringKey("listings.compose.photo.failed")

    /** Some picked photos did not fit; takes `max`. */
    public val PhotosRefused: StringKey = StringKey("listings.compose.too_many_images")

    /** A listing needs a photo. */
    public val PhotoRequired: StringKey = StringKey("listings.compose.image_required")

    /** Pictures cannot be picked on this device. */
    public val PhotosUnavailable: StringKey = StringKey("listings.compose.photos_unavailable")

    /** The label of the title. */
    public val TitleLabel: StringKey = StringKey("listings.compose.title_label")

    /** The title is too long; takes `max`. */
    public val TitleTooLong: StringKey = StringKey("listings.compose.title_too_long")

    /** The label of the text. */
    public val DescriptionLabel: StringKey = StringKey("listings.compose.description_label")

    /** A listing needs a category. */
    public val CategoryRequired: StringKey = StringKey("listings.compose.category_required")

    /** Answers the new category does not take were cleared; takes `count`. */
    public val CategoryDropped: StringKey = StringKey("listings.compose.category_changed_dropped")

    /** Answers of an opened listing that its own category does not take any more; takes `count`. */
    public val AnswersDropped: StringKey = StringKey("listings.compose.answers_dropped")

    /** The category's form is being read. */
    public val DetailsLoading: StringKey = StringKey("listings.compose.details_loading")

    /** The category's form could not be read. */
    public val DetailsFailed: StringKey = StringKey("listings.compose.details_failed")

    /** The label of the price. */
    public val PriceLabel: StringKey = StringKey("listings.compose.price_label")

    /** The price is not a number. */
    public val PriceInvalid: StringKey = StringKey("listings.compose.price_invalid")

    /** The seller names no price. */
    public val NoPriceToggle: StringKey = StringKey("listings.compose.no_price")

    /** The label of the place. */
    public val PlaceLabel: StringKey = StringKey("listings.compose.location_label")

    /** A place has half of its coordinates. */
    public val PlaceIncomplete: StringKey = StringKey("listings.compose.geo_incomplete")

    /** The heading of the app's contact step. */
    public val ContactsLabel: StringKey = StringKey("listings.compose.contacts")

    /** A place is owed and the app has no control to pick one with. */
    public val PlaceUnavailable: StringKey = StringKey("listings.compose.problem.place_unavailable")

    /** The listing was taken off the board or sold: the form saves it and does not publish it. */
    public val OffTheBoard: StringKey = StringKey("listings.compose.problem.off_the_board")

    /** Publishes a new listing. */
    public val Publish: StringKey = StringKey("listings.compose.publish")

    /** Publishes the changes of a listing that is out already. */
    public val PublishChanges: StringKey = StringKey("listings.compose.republish")

    /** The draft is being saved. */
    public val Saving: StringKey = StringKey("listings.compose.saving")

    /** The draft is saved. */
    public val Saved: StringKey = StringKey("listings.compose.saved")

    /** The draft could not be saved. */
    public val SaveFailed: StringKey = StringKey("listings.compose.save_failed")

    /** The form was asked to close and does not hold only what is saved. */
    public val LeaveNotSaved: StringKey = StringKey("listings.compose.leave.not_saved")

    /** The form was asked to close while its listing is being published. */
    public val LeavePublishing: StringKey = StringKey("listings.compose.leave.publishing")

    /** The listing holds something this version of the app cannot read. */
    public val ComposeUnreadable: StringKey = StringKey("listings.compose.unreadable")

    /** What that means for it. */
    public val ComposeUnreadableText: StringKey = StringKey("listings.compose.unreadable.text")

    /** The listing was written since this form read it, by another form, another device, or a save that came late. */
    public val BehindText: StringKey = StringKey("listings.compose.behind.text")

    /** Takes the newer version in place of what this form holds. */
    public val BehindTakeNewer: StringKey = StringKey("listings.compose.behind.newer")

    /** Keeps what this form holds in place of the newer version. */
    public val BehindKeepMine: StringKey = StringKey("listings.compose.behind.mine")

    /** Leaves the form all the same. */
    public val LeaveAnyway: StringKey = StringKey("listings.compose.leave.anyway")

    /** The listing is out; its changes wait for publishing. */
    public val LiveNote: StringKey = StringKey("listings.compose.live_note")

    /** Publishing waits for the photos. */
    public val BlockedPhotosPending: StringKey = StringKey("listings.compose.blocked.photos_pending")

    /** A photo failed. */
    public val BlockedPhotosFailed: StringKey = StringKey("listings.compose.blocked.photos_failed")

    /** Publishing waits for the category's form. */
    public val BlockedDetails: StringKey = StringKey("listings.compose.blocked.details_unavailable")

    /** Something is owed. */
    public val BlockedIncomplete: StringKey = StringKey("listings.compose.blocked.incomplete")

    /** An answer is owed. */
    public val ProblemMissing: StringKey = StringKey("listings.compose.problem.missing")

    /** Too small or too short; takes `bound`. */
    public val ProblemBelow: StringKey = StringKey("listings.compose.problem.below")

    /** Too large or too long; takes `bound`. */
    public val ProblemAbove: StringKey = StringKey("listings.compose.problem.above")

    /** Not in the form the field takes. */
    public val ProblemFormat: StringKey = StringKey("listings.compose.problem.format")

    /** Not one of the options. */
    public val ProblemOption: StringKey = StringKey("listings.compose.problem.not_an_option")

    /** A field this app cannot fill in. */
    public val ProblemUnsupported: StringKey = StringKey("listings.compose.blocked.unsupported_type")

    /** The server did not take the value. */
    public val ProblemRefused: StringKey = StringKey("listings.compose.problem.refused")

    /** An example in an empty field: `{example}`. */
    public val Example: StringKey = StringKey("listings.compose.example")

    /** Opens the long help of a field. */
    public val HelpMore: StringKey = StringKey("listings.compose.help_more")

    /** Closes it again. */
    public val HelpLess: StringKey = StringKey("listings.compose.help_less")

    /** Takes back the one answer of a list. */
    public val ClearAnswer: StringKey = StringKey("listings.compose.clear_answer")

    /** Opens the options of a field. */
    public val Choose: StringKey = StringKey("listings.compose.choose")

    /** The field that looks for a term of a vocabulary. */
    public val TermsFind: StringKey = StringKey("listings.compose.terms.find")

    /** Names the terms most often picked. */
    public val TermsPopular: StringKey = StringKey("listings.compose.terms.popular")

    /** Names the terms after the popular ones. */
    public val TermsAll: StringKey = StringKey("listings.compose.terms.all")

    /** Nothing is called so. */
    public val TermsNone: StringKey = StringKey("listings.compose.terms.none")

    /** The vocabulary of a field could not be read. */
    public val TermsUnread: StringKey = StringKey("listings.compose.terms.unread")

    /** The answer was taken away with the one it belongs to; takes `field`. */
    public val TermsCleared: StringKey = StringKey("listings.compose.terms.cleared")

    /** The vocabulary leaves one answer, and it is given. */
    public val TermsOnly: StringKey = StringKey("listings.compose.terms.only")

    /** How many terms may be picked; takes `max`. */
    public val TermsMax: StringKey = StringKey("listings.compose.terms.max")

    /** The assistant is working. */
    public val AssistWorking: StringKey = StringKey("listings.compose.assist.working")

    /** The assistant wrote something. */
    public val AssistDone: StringKey = StringKey("listings.compose.assist.done")

    /** The assistant gave up. */
    public val AssistFailed: StringKey = StringKey("listings.compose.assist.failed")

    /** Asks the assistant again. */
    public val AssistAgain: StringKey = StringKey("listings.compose.assist.again")

    /** Sends the assistant away. */
    public val AssistOptOut: StringKey = StringKey("listings.compose.assist.opt_out")

    /** Marks what the assistant wrote. */
    public val AssistMark: StringKey = StringKey("listings.compose.assist.mark")

    /** The title of the seller's own listings. */
    public val MineTitle: StringKey = StringKey("listings.mine.title")

    /** Only a member has listings. */
    public val MineSignIn: StringKey = StringKey("listings.mine.sign_in_hint")

    /** The tab of the listings on the board and on their way there. */
    public val TabActive: StringKey = StringKey("listings.mine.tab.active")

    /** The tab of the drafts. */
    public val TabDrafts: StringKey = StringKey("listings.mine.tab.drafts")

    /** The tab of the listings taken down. */
    public val TabArchived: StringKey = StringKey("listings.mine.tab.archived")

    /** The tab of the listings a moderator took down. */
    public val TabRemoved: StringKey = StringKey("listings.mine.tab.removed")

    /** Nothing is on the board. */
    public val EmptyActive: StringKey = StringKey("listings.mine.empty.active")

    /** There are no drafts. */
    public val EmptyDrafts: StringKey = StringKey("listings.mine.empty.drafts")

    /** Nothing was taken down. */
    public val EmptyArchived: StringKey = StringKey("listings.mine.empty.archived")

    /** Nothing was removed. */
    public val EmptyRemoved: StringKey = StringKey("listings.mine.empty.removed")

    /** The numbers of the tabs could not be read. */
    public val CountersFailed: StringKey = StringKey("listings.mine.counters_failed")

    /** The name of a listing's menu; takes `title`. */
    public val MineActions: StringKey = StringKey("listings.mine.actions")

    /** Opens the listing's page. */
    public val MineView: StringKey = StringKey("listings.mine.view")

    /** Opens the listing in the form. */
    public val MineEdit: StringKey = StringKey("listings.mine.edit")

    /** Takes a listing off the board. */
    public val MoveTakeDown: StringKey = StringKey("listings.mine.move.paused")

    /** Puts a listing back on the board. */
    public val MovePublish: StringKey = StringKey("listings.mine.move.published")

    /** Marks a listing sold. */
    public val MoveSold: StringKey = StringKey("listings.mine.complete")

    /** Archives a listing. */
    public val MoveArchive: StringKey = StringKey("listings.mine.archive")

    /** Takes a listing back to a draft. */
    public val MoveDraft: StringKey = StringKey("listings.mine.move.draft")

    /** Deletes a listing. */
    public val MineDelete: StringKey = StringKey("listings.mine.delete")

    /** Asks whether to delete. */
    public val DeleteTitle: StringKey = StringKey("listings.mine.delete_confirm_title")

    /** What deleting means. */
    public val DeleteBody: StringKey = StringKey("listings.mine.delete_confirm_body")

    /** The listing is out while its changes are reviewed. */
    public val LiveUnderReview: StringKey = StringKey("listings.mine.live_under_review")

    /** The listing waits for a moderator. */
    public val ModerationPending: StringKey = StringKey("listings.moderation.first_review")

    /** A moderator rejected the listing. */
    public val ModerationRejected: StringKey = StringKey("listings.moderation.rejected")

    /** The listing waits for a closer look. */
    public val ModerationNeedsReview: StringKey = StringKey("listings.moderation.needs_review")
}

private val EN: Map<String, String> = mapOf(
    "listings.nav.compose" to "Post a listing",
    "listings.nav.compose.short" to "Post",
    "listings.nav.mine" to "My listings",
    "listings.nav.mine.short" to "Listings",
    "listings.compose.new_title" to "New listing",
    "listings.compose.edit_title" to "Edit listing",
    "listings.compose.sign_in_hint" to "Sign in to post a listing.",
    "listings.compose.step_of" to "Step {index} of {total}",
    "listings.compose.photos" to "Photos",
    "listings.compose.step.describe" to "Title and description",
    "listings.compose.category" to "Category",
    "listings.compose.details" to "Details",
    "listings.compose.step.more" to "More details",
    "listings.compose.step.finish" to "Price and publishing",
    "listings.compose.next" to "Next",
    "listings.compose.skip" to "Skip",
    "listings.compose.section_answered" to "Filled in: {count}",
    "listings.compose.show_owed" to "Show",
    "listings.compose.invalid_summary" to "Still needed: {fields}",
    "listings.compose.photos_hint" to "The first photo is the cover. Up to {max} photos.",
    "listings.compose.photo.add" to "Add photos",
    "listings.compose.photo.cover" to "Cover",
    "listings.compose.photo.earlier" to "Move earlier",
    "listings.compose.photo.later" to "Move later",
    "listings.compose.photo.edit" to "Edit",
    "listings.compose.photo.retry" to "Upload again",
    "listings.compose.photo.actions" to "Photo {index}: actions",
    "listings.compose.photo.uploading" to "Uploading",
    "listings.compose.photo.failed" to "Not uploaded",
    "listings.compose.too_many_images" to "No more than {max} photos: the rest were not added.",
    "listings.compose.image_required" to "Add at least one photo",
    "listings.compose.photos_unavailable" to "Photos cannot be added on this device.",
    "listings.compose.title_label" to "Title",
    "listings.compose.title_too_long" to "{max} characters at most",
    "listings.compose.description_label" to "Description",
    "listings.compose.category_required" to "Choose a category",
    "listings.compose.answers_dropped" to "Answers this category no longer takes were cleared: {count}.",
    "listings.compose.category_changed_dropped" to "Answers that do not fit the new category were cleared: {count}.",
    "listings.compose.details_loading" to "Loading the details of this category…",
    "listings.compose.details_failed" to "The details of this category could not be loaded.",
    "listings.compose.price_label" to "Price",
    "listings.compose.price_invalid" to "Enter a number, for example 1500 or 99.90",
    "listings.compose.no_price" to "Do not state a price",
    "listings.compose.location_label" to "Where is it?",
    "listings.compose.geo_incomplete" to "The place is incomplete: choose it again",
    "listings.compose.contacts" to "How to reach you",
    "listings.compose.publish" to "Publish",
    "listings.compose.republish" to "Publish changes",
    "listings.compose.saving" to "Saving…",
    "listings.compose.saved" to "Draft saved",
    "listings.compose.save_failed" to "Draft not saved",
    "listings.compose.leave.not_saved" to "Not everything here is saved. If you leave now, it may be lost.",
    "listings.compose.leave.publishing" to "The listing is still being published. You can leave: publishing goes on.",
    "listings.compose.leave.anyway" to "Leave",
    "listings.compose.behind.text" to "This listing was changed elsewhere. Nothing from here is saved or published until you choose a version. Keeping what is written here replaces every field of the newer version.",
    "listings.compose.unreadable" to "This listing cannot be opened in the app yet",
    "listings.compose.unreadable.text" to "It holds something this version of the app cannot read. Nothing in it was changed.",
    "listings.compose.behind.newer" to "Take the newer version",
    "listings.compose.behind.mine" to "Keep what is written here",
    "listings.compose.live_note" to "This listing is published. Your changes appear after you publish them.",
    "listings.compose.blocked.photos_pending" to "Wait until the photos finish uploading.",
    "listings.compose.blocked.photos_failed" to "Some photos were not uploaded: upload them again or remove them.",
    "listings.compose.blocked.details_unavailable" to "The details of the category are not loaded yet.",
    "listings.compose.blocked.incomplete" to "Fill in what is marked.",
    "listings.compose.problem.missing" to "Required",
    "listings.compose.problem.below" to "At least {bound}",
    "listings.compose.problem.above" to "At most {bound}",
    "listings.compose.problem.format" to "Check the format",
    "listings.compose.problem.not_an_option" to "Choose one of the options",
    "listings.compose.blocked.unsupported_type" to "This field cannot be filled in here yet",
    "listings.compose.problem.refused" to "This value was not accepted",
    "listings.compose.problem.place_unavailable" to "A listing needs a place on the map, and this app cannot pick one yet, so it cannot be published from here.",
    "listings.compose.problem.off_the_board" to "This listing is off the board. Changes are saved; put it back from your listings to show it again.",
    "listings.compose.example" to "For example, {example}",
    "listings.compose.help_more" to "More about this field",
    "listings.compose.help_less" to "Show less",
    "listings.compose.clear_answer" to "Clear the answer",
    "listings.compose.choose" to "Choose",
    "listings.compose.terms.find" to "Search",
    "listings.compose.terms.popular" to "Popular",
    "listings.compose.terms.all" to "All",
    "listings.compose.terms.none" to "Nothing found",
    "listings.compose.terms.unread" to "The list could not be loaded. Tap to try again.",
    "listings.compose.terms.cleared" to "Cleared: “{field}” was changed. Choose again.",
    "listings.compose.terms.only" to "The only option",
    "listings.compose.terms.max" to "{max} at most",
    "listings.compose.assist.working" to "Filling in from your photos…",
    "listings.compose.assist.done" to "Filled in from your photos. Check and correct anything.",
    "listings.compose.assist.failed" to "The form could not be filled in from the photos. You can fill it in yourself.",
    "listings.compose.assist.again" to "Try again",
    "listings.compose.assist.opt_out" to "I will fill it in myself",
    "listings.compose.assist.mark" to "Suggested",
    "listings.mine.title" to "My listings",
    "listings.mine.sign_in_hint" to "Sign in to see what you have posted.",
    "listings.mine.tab.active" to "Active",
    "listings.mine.tab.drafts" to "Drafts",
    "listings.mine.tab.archived" to "Archive",
    "listings.mine.tab.removed" to "Removed",
    "listings.mine.empty.active" to "No active listings",
    "listings.mine.empty.drafts" to "No drafts",
    "listings.mine.empty.archived" to "The archive is empty",
    "listings.mine.empty.removed" to "Nothing was removed",
    "listings.mine.counters_failed" to "The counts could not be loaded.",
    "listings.mine.actions" to "Actions: {title}",
    "listings.mine.view" to "View",
    "listings.mine.edit" to "Edit",
    "listings.mine.move.paused" to "Take down",
    "listings.mine.move.published" to "Publish",
    "listings.mine.complete" to "Mark as sold",
    "listings.mine.archive" to "Move to archive",
    "listings.mine.move.draft" to "Back to draft",
    "listings.mine.delete" to "Delete",
    "listings.mine.delete_confirm_title" to "Delete this listing?",
    "listings.mine.delete_confirm_body" to "It cannot be restored.",
    "listings.mine.live_under_review" to "Published; changes are under review",
    "listings.moderation.first_review" to "Under review",
    "listings.moderation.rejected" to "Rejected by moderation",
    "listings.moderation.needs_review" to "A moderator is checking it",
)

private val RU: Map<String, String> = mapOf(
    "listings.nav.compose" to "Разместить объявление",
    "listings.nav.compose.short" to "Разместить",
    "listings.nav.mine" to "Мои объявления",
    "listings.nav.mine.short" to "Объявления",
    "listings.compose.new_title" to "Новое объявление",
    "listings.compose.edit_title" to "Редактирование объявления",
    "listings.compose.sign_in_hint" to "Войдите, чтобы разместить объявление.",
    "listings.compose.step_of" to "Шаг {index} из {total}",
    "listings.compose.photos" to "Фотографии",
    "listings.compose.step.describe" to "Название и описание",
    "listings.compose.category" to "Категория",
    "listings.compose.details" to "Характеристики",
    "listings.compose.step.more" to "Ещё подробности",
    "listings.compose.step.finish" to "Цена и публикация",
    "listings.compose.next" to "Далее",
    "listings.compose.skip" to "Пропустить",
    "listings.compose.section_answered" to "Заполнено: {count}",
    "listings.compose.show_owed" to "Показать",
    "listings.compose.invalid_summary" to "Осталось заполнить: {fields}",
    "listings.compose.photos_hint" to "Первое фото — обложка. До {max} фото.",
    "listings.compose.photo.add" to "Добавить фото",
    "listings.compose.photo.cover" to "Обложка",
    "listings.compose.photo.earlier" to "Передвинуть раньше",
    "listings.compose.photo.later" to "Передвинуть позже",
    "listings.compose.photo.edit" to "Редактировать",
    "listings.compose.photo.retry" to "Загрузить ещё раз",
    "listings.compose.photo.actions" to "Фото {index}: действия",
    "listings.compose.photo.uploading" to "Загружается",
    "listings.compose.photo.failed" to "Не загружено",
    "listings.compose.too_many_images" to "Не больше {max} фото: остальные не добавлены.",
    "listings.compose.image_required" to "Добавьте хотя бы одно фото",
    "listings.compose.photos_unavailable" to "На этом устройстве нельзя добавить фото.",
    "listings.compose.title_label" to "Название",
    "listings.compose.title_too_long" to "Не больше {max} символов",
    "listings.compose.description_label" to "Описание",
    "listings.compose.category_required" to "Выберите категорию",
    "listings.compose.answers_dropped" to "Ответы, которые категория больше не принимает, очищены: {count}.",
    "listings.compose.category_changed_dropped" to "Ответы, которые не подходят новой категории, очищены: {count}.",
    "listings.compose.details_loading" to "Загружаем характеристики категории…",
    "listings.compose.details_failed" to "Не удалось загрузить характеристики категории.",
    "listings.compose.price_label" to "Цена",
    "listings.compose.price_invalid" to "Введите число, например 1500 или 99,90",
    "listings.compose.no_price" to "Не указывать цену",
    "listings.compose.location_label" to "Где находится",
    "listings.compose.geo_incomplete" to "Место указано не полностью: выберите его заново",
    "listings.compose.contacts" to "Как с вами связаться",
    "listings.compose.publish" to "Опубликовать",
    "listings.compose.republish" to "Опубликовать изменения",
    "listings.compose.saving" to "Сохраняем…",
    "listings.compose.saved" to "Черновик сохранён",
    "listings.compose.save_failed" to "Черновик не сохранён",
    "listings.compose.leave.not_saved" to "Здесь сохранено не всё. Если выйти сейчас, несохранённое может пропасть.",
    "listings.compose.leave.publishing" to "Объявление ещё публикуется. Можно выйти: публикация продолжится.",
    "listings.compose.leave.anyway" to "Выйти",
    "listings.compose.behind.text" to "Это объявление изменилось в другом месте. Пока вы не выберете версию, отсюда ничего не сохранится и не опубликуется. Если оставить написанное здесь, оно заменит все поля новой версии.",
    "listings.compose.unreadable" to "Это объявление пока нельзя открыть в приложении",
    "listings.compose.unreadable.text" to "В нём есть данные, которые эта версия приложения не умеет читать. В объявлении ничего не изменилось.",
    "listings.compose.behind.newer" to "Взять новую версию",
    "listings.compose.behind.mine" to "Оставить написанное здесь",
    "listings.compose.live_note" to "Объявление опубликовано. Изменения появятся после публикации.",
    "listings.compose.blocked.photos_pending" to "Дождитесь загрузки фотографий.",
    "listings.compose.blocked.photos_failed" to "Не все фото загрузились: загрузите их ещё раз или уберите.",
    "listings.compose.blocked.details_unavailable" to "Характеристики категории ещё не загружены.",
    "listings.compose.blocked.incomplete" to "Заполните отмеченные поля.",
    "listings.compose.problem.missing" to "Обязательное поле",
    "listings.compose.problem.below" to "Не меньше {bound}",
    "listings.compose.problem.above" to "Не больше {bound}",
    "listings.compose.problem.format" to "Проверьте формат",
    "listings.compose.problem.not_an_option" to "Выберите из списка",
    "listings.compose.blocked.unsupported_type" to "Это поле пока нельзя заполнить здесь",
    "listings.compose.problem.refused" to "Значение не принято",
    "listings.compose.problem.place_unavailable" to "Объявлению нужно место на карте, а выбрать его в этом приложении пока нельзя, поэтому опубликовать отсюда не получится.",
    "listings.compose.problem.off_the_board" to "Объявление снято с доски. Изменения сохраняются; чтобы показать его снова, верните его из своих объявлений.",
    "listings.compose.example" to "Например, {example}",
    "listings.compose.help_more" to "Подробнее о поле",
    "listings.compose.help_less" to "Свернуть",
    "listings.compose.clear_answer" to "Убрать ответ",
    "listings.compose.choose" to "Выбрать",
    "listings.compose.terms.find" to "Поиск",
    "listings.compose.terms.popular" to "Популярные",
    "listings.compose.terms.all" to "Все",
    "listings.compose.terms.none" to "Ничего не найдено",
    "listings.compose.terms.unread" to "Список не загрузился. Нажмите, чтобы повторить.",
    "listings.compose.terms.cleared" to "Сброшено: изменилось поле «{field}». Выберите заново.",
    "listings.compose.terms.only" to "Единственный вариант",
    "listings.compose.terms.max" to "Не больше {max}",
    "listings.compose.assist.working" to "Заполняем по вашим фото…",
    "listings.compose.assist.done" to "Заполнили по вашим фото. Проверьте и поправьте.",
    "listings.compose.assist.failed" to "Не удалось заполнить по фото. Заполните форму сами.",
    "listings.compose.assist.again" to "Попробовать ещё раз",
    "listings.compose.assist.opt_out" to "Заполню сам",
    "listings.compose.assist.mark" to "Подсказано",
    "listings.mine.title" to "Мои объявления",
    "listings.mine.sign_in_hint" to "Войдите, чтобы увидеть свои объявления.",
    "listings.mine.tab.active" to "Активные",
    "listings.mine.tab.drafts" to "Черновики",
    "listings.mine.tab.archived" to "Архив",
    "listings.mine.tab.removed" to "Сняты",
    "listings.mine.empty.active" to "Активных объявлений нет",
    "listings.mine.empty.drafts" to "Черновиков нет",
    "listings.mine.empty.archived" to "Архив пуст",
    "listings.mine.empty.removed" to "Ничего не снято",
    "listings.mine.counters_failed" to "Не удалось загрузить счётчики.",
    "listings.mine.actions" to "Действия: {title}",
    "listings.mine.view" to "Посмотреть",
    "listings.mine.edit" to "Редактировать",
    "listings.mine.move.paused" to "Снять с публикации",
    "listings.mine.move.published" to "Опубликовать",
    "listings.mine.complete" to "Отметить проданным",
    "listings.mine.archive" to "В архив",
    "listings.mine.move.draft" to "Вернуть в черновики",
    "listings.mine.delete" to "Удалить",
    "listings.mine.delete_confirm_title" to "Удалить объявление?",
    "listings.mine.delete_confirm_body" to "Восстановить его будет нельзя.",
    "listings.mine.live_under_review" to "Опубликовано, изменения на проверке",
    "listings.moderation.first_review" to "На проверке",
    "listings.moderation.rejected" to "Отклонено модерацией",
    "listings.moderation.needs_review" to "Проверяет модератор",
)

/** The copy of the seller's screens, in English and Russian; register it next to `ListingsUiBundle`. */
public val SellerUiBundle: I18nBundle = I18nBundle(namespace = "listings", locales = mapOf("en" to { EN }, "ru" to { RU }))
