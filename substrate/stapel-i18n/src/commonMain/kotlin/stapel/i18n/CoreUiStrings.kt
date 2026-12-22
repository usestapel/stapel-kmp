package stapel.i18n

/** Typed keys of the `stapel.ui.*` floor (the copy of `stapel-ui`'s composites and skins). */
public object CoreUiStrings {
    /** "Try again". */
    public val Retry: StringKey = StringKey("stapel.ui.retry")

    /** "Dismiss". */
    public val Dismiss: StringKey = StringKey("stapel.ui.dismiss")

    /** "Close". */
    public val Close: StringKey = StringKey("stapel.ui.close")

    /** "Back". */
    public val Back: StringKey = StringKey("stapel.ui.back")

    /** "Confirm". */
    public val Confirm: StringKey = StringKey("stapel.ui.confirm")

    /** "Cancel". */
    public val Cancel: StringKey = StringKey("stapel.ui.cancel")

    /** "Loading…". */
    public val Loading: StringKey = StringKey("stapel.ui.loading")

    /** "Nothing here yet". */
    public val EmptyTitle: StringKey = StringKey("stapel.ui.empty_title")

    /** "Show password". */
    public val ShowPassword: StringKey = StringKey("stapel.ui.show_password")

    /** "Hide password". */
    public val HidePassword: StringKey = StringKey("stapel.ui.hide_password")

    /** "Details": a label for a skin that collapses the technical line of an error banner (the default skins show the line). */
    public val Details: StringKey = StringKey("stapel.ui.details")

    /** "Clear": clears a field (the search field's clear action). */
    public val Clear: StringKey = StringKey("stapel.ui.clear")

    /** "Search": the label of a search field. */
    public val Search: StringKey = StringKey("stapel.ui.search")

    /** "Done": commits a multi-choice picker or a sheet. */
    public val Done: StringKey = StringKey("stapel.ui.done")

    /** "No matches": a search or filter found nothing. */
    public val NoMatches: StringKey = StringKey("stapel.ui.no_matches")

    /** "Refresh": the accessible name of pull-to-refresh. */
    public val Refresh: StringKey = StringKey("stapel.ui.refresh")

    /** "Remove": the remove action of an input chip. */
    public val Remove: StringKey = StringKey("stapel.ui.remove")

    /** "Loading more…": a paged list is loading its next page. */
    public val LoadingMore: StringKey = StringKey("stapel.ui.loading_more")

    /** "Couldn't load more": the next page of a paged list failed. */
    public val LoadMoreFailed: StringKey = StringKey("stapel.ui.load_more_failed")

    /** "That's everything": a paged list reached its end. */
    public val EndOfList: StringKey = StringKey("stapel.ui.end_of_list")

    /** "Showing saved data": a list shows held rows that are stale or failed to refresh. */
    public val ShowingSavedData: StringKey = StringKey("stapel.ui.showing_saved_data")

    /** "Add a photo": the title of the camera / gallery chooser. */
    public val AddPhoto: StringKey = StringKey("stapel.ui.add_photo")

    /** "Take a photo": the chooser's camera action. */
    public val TakePhoto: StringKey = StringKey("stapel.ui.take_photo")

    /** "Choose from gallery": the chooser's photo library (file dialog) action. */
    public val ChooseFromGallery: StringKey = StringKey("stapel.ui.choose_from_gallery")

    /** "{count} characters left" — a plural family. */
    public val CharactersLeft: PluralKey = PluralKey("stapel.ui.characters_left")
}

