package stapel.tasks.ui

import stapel.result.ErrorCode
import stapel.result.text.ErrorCatalog
import stapel.result.text.ErrorSpec
import stapel.result.text.LocaleTag

/**
 * Russian texts of the tasks contract's error codes: the tasks codes are those of the backend's own Russian
 * catalog, the shared ones those of stapel-core's and stapel-attributes'. Register after the app's own
 * catalogs: see [tasksErrorCatalogs].
 */
public object TasksErrorTextsRu : ErrorCatalog {
    /** `tasks`: the brick these texts belong to. */
    override val owner: String = "tasks"

    /** Every code this catalog translates. */
    public val codes: Set<String> get() = TEXTS.keys

    /** Always null: the contract entries come from the domain's `TasksErrorCatalog`. */
    override fun spec(code: ErrorCode): ErrorSpec? = null

    /** The Russian template for [code], only for the `ru` tag (the resolver walks `ru-RU` → `ru` → `en`). */
    override fun template(code: ErrorCode, locale: LocaleTag): String? = if (locale.value == "ru") TEXTS[code.value] else null

    private val TEXTS: Map<String, String> = mapOf(
        "error.400.bad_request" to "Некорректный запрос",
        "error.400.captcha_invalid" to "Проверка капчи не пройдена. Пожалуйста, попробуйте ещё раз.",
        "error.400.captcha_required" to "Требуется токен капчи.",
        "error.400.description_too_long" to "Описание должно быть не длиннее {max_length} символов",
        "error.400.description_too_short" to "Описание должно быть не короче {min_length} символов",
        "error.400.expected_list" to "Ожидался список элементов",
        "error.400.feature_above_maximum" to "Слишком большое значение поля «{feature}»",
        "error.400.feature_below_minimum" to "Слишком маленькое значение поля «{feature}»",
        "error.400.feature_invalid_config" to "Поле «{feature}» настроено неверно",
        "error.400.feature_invalid_format" to "Неверный формат поля «{feature}»",
        "error.400.feature_invalid_type" to "Неверный тип значения поля «{feature}»",
        "error.400.feature_mandatory_missing" to "Заполните поле «{feature}»",
        "error.400.feature_not_allowed" to "Поле «{feature}» здесь не используется",
        "error.400.feature_not_in_options" to "Такого варианта нет в поле «{feature}»",
        "error.400.feature_unknown" to "Неизвестное поле «{feature}»",
        "error.400.feature_unknown_type" to "Неизвестный тип поля «{feature}»",
        "error.400.field.blank" to "Поле «{field}» не может быть пустым",
        "error.400.field.does_not_exist" to "«{field}» не существует",
        "error.400.field.invalid" to "Поле «{field}» содержит недопустимое значение",
        "error.400.field.invalid_choice" to "Недопустимый вариант для поля «{field}»",
        "error.400.field.max_length" to "Поле «{field}» должно содержать не более {max_length} символов",
        "error.400.field.max_value" to "Значение поля «{field}» должно быть не больше {max_value}",
        "error.400.field.min_length" to "Поле «{field}» должно содержать не менее {min_length} символов",
        "error.400.field.min_value" to "Значение поля «{field}» должно быть не меньше {min_value}",
        "error.400.field.null" to "Поле «{field}» не может быть null",
        "error.400.field.required" to "Поле «{field}» обязательно",
        "error.400.field.unique" to "Значение поля «{field}» должно быть уникальным",
        "error.400.invalid_ad_id" to "Недопустимый идентификатор объявления",
        "error.400.tasks_invalid_assignees" to "Одного или нескольких пользователей нельзя назначить на эту карточку",
        "error.400.tasks_invalid_checklist_state" to "Состояние пункта чек-листа должно быть одним из: pending, done, failed",
        "error.400.tasks_invalid_column" to "Неверная колонка",
        "error.400.tasks_invalid_feature_defs" to "Неверная схема дополнительных полей",
        "error.400.tasks_invalid_features" to "Неверные значения дополнительных полей для этой доски",
        "error.400.tasks_invalid_move" to "Неверное перемещение: неизвестная колонка или позиция",
        "error.400.tasks_unknown_preset" to "Неизвестный шаблон доски",
        "error.400.too_many_ids" to "Слишком много идентификаторов: запрошено {requested}, максимум {limit} за один запрос",
        "error.400.validation_error" to "Ошибка валидации",
        "error.400.verification_failed" to "Проверка не пройдена",
        "error.400.verification_invalid_factor" to "Этот способ подтверждения недоступен",
        "error.401.unauthorized" to "Требуется аутентификация",
        "error.402.payment_required" to "Требуется оплата",
        "error.403.delegation_scope" to "Делегированный доступ не распространяется на этот запрос",
        "error.403.forbidden" to "У вас нет прав для выполнения этого действия",
        "error.403.network_blocked" to "Запросы из этой сети не разрешены.",
        "error.403.tasks_forbidden" to "У вас нет прав на это действие",
        "error.403.verification_enrollment_required" to "Требуется регистрация фактора подтверждения.",
        "error.403.verification_required" to "Требуется дополнительная проверка",
        "error.404.ad_not_found" to "Объявление не найдено",
        "error.404.not_found" to "Запрошенный ресурс не найден",
        "error.404.tasks_board_not_found" to "Доска не найдена",
        "error.404.tasks_checklist_item_not_found" to "Пункт чек-листа не найден",
        "error.404.tasks_column_not_found" to "Колонка не найдена",
        "error.404.tasks_comment_not_found" to "Комментарий не найден",
        "error.404.tasks_task_not_found" to "Карточка не найдена",
        "error.404.verification_challenge_not_found" to "Запрос на подтверждение не найден или истёк",
        "error.405.method_not_allowed" to "Метод не разрешён",
        "error.406.not_acceptable" to "Недопустимый формат ответа",
        "error.408.request_timeout" to "Время ожидания запроса истекло",
        "error.409.conflict" to "Ресурс уже существует",
        "error.409.tasks_column_exists" to "Колонка с таким ключом на доске уже есть",
        "error.409.tasks_transition_not_allowed" to "Такое перемещение не разрешено рабочим процессом доски",
        "error.410.gone" to "Ресурс был безвозвратно удалён",
        "error.413.payload_too_large" to "Тело запроса слишком большое",
        "error.415.unsupported_media_type" to "Неподдерживаемый тип данных",
        "error.422.unprocessable_entity" to "Невозможно обработать данные запроса",
        "error.423.locked" to "Ресурс заблокирован",
        "error.423.verification_locked" to "Слишком много неудачных попыток — подтверждение заблокировано",
        "error.429.rate_limit" to "Слишком много попыток. Повторите попытку через {retry_after_display} ({retry_after} с, около {retry_after_minutes} мин).",
        "error.429.too_many_requests" to "Слишком много запросов. Пожалуйста, повторите попытку позже.",
        "error.500.internal" to "Что-то пошло не так",
        "error.503.mandate_unavailable" to "Не удалось проверить доступ к рабочему пространству",
        "error.503.tasks_scope_unresolved" to "Не удалось определить, какому пространству принадлежит доска",
    )
}
