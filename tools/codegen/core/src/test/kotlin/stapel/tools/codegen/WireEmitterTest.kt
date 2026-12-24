package stapel.tools.codegen

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The socket half of a contract from `wire.json`: payload classes, frame/error/close tables, socket routes. */
class WireEmitterTest {
    private val d = "\$"

    private fun wire(
        defs: String = """"msg":{"type":"object","description":"A message.","properties":{
            "message_id":{"type":"string","description":"Id."},
            "sender_id":{"type":["string","null"]},
            "seq":{"type":"integer"},
            "ratio":{"type":"number"},
            "edited":{"type":"boolean"},
            "created_at":{"type":"string","format":"date-time"},
            "kind":{"type":"string","enum":["text","system"]},
            "attachments":{"type":"array","items":{"type":"object","additionalProperties":true}},
            "tags":{"type":["array","null"],"items":{"type":"string"}},
            "parent":{"${d}ref":"#/${d}defs/ref"}
          },"required":["message_id","sender_id","seq","edited","created_at","kind","attachments","parent"]},
          "ref":{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}""",
        sockets: String = """"room":{"path":"ws/demo/<uuid:room_id>","stream":"demo:room:<room_id>","kind":"resumable","client_frames":["send"],"server_frames":["live","error"]},
            "inbox":{"path":"ws/demo/inbox","stream":"demo:user:<user_id>","kind":"ephemeral","client_frames":[],"server_frames":["demo.ping"]}""",
        serverFrames: String = """"live":{"kind":"journal","durable":true,"payload":{"${d}ref":"#/${d}defs/msg"}},
            "error":{"kind":"protocol","payload":{"anyOf":[{"${d}ref":"#/${d}defs/ref"},{"${d}ref":"https://x/envelope.json#/${d}defs/error"}]}},
            "kick":{"kind":"protocol","reasons":["left","removed"],"payload":{"${d}ref":"https://x/envelope.json#/${d}defs/kick"}},
            "demo.ping":{"kind":"signal","durable":false,"payload":{"${d}ref":"#/${d}defs/ref"}}""",
    ): String = """{"title":"demo socket wire","module":"demo","version":"1.2.3",
        "sockets":{$sockets},
        "client_frames":{"send":{"payload":{"${d}ref":"#/${d}defs/ref"},"errors":["empty","too_long"]}},
        "server_frames":{$serverFrames},
        "errors":{"empty":{"answers":["send"]},"too_long":{"answers":["send"],"note":"Body over the limit."}},
        "close_codes":{"4401":{"name":"unauthenticated","terminal":false},"4410":{"name":"revoked","terminal":true},"1011":{"name":"internal_error"}},
        "rest_differences":{"rest_component":"Msg","renamed":{"message_id":"id"}},
        "${d}defs":{$defs}}"""

    private fun files(wire: String): Map<String, String> {
        val dir = Fixtures.contract(extra = mapOf("wire.json" to wire))
        return Generator("demo", dir).run().files.filterKeys { "/wire/" in it }
    }

    @Test
    fun payloadsMapPerTheRules() {
        val files = files(wire())
        assertEquals(
            setOf("DemoWire", "MsgPayload", "RefPayload"),
            files.keys.map { it.substringAfterLast('/').removeSuffix(".kt") }.toSet(),
        )
        val msg = files.entries.single { it.key.endsWith("/MsgPayload.kt") }.value
        assertTrue("package stapel.demo.api.wire" in msg)
        assertTrue("@Serializable\npublic data class MsgPayload(" in msg, msg)
        assertTrue("@SerialName(\"message_id\")\n    public val messageId: String,\n" in msg, "required, not nullable: no default")
        assertTrue("public val senderId: String? = null," in msg, "required nullable: T? = null")
        assertTrue("public val seq: Long," in msg, "integer is Long")
        assertTrue("public val ratio: Double? = null," in msg, "optional: T? = null")
        assertTrue("public val edited: Boolean," in msg)
        assertTrue("public val createdAt: Instant," in msg, "date-time is Instant")
        assertTrue("public val kind: String," in msg && "One of `text`, `system`." in msg, "enum stays String, values documented")
        assertTrue("public val attachments: List<JsonObject>," in msg, "an object without properties is JsonObject")
        assertTrue("public val tags: List<String>? = null," in msg)
        assertTrue("public val parent: RefPayload," in msg, "local ref is the payload class")
    }

    @Test
    fun tablesNameEveryFrameCodeAndRoute() {
        val t = files(wire()).entries.single { it.key.endsWith("/DemoWire.kt") }.value
        assertTrue("public object DemoWire" in t)
        assertTrue("public const val VERSION: String = \"1.2.3\"" in t)
        assertTrue("public const val DEMO_PING: String = \"demo.ping\"" in t)
        assertTrue("public val durable: Set<String> = setOf(\"live\")" in t, t)
        assertTrue("public val signals: Set<String> = setOf(\"demo.ping\")" in t, t)
        assertTrue("public const val SEND: String = \"send\"" in t)
        assertTrue("public const val TOO_LONG: String = \"too_long\"" in t && "Body over the limit." in t)
        assertTrue("public const val REVOKED: Int = 4410" in t && "public const val INTERNAL_ERROR: Int = 1011" in t, "no digit grouping")
        assertTrue("public val terminal: Set<Int> = setOf(4410)" in t)
        assertTrue("public const val LEFT: String = \"left\"" in t, "kick reasons")
        assertTrue("public const val INBOX_PATH: String = \"ws/demo/inbox\"" in t, "a route without placeholders is a constant")
        assertTrue("public fun roomPath(roomId: String): String = \"ws/demo/\" + roomId" in t, t)
        assertTrue("public fun roomStream(roomId: String): String = \"demo:room:\" + roomId" in t)
        assertTrue("public fun inboxStream(userId: String): String = \"demo:user:\" + userId" in t)
        assertTrue("mapOf(\"message_id\" to \"id\")" in t)
    }