/** The `stapel.ui.*` floor bundle in en, ru and es. Register it first. */
public val CoreUiBundle: I18nBundle = I18nBundle(
    namespace = "stapel.ui",
    locales = mapOf(
        "en" to {
            mapOf(
                "stapel.ui.retry" to "Try again",
                "stapel.ui.dismiss" to "Dismiss",
                "stapel.ui.close" to "Close",
                "stapel.ui.back" to "Back",
                "stapel.ui.confirm" to "Confirm",
                "stapel.ui.cancel" to "Cancel",
                "stapel.ui.loading" to "Loading…",
                "stapel.ui.empty_title" to "Nothing here yet",
                "stapel.ui.show_password" to "Show password",
                "stapel.ui.hide_password" to "Hide password",
                "stapel.ui.details" to "Details",
                "stapel.ui.clear" to "Clear",
                "stapel.ui.search" to "Search",
                "stapel.ui.done" to "Done",
                "stapel.ui.no_matches" to "No matches",
                "stapel.ui.refresh" to "Refresh",
                "stapel.ui.remove" to "Remove",
                "stapel.ui.loading_more" to "Loading more…",
                "stapel.ui.load_more_failed" to "Couldn't load more",
                "stapel.ui.end_of_list" to "That's everything",
                "stapel.ui.showing_saved_data" to "Showing saved data",
                "stapel.ui.add_photo" to "Add a photo",
                "stapel.ui.take_photo" to "Take a photo",
                "stapel.ui.choose_from_gallery" to "Choose from gallery",
                "stapel.ui.characters_left.one" to "{count} character left",
                "stapel.ui.characters_left.other" to "{count} characters left",
            )
        },
        "ru" to {
            mapOf(
                "stapel.ui.retry" to "Повторить",
                "stapel.ui.dismiss" to "Скрыть",
                "stapel.ui.close" to "Закрыть",
                "stapel.ui.back" to "Назад",
                "stapel.ui.confirm" to "Подтвердить",
                "stapel.ui.cancel" to "Отмена",
                "stapel.ui.loading" to "Загрузка…",
                "stapel.ui.empty_title" to "Здесь пока пусто",
                "stapel.ui.show_password" to "Показать пароль",
                "stapel.ui.hide_password" to "Скрыть пароль",
                "stapel.ui.details" to "Подробнее",
                "stapel.ui.clear" to "Очистить",
                "stapel.ui.search" to "Поиск",
                "stapel.ui.done" to "Готово",
                "stapel.ui.no_matches" to "Ничего не найдено",
                "stapel.ui.refresh" to "Обновить",
                "stapel.ui.remove" to "Удалить",
                "stapel.ui.loading_more" to "Загружаем ещё…",
                "stapel.ui.load_more_failed" to "Не удалось загрузить ещё",
                "stapel.ui.end_of_list" to "Это всё",
                "stapel.ui.showing_saved_data" to "Показаны сохранённые данные",
                "stapel.ui.add_photo" to "Добавить фото",
                "stapel.ui.take_photo" to "Сделать фото",
                "stapel.ui.choose_from_gallery" to "Выбрать из галереи",
                "stapel.ui.characters_left.one" to "Остался {count} символ",
                "stapel.ui.characters_left.few" to "Осталось {count} символа",
                "stapel.ui.characters_left.many" to "Осталось {count} символов",
                "stapel.ui.characters_left.other" to "Осталось {count} символа",
            )
        },
        "es" to {
            mapOf(
                "stapel.ui.retry" to "Reintentar",
                "stapel.ui.dismiss" to "Descartar",
                "stapel.ui.close" to "Cerrar",
                "stapel.ui.back" to "Atrás",
                "stapel.ui.confirm" to "Confirmar",
                "stapel.ui.cancel" to "Cancelar",
                "stapel.ui.loading" to "Cargando…",
                "stapel.ui.empty_title" to "Aún no hay nada aquí",
                "stapel.ui.show_password" to "Mostrar contraseña",
                "stapel.ui.hide_password" to "Ocultar contraseña",
                "stapel.ui.details" to "Detalles",
                "stapel.ui.clear" to "Borrar",
                "stapel.ui.search" to "Buscar",
                "stapel.ui.done" to "Listo",
                "stapel.ui.no_matches" to "Sin resultados",
                "stapel.ui.refresh" to "Actualizar",
                "stapel.ui.remove" to "Quitar",
                "stapel.ui.loading_more" to "Cargando más…",
                "stapel.ui.load_more_failed" to "No se pudo cargar más",
                "stapel.ui.end_of_list" to "Eso es todo",
                "stapel.ui.showing_saved_data" to "Mostrando datos guardados",
                "stapel.ui.add_photo" to "Añadir una foto",
                "stapel.ui.take_photo" to "Hacer una foto",
                "stapel.ui.choose_from_gallery" to "Elegir de la galería",
                "stapel.ui.characters_left.one" to "Queda {count} carácter",
                "stapel.ui.characters_left.many" to "Quedan {count} de caracteres",
                "stapel.ui.characters_left.other" to "Quedan {count} caracteres",
            )
        },
    ),
)
