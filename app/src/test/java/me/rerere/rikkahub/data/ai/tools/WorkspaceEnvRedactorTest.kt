package me.rerere.rikkahub.data.ai.tools

import me.rerere.rikkahub.data.model.WorkspaceEnvSnapshot
import me.rerere.rikkahub.data.model.WorkspaceEnvVar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceEnvRedactorTest {

    private fun redactor(
        vararg vars: Pair<String, String>,
        privacy: Boolean = true,
    ): WorkspaceEnvRedactor = WorkspaceEnvRedactor.create(
        WorkspaceEnvSnapshot(
            variables = vars.map { (name, value) -> WorkspaceEnvVar(name = name, value = value) },
            privacyMode = privacy,
        )
    )

    @Test
    fun `privacy off keeps original text`() {
        val r = redactor("GITHUB_TOKEN" to "ghp_secret_value", privacy = false)
        assertTrue(r.isNoop)
        assertEquals(
            "ghp_secret_value",
            r.redact("ghp_secret_value"),
        )
    }

    @Test
    fun `long values are masked`() {
        val r = redactor("GITHUB_TOKEN" to "ghp_secret_value")
        assertEquals("token=[REDACTED]", r.redact("token=ghp_secret_value"))
    }

    @Test
    fun `short values are left alone`() {
        val r = redactor("DEBUG" to "true", "N" to "12")
        assertTrue(r.isNoop)
        assertEquals("DEBUG=true N=12", r.redact("DEBUG=true N=12"))
    }

    @Test
    fun `multiline values match line by line`() {
        val value = "CERT_LINE_ONE_VALUE\nCERT_LINE_TWO_VALUE"
        val r = redactor("CERT" to value)
        assertEquals(
            "1 CERT_LINE_TWO_VALUE\n2 done",
            r.redact("1 CERT_LINE_TWO_VALUE\n2 done"),
        )
    }

    @Test
    fun `longest value wins so short values do not leave remnants`() {
        val r = redactor("A" to "abcdef", "B" to "abcdefghij")
        assertEquals("[REDACTED]", r.redact("abcdefghij"))
        assertEquals("[REDACTED]", r.redact("abcdef"))
    }

    @Test
    fun `json escaped forms are masked too`() {
        val r = redactor("QUOTED" to "say \"hello\" world")
        // 工具输出是 JSON 字符串，值里的引号会变成 \" 的形式
        val json = """{"stdout":"say \"hello\" world"}"""
        assertEquals("""{"stdout":"[REDACTED]"}""", r.redact(json))
    }

    @Test
    fun `no variables means noop`() {
        val r = redactor()
        assertTrue(r.isNoop)
        assertFalse(r.redact("anything").contains("[REDACTED]"))
    }
}