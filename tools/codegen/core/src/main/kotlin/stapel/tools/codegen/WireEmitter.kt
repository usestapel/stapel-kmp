package stapel.tools.codegen

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.DOUBLE
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.LONG
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.SET
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.joinToCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.tools.codegen.RuntimeNames as R

/**
 * The socket half of a brick's contract, from its pinned `wire.json` (the backend's generated description
 * of its WebSocket consumers): one `@Serializable` class per payload definition (`$defs`) and the
 * `<Brick>Wire` tables — server and client frame names (with the durable and signal sets), error codes,
 * close codes (with the terminal set), kick reasons, socket paths and stream keys, and the fields the
 * socket names differently from REST. Nothing is emitted for a brick without a `wire.json`.
 *
 * Payload properties map as JSON Schema says: `string` → `String` (`date-time` → `Instant`), `integer` →
 * `Long`, `number` → `Double`, `boolean` → `Boolean`, `array` → `List`, an `object` without declared
 * properties or an open one (`additionalProperties: true`) → `JsonObject`, a local `$ref` → that payload's
 * class, a union of one schema and `null` → that schema's type, nullable; the items of an array may be a
 * union of several schemas → `JsonElement`. A property that is required and not nullable has no default; a
 * nullable or optional one is `T? = null`. Anything else (a closed inline object with properties, a union
 * of two types on a property, an external `$ref` on a property) is `E-WIRE-UNSUPPORTED`; a local
 * `$ref` or a socket's frame that names nothing declared is `E-WIRE-REF`.
 */
class WireEmitter(private val brick: String, private val wire: JsonObject, private val pkg: String) {
    private val defs: JsonObject = wire.obj("\$defs").orEmptyObj()
    private val problems = mutableListOf<String>()

    /** Payload classes and the tables object, or [GenerationFailed] naming every problem. */
    fun emit(): List<TypeSpec> {
        val payloads = defs.keys.sorted().mapNotNull { key -> payload(key, defs.getValue(key) as? JsonObject) }
        val tables = tables()
        if (problems.isNotEmpty()) {
            throw GenerationFailed(
                "stapel-codegen: wire.json of $brick: ${problems.size} problem(s); nothing generated:\n" +
                    problems.joinToString("\n") { "  $it" },
            )
        }
        return payloads + tables
    }

    private fun payloadName(def: String): String = Names.pascal(def) + "Payload"

    private fun payload(key: String, schema: JsonObject?): TypeSpec? {
        val pointer = "#/\$defs/$key"
        if (schema == null || schema.str("type") != "object") {
            problems += "E-WIRE-UNSUPPORTED $pointer: a payload definition must be an object"
            return null
        }
        val props = schema.obj("properties").orEmptyObj()
        if (props.isEmpty()) {
            problems += "E-WIRE-UNSUPPORTED $pointer: a payload definition without properties"
            return null
        }
        val required = schema.arr("required").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet()
        val builder = TypeSpec.classBuilder(payloadName(key)).addModifiers(KModifier.PUBLIC, KModifier.DATA)
            .addAnnotation(R.Serializable)
        val doc = listOfNotNull(schema.str("description")?.let(KDoc::escape), "Wire definition `$key`.").joinToString("\n\n")
        builder.addKdoc("%L", doc)
        val ctor = FunSpec.constructorBuilder()
        for ((wireName, raw) in props) {
            val p = raw as? JsonObject
            val at = "$pointer/properties/$wireName"
            if (p == null) {
                problems += "E-WIRE-UNSUPPORTED $at: not a schema"
                continue
            }
            val (base, nullable) = typeOf(p, at) ?: continue
            val optional = nullable || wireName !in required
            val type = base.copy(nullable = optional)
            val name = Names.member(wireName)
            val param = ParameterSpec.builder(name, type)
            if (optional) param.defaultValue("null")
            ctor.addParameter(param.build())
            val prop = PropertySpec.builder(name, type).initializer(name).addModifiers(KModifier.PUBLIC)
                .addAnnotation(AnnotationSpec.builder(R.SerialName).addMember("%S", wireName).build())
            val text = p.str("description")?.let(KDoc::escape)
            val enumLine = p.arr("enum")?.mapNotNull { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotEmpty() }
                ?.joinToString(", ") { "`$it`" }?.let { "One of $it." }
            listOfNotNull(text, enumLine).takeIf { it.isNotEmpty() }?.let { prop.addKdoc("%L", it.joinToString("\n\n")) }
            builder.addProperty(prop.build())
        }
        return builder.primaryConstructor(ctor.build()).build()
    }

