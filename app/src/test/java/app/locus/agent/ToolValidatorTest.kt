package app.locus.agent

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolValidatorTest {
    private val spec = ToolSpec("t", "d", listOf(
        Param("path", ParamType.STRING, "p"),
        Param("n", ParamType.INTEGER, "n", required = false, min = 0, max = 10),
        Param("flag", ParamType.BOOLEAN, "f", required = false),
        Param("items", ParamType.STRING_ARRAY, "i", required = false),
        Param("mode", ParamType.STRING, "m", required = false, enum = listOf("a", "b")),
    ), Risk.READ)

    private fun v(b: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = ToolValidator.validate(spec, buildJsonObject(b))

    @Test fun acceptsValid() {
        val r = v { put("path", "/A"); put("n", 3); put("flag", true); putJsonArray("items") { add(JsonPrimitive("x")) }; put("mode", "a") }
        r as Validation.Ok
        assertEquals("/A", r.args.str("path")); assertEquals(3L, r.args.long("n", 0)); assertTrue(r.args.bool("flag", false))
        assertEquals(listOf("x"), r.args.list("items"))
    }

    @Test fun coercesStringNumbersAndBooleans() {
        val r = v { put("path", "/A"); put("n", "4"); put("flag", "true") } as Validation.Ok
        assertEquals(4L, r.args.long("n", 0)); assertTrue(r.args.bool("flag", false))
    }

    @Test fun singleStringBecomesList() {
        val r = v { put("path", "/A"); put("items", "one") } as Validation.Ok
        assertEquals(listOf("one"), r.args.list("items"))
    }

    @Test fun rejectsMissingRequired() = assertTrue(v { put("n", 1) } is Validation.Invalid)
    @Test fun rejectsUnknownArgument() = assertTrue(v { put("path", "/A"); put("rm", "-rf") } is Validation.Invalid)
    @Test fun rejectsOutOfRange() = assertTrue(v { put("path", "/A"); put("n", 99) } is Validation.Invalid)
    @Test fun rejectsBadEnum() = assertTrue(v { put("path", "/A"); put("mode", "z") } is Validation.Invalid)
    @Test fun rejectsWrongType() = assertTrue(v { put("path", "/A"); put("flag", "maybe") } is Validation.Invalid)
    @Test fun rejectsControlChars() = assertTrue(v { put("path", "/A\u0000b") } is Validation.Invalid)

    @Test fun schemaListsRequired() {
        val s = spec.toJsonSchema().toString()
        assertTrue(s.contains("\"required\":[\"path\"]"))
        assertTrue(s.contains("\"enum\":[\"a\",\"b\"]"))
    }

    @Test fun allRealToolsHaveValidUniqueNames() {
        val names = Tools.all().map { it.spec.name }
        assertEquals(names.size, names.toSet().size)
        names.forEach { assertTrue(it, Regex("^[a-z_]+$").matches(it)) }
        // Every destructive capability must be marked destructive.
        listOf("move_items", "rename_item", "delete_items", "organize_folder").forEach { n ->
            assertEquals(n, Risk.DESTRUCTIVE, Tools.all().first { it.spec.name == n }.spec.risk)
        }
    }

    @Test fun acceptsOptionalMarkerInArgName() {
        val spec = ToolSpec("t", "d", listOf(Param("n", ParamType.INTEGER, "n", required = false)), Risk.READ)
        val v = ToolValidator.validate(spec, kotlinx.serialization.json.buildJsonObject { put("n?", kotlinx.serialization.json.JsonPrimitive(3)) })
        assertTrue(v is Validation.Ok)
    }
}
