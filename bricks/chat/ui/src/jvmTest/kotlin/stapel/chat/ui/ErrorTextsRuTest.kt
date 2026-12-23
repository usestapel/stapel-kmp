package stapel.chat.ui

import stapel.result.ErrorCode
import stapel.result.text.LocaleTag
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every code of the chat contract has a text in both languages, naming the same parameters. */
class ErrorTextsRuTest {
    @Test
    fun everyCodeWithAnEnglishTextHasARussianOneWithTheSameParameters() {
        // The test runs in the module's directory.
        val contract = File("../../../contracts/chat/errors.json").readText()
        val codes = Regex(""""code"\s*:\s*"([^"]+)"""").findAll(contract).map { ErrorCode(it.groupValues[1]) }.toList()
        assertTrue(codes.size > 50, "the contract was not read")
        val catalogs = chatErrorCatalogs()
        fun text(code: ErrorCode, locale: String) = catalogs.firstNotNullOfOrNull { it.template(code, LocaleTag(locale)) }
        val english = codes.filter { text(it, "en") != null }
        assertEquals(codes, english)
        assertEquals(emptyList(), english.filter { text(it, "ru") == null }.map { it.value }, "no Russian text")
        val parameter = Regex("""\{(\w+)}""")
        fun parameters(template: String) = parameter.findAll(template).map { it.groupValues[1] }.toSet()
        for (code in english) assertEquals(parameters(text(code, "en")!!), parameters(text(code, "ru")!!), code.value)
    }
}