    /** The Kotlin type of one property schema and whether it admits null; null after recording a problem. */
    private fun typeOf(p: JsonObject, at: String): Pair<TypeName, Boolean>? {
        p.str("\$ref")?.let { ref ->
            val def = localDef(ref, at) ?: return null
            return ClassName(pkg, payloadName(def)) to false
        }
        val union = p.arr("anyOf") ?: p.arr("oneOf")
        if (union != null || p["allOf"] != null) {
            val arms = union.orEmpty().filterIsInstance<JsonObject>()
            val concrete = arms.filter { it.str("type") != "null" }
            if (concrete.size == 1 && arms.size > 1) return typeOf(concrete.single(), at)?.let { it.first to true }
            if (concrete.size > 1 && at.endsWith("/items")) return R.JsonElement to (concrete.size < arms.size)
            problems += "E-WIRE-UNSUPPORTED $at: a union on a property"
            return null
        }
        val types = when (val t = p["type"]) {
            is JsonPrimitive -> listOf(t.content)
            is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.content }
            else -> emptyList()
        }
        val nullable = "null" in types
        val concrete = types.filter { it != "null" }
        if (concrete.size != 1) {
            problems += "E-WIRE-UNSUPPORTED $at: type ${types.ifEmpty { listOf("<none>") }} is not one type (or one type and null)"
            return null
        }
        val type: TypeName = when (concrete.single()) {
            "string" -> if (p.str("format") == "date-time") R.Instant else STRING
            "integer" -> LONG
            "number" -> DOUBLE
            "boolean" -> BOOLEAN
            "array" -> {
                val items = p.obj("items")
                if (items == null) {
                    problems += "E-WIRE-UNSUPPORTED $at: an array without items"
                    return null
                }
                LIST.parameterizedBy(typeOf(items, "$at/items")?.first ?: return null)
            }
            "object" -> {
                if (p.obj("properties").orEmptyObj().isNotEmpty() && !p.bool("additionalProperties")) {
                    problems += "E-WIRE-UNSUPPORTED $at: an inline object with properties (declare it in \$defs)"
                    return null
                }
                R.JsonObject
            }
            else -> {
                problems += "E-WIRE-UNSUPPORTED $at: type ${concrete.single()}"
                return null
            }
        }
        return type to nullable
    }

    /** `#/$defs/<key>` → key; an external reference or an unknown key is a problem. */
    private fun localDef(ref: String, at: String): String? {
        if (!ref.startsWith("#/\$defs/")) {
            problems += "E-WIRE-UNSUPPORTED $at: external \$ref $ref on a property"
            return null
        }
        val key = ref.removePrefix("#/\$defs/")
        if (key !in defs) {
            problems += "E-WIRE-REF $at: $ref is not defined"
            return null
        }
        return key
    }

    /** Every local payload reference of a frame (direct or inside anyOf); external ones are the envelope's. */
    private fun frameRefs(frame: JsonObject, at: String) {
        val payload = frame.obj("payload") ?: return
        val refs = listOfNotNull(payload.str("\$ref")) +
            payload.arr("anyOf").orEmpty().mapNotNull { (it as? JsonObject)?.str("\$ref") }
        refs.filter { it.startsWith("#") }.forEach { localDef(it, "$at/payload") }
    }

    private fun tables(): TypeSpec {
        val server = wire.obj("server_frames").orEmptyObj()
        val client = wire.obj("client_frames").orEmptyObj()
        val errors = wire.obj("errors").orEmptyObj()
        val closes = wire.obj("close_codes").orEmptyObj()
        val sockets = wire.obj("sockets").orEmptyObj()
        server.forEach { (k, v) -> (v as? JsonObject)?.let { frameRefs(it, "#/server_frames/$k") } }
        client.forEach { (k, v) -> (v as? JsonObject)?.let { frameRefs(it, "#/client_frames/$k") } }
        sockets.forEach { (name, v) ->
            val s = v as? JsonObject ?: return@forEach
            s.arr("server_frames").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.filter { it !in server }
                .forEach { problems += "E-WIRE-REF #/sockets/$name/server_frames: $it is not a declared server frame" }
            s.arr("client_frames").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.filter { it !in client }
                .forEach { problems += "E-WIRE-REF #/sockets/$name/client_frames: $it is not a declared client frame" }
        }

        val root = TypeSpec.objectBuilder(Names.pascal(brick) + "Wire").addModifiers(KModifier.PUBLIC)
            .addKdoc(
                "%L",
                listOfNotNull(
                    wire.str("title")?.let { KDoc.escape(it) + "." },
                    "The socket contract of `${wire.str("module") ?: brick}` ${wire.str("version") ?: ""}, generated from its " +
                        "pinned `wire.json`. The envelope and the protocol frames' own payloads are the realtime substrate's.",
                ).joinToString("\n\n"),
            )
        wire.str("version")?.let {
            root.addProperty(constant("VERSION", STRING, "%S", it, "Version of the backend module the wire describes."))
        }

        val serverObj = TypeSpec.objectBuilder("ServerFrames").addKdoc("Frame types the server sends.")
        server.keys.sorted().forEach { k ->
            val f = server.getValue(k) as? JsonObject ?: return@forEach
            val kind = f.str("kind") ?: "frame"
            val line = "Server frame `$k` ($kind" + (if (f.bool("durable")) ", durable" else "") + ")."
            serverObj.addProperty(constant(constName(k), STRING, "%S", k, listOfNotNull(line, f.str("description")?.let(KDoc::escape)).joinToString("\n\n")))
        }
        serverObj.addProperty(stringSet("all", server.keys.sorted(), "Every server frame type."))
        serverObj.addProperty(stringSet("durable", server.keys.filter { (server[it] as? JsonObject)?.bool("durable") == true }.sorted(), "Journal frames: persisted, carry the envelope `seq`, replayed on resume."))
        serverObj.addProperty(stringSet("signals", server.keys.filter { (server[it] as? JsonObject)?.str("kind") == "signal" }.sorted(), "Module signals: never persisted, never carry `seq`."))
        root.addType(serverObj.build())

        val clientObj = TypeSpec.objectBuilder("ClientFrames").addKdoc("Frame types a client sends.")
        client.keys.sorted().forEach { k ->
            val f = client.getValue(k) as? JsonObject ?: return@forEach
            val codes = f.arr("errors").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
            val line = "Client frame `$k`" + (if (codes.isNotEmpty()) "; refused with ${codes.joinToString(", ") { "`$it`" }}." else ".")
            clientObj.addProperty(constant(constName(k), STRING, "%S", k, listOfNotNull(line, f.str("description")?.let(KDoc::escape)).joinToString("\n\n")))
        }
        clientObj.addProperty(stringSet("all", client.keys.sorted(), "Every client frame type."))
        root.addType(clientObj.build())

        val errorObj = TypeSpec.objectBuilder("Errors").addKdoc("Codes an `error` frame carries.")
        errors.keys.sorted().forEach { k ->
            val e = errors.getValue(k) as? JsonObject
            val answers = e?.arr("answers").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
            val line = "Error `$k`" + (if (answers.isNotEmpty()) ", answering ${answers.joinToString(", ") { "`$it`" }}." else ".")
            errorObj.addProperty(constant(constName(k), STRING, "%S", k, listOfNotNull(line, e?.str("note")?.let(KDoc::escape)).joinToString("\n\n")))
        }
        errorObj.addProperty(stringSet("all", errors.keys.sorted(), "Every error code."))
        root.addType(errorObj.build())

        if (closes.isNotEmpty()) {
            val closeObj = TypeSpec.objectBuilder("CloseCodes").addKdoc("WebSocket close codes the server uses.")
            val sorted = closes.keys.sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
            sorted.forEach { k ->
                val c = closes.getValue(k) as? JsonObject
                val code = k.toIntOrNull()
                if (code == null) {
                    problems += "E-WIRE-UNSUPPORTED #/close_codes/$k: not an integer code"
                    return@forEach
                }
                val name = c?.str("name") ?: "CODE_$k"
                val line = "Close `$k` ($name" + (if (c?.bool("terminal") == true) ", terminal" else "") + ")."
                closeObj.addProperty(constant(constName(name), INT, "%L", code.toString(), listOfNotNull(line, c?.str("meaning")?.let(KDoc::escape)).joinToString("\n\n")))
            }
            closeObj.addProperty(
                PropertySpec.builder("terminal", SET.parameterizedBy(INT)).addModifiers(KModifier.PUBLIC)
                    .initializer("setOf(%L)", sorted.filter { (closes[it] as? JsonObject)?.bool("terminal") == true }.joinToString(", "))
                    .addKdoc("Codes after which the same credential must not reconnect.").build(),
            )
            root.addType(closeObj.build())
        }

        val reasons = server.values.flatMap { (it as? JsonObject)?.arr("reasons").orEmpty().mapNotNull { r -> (r as? JsonPrimitive)?.content } }.distinct().sorted()
        if (reasons.isNotEmpty()) {
            val kickObj = TypeSpec.objectBuilder("KickReasons").addKdoc("Reasons a `kick` frame names.")
            reasons.forEach { kickObj.addProperty(constant(constName(it), STRING, "%S", it, "Kick reason `$it`.")) }
            root.addType(kickObj.build())
        }

        if (sockets.isNotEmpty()) {
            val socketObj = TypeSpec.objectBuilder("Sockets").addKdoc("Socket routes (relative to the service root) and their stream keys.")
            sockets.keys.sorted().forEach { name ->
                val s = sockets.getValue(name) as? JsonObject ?: return@forEach
                s.str("path")?.let { pattern(socketObj, name, "Path", it, "Route of the `$name` socket (${s.str("kind") ?: "stream"}).") }
                s.str("stream")?.let { pattern(socketObj, name, "Stream", it, "Stream key of the `$name` socket.") }
            }
            root.addType(socketObj.build())
        }

        wire.obj("rest_differences")?.let { rd ->
            val renamed = rd.obj("renamed").orEmptyObj().entries.sortedBy { it.key }
                .mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }
            root.addProperty(
                PropertySpec.builder("restRenamed", MAP.parameterizedBy(STRING, STRING)).addModifiers(KModifier.PUBLIC)
                    .initializer(if (renamed.isEmpty()) CodeBlock.of("emptyMap()") else CodeBlock.of("mapOf(%L)", renamed.joinToString(", ") { "\"${it.first}\" to \"${it.second}\"" }))
                    .addKdoc("%L", "Socket field → its REST name in `${rd.str("rest_component") ?: "the REST model"}`; every other field is named alike.")
                    .build(),
            )
        }
        return root.build()
    }

    /** `ws/chat/<uuid:conversation_id>` → `fun conversationPath(conversationId: String)`; no placeholder → a constant. */
    private fun pattern(into: TypeSpec.Builder, socket: String, what: String, template: String, doc: String) {
        val placeholder = Regex("<(?:[a-z]+:)?([A-Za-z_][A-Za-z0-9_]*)>")
        val params = placeholder.findAll(template).map { it.groupValues[1] }.toList()
        if (params.isEmpty()) {
            into.addProperty(constant(constName("${socket}_$what"), STRING, "%S", template, "$doc `$template`."))
            return
        }
        val fn = FunSpec.builder(Names.member(socket) + what).addModifiers(KModifier.PUBLIC).returns(STRING)
            .addKdoc("%L", "$doc `$template`.")
        params.distinct().forEach { fn.addParameter(Names.member(it), STRING) }
        val parts = mutableListOf<CodeBlock>()
        var last = 0
        placeholder.findAll(template).forEach { m ->
            if (m.range.first > last) parts += CodeBlock.of("%S", template.substring(last, m.range.first))
            parts += CodeBlock.of("%N", Names.member(m.groupValues[1]))
            last = m.range.last + 1
        }
        if (last < template.length) parts += CodeBlock.of("%S", template.substring(last))
        fn.addStatement("return %L", parts.joinToCode(" + "))
        into.addFunction(fn.build())
    }

    private fun constant(name: String, type: TypeName, format: String, value: Any, doc: String): PropertySpec =
        PropertySpec.builder(name, type, KModifier.PUBLIC, KModifier.CONST).initializer(format, value).addKdoc("%L", doc).build()

    private fun stringSet(name: String, values: List<String>, doc: String): PropertySpec =
        PropertySpec.builder(name, SET.parameterizedBy(STRING)).addModifiers(KModifier.PUBLIC)
            .initializer(if (values.isEmpty()) CodeBlock.of("emptySet()") else CodeBlock.of("setOf(%L)", values.joinToString(", ") { "\"$it\"" }))
            .addKdoc("%L", doc).build()

    private fun constName(wire: String): String =
        Names.words(wire).joinToString("_") { it.uppercase() }.ifEmpty { "VALUE" }.let { if (it.first().isDigit()) "V_$it" else it }

    private fun JsonArray?.orEmpty(): JsonArray = this ?: JsonArray(emptyList())
}
