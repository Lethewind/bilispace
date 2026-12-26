package dev.lethewind.bilispace.qa

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gradle runs unit tests in the module directory. */
internal fun regressionFlow(): JsonObject =
    Json.parseToJsonElement(File("../qa/bilispace_regression_flow.json").readText()).jsonObject

class RegressionFlowContractTest {
    private val flow = regressionFlow()
    private val steps = flow.getValue("steps").jsonArray.map { it.jsonObject }
    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content
    private fun JsonObject.labels() =
        get("selector")?.jsonObject.orEmpty().filterKeys { it in setOf("text", "desc", "contains") }
            .values.map { it.jsonPrimitive.content }

    @Test fun followsTheVersionOneContract() {
        assertEquals(setOf("schema_version", "name", "description", "package", "defaults", "steps"), flow.keys)
        assertEquals(1, flow.getValue("schema_version").jsonPrimitive.int)
        assertEquals("dev.lethewind.bilispace", flow.text("package"))
        val allowed = mapOf(
            "launch" to setOf("package", "activity", "clear_task"),
            "click" to setOf("selector", "timeout_ms"),
            "scroll" to setOf("selector", "direction"),
            "gesture" to setOf("kind", "rel_x", "rel_y"),
            "global" to setOf("name"),
            "wait" to setOf("selector", "gone", "timeout_ms"),
            "sleep" to setOf("ms"),
            "assert_exists" to setOf("selector", "timeout_ms"),
            "assert_gone" to setOf("selector", "timeout_ms"),
            "snapshot" to setOf("name", "audit", "mode", "pkg"),
        )
        for (step in steps) {
            val action = checkNotNull(step.text("action"))
            // Typing is left out on purpose: this flow never enters or submits anything.
            assertTrue("$step", action in allowed)
            assertTrue("$step", step.keys - setOf("id", "action", "optional") - allowed.getValue(action) == emptySet<String>())
            if (action in setOf("click", "wait", "assert_exists", "assert_gone")) assertEquals("$step", 1, step.labels().size)
            for (key in listOf("rel_x", "rel_y")) {
                step[key]?.let { assertTrue("$step", it.jsonPrimitive.double in 0.0..1.0) }
            }
        }
        assertEquals("step ids must be unique", steps.size, steps.map { it.text("id") }.toSet().size)
        val scenes = steps.filter { it.text("action") == "snapshot" }.map { it.text("name") }
        assertEquals(scenes.size, scenes.toSet().size)
    }

    @Test fun onlyKnownHarmlessControlsAreClicked() {
        val harmless = setOf(
            "推荐", "热门", "搜索", "我的", "设置", "清空", "MR 手势与操作指南", "登录", "打开视频", "暂停", "切换清晰度",
            "1.0x", "1.25x", "关闭弹幕", "开启弹幕", "详情 / 评论", "选集", "弹幕", "热评", "相关推荐", "简介", "返回列表",
        )
        assertEquals(emptySet<String>(), steps.filter { it.text("action") == "click" }.flatMap { it.labels() }.toSet() - harmless)
        // Video card and quality switch steps must target stable accessibility descriptions rather than formatted content.
        for (id in listOf("video_open", "quality_open")) {
            val step = steps.single { it.text("id") == id }
            assertEquals("$id should use desc selector", setOf("desc"), step.getValue("selector").jsonObject.keys)
        }
        // The text button of the same name clears the search history.
        for (step in steps) if ("清空" in step.labels()) assertEquals(setOf("desc"), step.getValue("selector").jsonObject.keys)
        // Coordinates stay on the canvas centre, the dialog body and its scrim. Never near the like button.
        for (step in steps) if (step.text("action") == "gesture") assertTrue("$step", step.getValue("rel_y").jsonPrimitive.double <= 0.5)
    }

    @Test fun everyLabelExistsInTheSources() {
        val sources = File("src/main/java").walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        val built = setOf("1.0x", "1.25x") // Speeds are formatted from numbers.
        for (label in steps.flatMap { it.labels() }.toSet() - built) {
            assertTrue("Missing in sources: $label", if (label == "历史" || label == "选集 · 共") label in sources else "\"$label\"" in sources)
        }
    }
}
