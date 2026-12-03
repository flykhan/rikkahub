package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.InputSchema
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 百炼（DashScope）会逐节点校验 tools[].function.parameters：
 * 顶层不是 object、属性节点写成数组、array 缺 items，都会让整个请求 400
 * （InternalError.Algo.InvalidParameter），所以这里按线上序列化出来的形态守一遍。
 */
class SubagentToolSchemaTest {

    @Test
    fun `spawn agent schema is strict openai compatible`() {
        val root = Json.encodeToJsonElement(InputSchema.serializer(), subagentToolSchema()).jsonObject

        assertEquals("object", type(root, "parameters"))
        assertEquals(
            listOf("tasks"),
            (root["required"] as? JsonArray)?.map { (it as JsonPrimitive).content },
        )

        val properties = obj(root["properties"], "parameters.properties")
        assertEquals(setOf("tasks", "approved_plan_id"), properties.keys)
        assertPropertySchemas(properties, "parameters.properties")
    }

    private fun obj(element: JsonElement?, path: String): JsonObject =
        element as? JsonObject ?: error("$path 必须是 schema 对象")

    private fun type(node: JsonObject, path: String): String =
        (node["type"] as? JsonPrimitive)?.contentOrNull ?: error("$path 缺 type")

    private fun assertPropertySchemas(properties: JsonObject, path: String) {
        properties.forEach { (name, raw) ->
            val nodePath = "$path.$name"
            val schema = obj(raw, nodePath)
            val nodeType = type(schema, nodePath)
            when (nodeType) {
                "object" -> assertPropertySchemas(
                    obj(schema["properties"], "$nodePath.properties"),
                    "$nodePath.properties",
                )

                "array" -> {
                    val items = obj(schema["items"], "$nodePath.items")
                    when (val itemType = type(items, "$nodePath.items")) {
                        "object" -> assertPropertySchemas(
                            obj(items["properties"], "$nodePath.items.properties"),
                            "$nodePath.items.properties",
                        )

                        "string", "integer", "number", "boolean" -> Unit
                        else -> error("$nodePath.items 的 type 不认识：$itemType")
                    }
                }

                "string", "integer", "number", "boolean" -> Unit
                else -> error("$nodePath 的 type 不认识：$nodeType")
            }
            (schema["enum"] as? JsonArray)?.forEach { entry ->
                if ((entry as? JsonPrimitive)?.isString != true) error("$nodePath.enum 只能是字符串")
            }
            (schema["required"] as? JsonArray)?.forEach { entry ->
                if ((entry as? JsonPrimitive)?.isString != true) error("$nodePath.required 只能是字符串")
            }
        }
    }
}