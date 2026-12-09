package stapel.runtime

@JsModule("@js-joda/timezone")
private external object JsJodaTimeZoneRules : JsAny

/**
 * Loads the IANA time-zone rules into js-joda when the program starts, so `kotlinx.datetime.TimeZone.of`
 * knows every zone [PlatformContext] can report (without them only `UTC` and fixed offsets resolve and an
 * app silently shows UTC times).
 */
@OptIn(ExperimentalStdlibApi::class)
@Suppress("DEPRECATION") // the one way to run an initializer nothing reads; the rules must load before any zone lookup
@EagerInitialization
private val timeZoneRules: JsAny = JsJodaTimeZoneRules
