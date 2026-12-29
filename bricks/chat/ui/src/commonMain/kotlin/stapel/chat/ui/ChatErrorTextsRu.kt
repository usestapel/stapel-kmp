package stapel.chat.ui

import stapel.result.ErrorCode
import stapel.result.text.ErrorCatalog
import stapel.result.text.ErrorSpec
import stapel.result.text.LocaleTag

/**
 * Russian texts of the chat contract's error codes: the chat codes are written here (the backend ships no
 * Russian catalog of its own), the shared ones are those of stapel-core's catalog. No text says that someone
 * is blocked or whether a user exists. Register after the app's own catalogs: see [chatErrorCatalogs].
 */
public object ChatErrorTextsRu : ErrorCatalog {
    /** `chat`: the brick these texts belong to. */
    override val owner: String = "chat"

    /** Every code this catalog translates. */
    public val codes: Set<String> get() = TEXTS.keys

    /** Always null: the contract entries come from the domain's `ChatErrorCatalog`. */
    override fun spec(code: ErrorCode): ErrorSpec? = null

    /** The Russian template for [code], only for the `ru` tag (the resolver walks `ru-RU` → `ru` → `en`). */
    override fun template(code: ErrorCode, locale: LocaleTag): String? = if (locale.value == "ru") TEXTS[code.value] else null

    private val TEXTS: Map<String, String> = mapOf(
        "error.400.bad_request" to "Некорректный запрос",
        "error.400.captcha_invalid" to "Проверка капчи не пройдена. Пожалуйста, попробуйте ещё раз.",
        "error.400.captcha_required" to "Требуется токен капчи.",
        "error.400.chat_attachments_disabled" to "Вложения здесь отключены.",
        "error.400.chat_body_too_long" to "Сообщение слишком длинное.",
        "error.400.chat_empty_message" to "Напишите сообщение или добавьте вложение.",
        "error.400.chat_incomplete_subject" to "Не хватает данных о предмете разговора.",
        "error.400.chat_invalid_attachment" to "Вложение повреждено или его превью слишком велико.",
        "error.400.chat_invalid_direct" to "В личном разговоре должен быть ровно один собеседник.",
        "error.400.chat_invalid_kind" to "Неизвестный вид разговора.",
        "error.400.chat_invalid_membership" to "Тема — это групповой разговор без списка участников.",
        "error.400.chat_invalid_reply" to "Сообщение, на которое вы отвечаете, не из этого разговора.",
        "error.400.chat_invalid_room_state" to "Тема может быть только открыта или закрыта.",
        "error.400.chat_kind_disabled" to "Такие разговоры здесь отключены.",
        "error.400.chat_message_deleted" to "Это сообщение удалено.",
        "error.400.chat_move_refused" to "Это сообщение нельзя туда перенести.",
        "error.400.chat_not_a_room" to "Переименовать, закрыть, скрыть или закрепить можно только тему.",
        "error.400.chat_not_editable" to "Это сообщение больше нельзя изменить.",
        "error.400.chat_not_support" to "Это действие доступно только в обращениях в поддержку.",
        "error.400.chat_too_many_participants" to "В группу можно добавить не больше {max} участников.",
        "error.400.chat_unknown_activity_state" to "Такой статус активности здесь не поддерживается.",
        "error.400.chat_unknown_attachment_type" to "Такой тип вложения здесь не поддерживается.",
        "error.400.chat_unknown_subject_type" to "Такой предмет разговора здесь не поддерживается.",
        "error.400.expected_list" to "Ожидался список элементов",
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
        "error.400.too_many_ids" to "Слишком много идентификаторов: запрошено {requested}, максимум {limit} за один запрос",
        "error.400.validation_error" to "Ошибка валидации",
        "error.400.verification_failed" to "Проверка не пройдена",
        "error.400.verification_invalid_factor" to "Этот способ подтверждения недоступен",
        "error.401.unauthorized" to "Требуется аутентификация",
        "error.402.payment_required" to "Требуется оплата",
        "error.403.chat_attachment_not_owned" to "Вложением {index} нельзя поделиться: оно не ваше.",
        "error.403.chat_message_hidden" to "Сообщение скрыто модератором, изменить его нельзя.",
        "error.403.chat_not_author" to "Изменить или удалить сообщение может только автор.",
        "error.403.chat_not_moderator" to "Вы не модерируете этот разговор.",
        "error.403.chat_not_operator" to "Это действие доступно только оператору поддержки.",
        "error.403.chat_not_participant" to "Вы не участвуете в этом разговоре.",
        "error.403.chat_room_closed" to "Тема закрыта для новых сообщений.",
        "error.403.chat_rooms_forbidden" to "Вы не можете создавать темы в этом пространстве.",
        "error.403.chat_send_refused" to "Не удалось отправить сообщение.",
        "error.403.chat_write_forbidden" to "Вы можете читать этот разговор, но не писать в нём.",
        "error.403.delegation_scope" to "Делегированный доступ не распространяется на этот запрос",
        "error.403.forbidden" to "У вас нет прав для выполнения этого действия",
        "error.403.network_blocked" to "Запросы из этой сети не разрешены.",
        "error.403.verification_enrollment_required" to "Требуется регистрация фактора подтверждения.",
        "error.403.verification_required" to "Требуется дополнительная проверка",
        "error.404.ad_not_found" to "Объявление не найдено",
        "error.404.chat_attachment_not_found" to "Вложения нет или его больше нельзя открыть.",
        "error.404.chat_conversation_not_found" to "Разговор не найден.",
        "error.404.chat_message_not_found" to "Сообщение не найдено в этом разговоре.",
        "error.404.not_found" to "Запрошенный ресурс не найден",
        "error.404.verification_challenge_not_found" to "Запрос на подтверждение не найден или истёк",
        "error.405.method_not_allowed" to "Метод не разрешён",
        "error.406.not_acceptable" to "Недопустимый формат ответа",
        "error.408.request_timeout" to "Время ожидания запроса истекло",
        "error.409.chat_already_assigned" to "У этого обращения уже есть оператор.",
        "error.409.conflict" to "Ресурс уже существует",
        "error.410.gone" to "Ресурс был безвозвратно удалён",
        "error.413.payload_too_large" to "Тело запроса слишком большое",
        "error.415.unsupported_media_type" to "Неподдерживаемый тип данных",
        "error.422.unprocessable_entity" to "Невозможно обработать данные запроса",
        "error.423.locked" to "Ресурс заблокирован",
        "error.423.verification_locked" to "Слишком много неудачных попыток — подтверждение заблокировано",
        "error.429.rate_limit" to "Слишком много попыток. Повторите попытку через {retry_after_display} ({retry_after} с, около {retry_after_minutes} мин).",
        "error.429.too_many_requests" to "Слишком много запросов. Пожалуйста, повторите попытку позже.",
        "error.500.internal" to "На нашей стороне произошла ошибка. Попробуйте ещё раз через минуту.",
        "error.503.chat_access_unavailable" to "Сейчас не удаётся проверить доступ к разговору. Попробуйте ещё раз.",
        "error.503.chat_attachment_unavailable" to "Вложение временно недоступно. Попробуйте ещё раз.",
        "error.503.chat_blocks_unavailable" to "Отправка временно недоступна. Попробуйте ещё раз.",
        "error.503.mandate_unavailable" to "Не удалось проверить доступ к рабочему пространству. Попробуйте ещё раз через минуту.",
    )
}