    @Test
    fun unsupportedShapesAndDanglingReferencesStopGeneration() {
        fun failure(wire: String): String = assertThrows<GenerationFailed> { files(wire) }.message.orEmpty()
        val union = failure(wire(defs = """"ref":{"type":"object","properties":{"id":{"type":["string","integer"]}}}"""))
        assertTrue("E-WIRE-UNSUPPORTED #/${d}defs/ref/properties/id" in union, union)
        val inline = failure(wire(defs = """"ref":{"type":"object","properties":{"o":{"type":"object","properties":{"a":{"type":"string"}}}}}"""))
        assertTrue("E-WIRE-UNSUPPORTED" in inline && "inline object" in inline, inline)
        val external = failure(wire(defs = """"ref":{"type":"object","properties":{"o":{"${d}ref":"https://x/y.json"}}}"""))
        assertTrue("external" in external, external)
        val dangling = failure(wire(defs = """"ref":{"type":"object","properties":{"o":{"${d}ref":"#/${d}defs/nope"}}}"""))
        assertTrue("E-WIRE-REF #/${d}defs/ref/properties/o" in dangling, dangling)
        val frame = failure(wire(sockets = """"room":{"path":"ws/r","server_frames":["gone"]}"""))
        assertTrue("E-WIRE-REF #/sockets/room/server_frames: gone" in frame, frame)
        val payload = failure(wire(serverFrames = """"live":{"kind":"journal","payload":{"${d}ref":"#/${d}defs/nope"}}""", sockets = ""))
        assertTrue("E-WIRE-REF #/server_frames/live/payload" in payload, payload)
    }

    @Test
    fun nullableUnionsOpenObjectsAndItemUnionsMap() {
        val files = files(
            wire(
                defs = """"ref":{"type":"object","properties":{
                    "quote":{"anyOf":[{"${d}ref":"#/${d}defs/quote"},{"type":"null"}],"description":"What it quotes."},
                    "thumb":{"anyOf":[{"type":"object","additionalProperties":true,"properties":{"a":{"type":"string"}}},{"type":"null"}]},
                    "loose":{"type":"object","additionalProperties":true,"properties":{"a":{"type":"string"}}},
                    "inputs":{"type":["array","null"],"items":{"oneOf":[{"type":"object","properties":{"k":{"type":"string"}}},{"type":"string"}]}}
                  },"required":["quote","thumb","loose"]},
                  "quote":{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}""",
                serverFrames = """"live":{"kind":"journal","payload":{"${d}ref":"#/${d}defs/ref"}}""", sockets = "",
            ),
        )
        val ref = files.entries.single { it.key.endsWith("/RefPayload.kt") }.value
        assertTrue("public val quote: QuotePayload? = null," in ref, ref)
        assertTrue("public val thumb: JsonObject? = null," in ref, ref)
        assertTrue("public val loose: JsonObject," in ref, "an open object keeps the keys it does not declare: $ref")
        assertTrue("public val inputs: List<JsonElement>? = null," in ref, ref)
        assertTrue("What it quotes." in ref, ref)
    }

    @Test
    fun aUnionOfTwoTypesOnAPropertyStaysUnsupported() {
        val e = assertThrows<GenerationFailed> {
            files(wire(defs = """"ref":{"type":"object","properties":{"id":{"anyOf":[{"type":"string"},{"type":"integer"}]}}}"""))
        }.message.orEmpty()
        assertTrue("E-WIRE-UNSUPPORTED #/${d}defs/ref/properties/id: a union on a property" in e, e)
    }

    @Test
    fun aContractWithoutWireJsonGetsNothingAndItsOutputIsUnchanged() {
        val dir = Fixtures.contract()
        val without = Generator("demo", dir).run().files
        assertFalse(without.keys.any { "/wire/" in it })
        Files.writeString(dir.resolve("wire.json"), wire())
        val with = Generator("demo", dir).run().files
        assertEquals(without, with.filterKeys { "/wire/" !in it }, "wire.json only adds files")
    }

    @Test
    fun theChatContractGeneratesItsSocketTypes() {
        val chat = Fixtures.repoRoot.resolve("contracts/chat")
        val files = Generator("chat", chat).run().files.filterKeys { "/wire/" in it }
        val names = files.keys.map { it.substringAfterLast('/').removeSuffix(".kt") }.toSet()
        assertTrue(setOf("ChatWire", "MessagePayload", "ErrorSendPayload", "ChatInboxPayload").all { it in names }, names.toString())
        val error = files.entries.single { it.key.endsWith("/ErrorSendPayload.kt") }.value
        assertTrue("public val clientMsgId: String? = null," in error, error)
    }
}
