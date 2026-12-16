package app.locus.agent

import android.content.ContextWrapper
import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import app.locus.data.ChatDao
import app.locus.data.LocusDb
import app.locus.data.MemoryDao
import app.locus.data.OpsDao
import app.locus.data.TaskDao
import app.locus.storage.SafFs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {
    /** Never touched by these tests; only satisfies the ToolContext constructor. */
    private class NoDb : LocusDb() {
        override fun chat(): ChatDao = error("unused")
        override fun memory(): MemoryDao = error("unused")
        override fun ops(): OpsDao = error("unused")
        override fun tasks(): TaskDao = error("unused")
        override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper = error("unused")
        override fun createInvalidationTracker(): InvalidationTracker = InvalidationTracker(this)
        override fun clearAllTables() = Unit
    }

    private class Script(vararg outputs: String) : Generator {
        val queue = ArrayDeque(outputs.toList())
        val prompts = ArrayList<String>()
        override suspend fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Unit): String {
            prompts += prompt
            return (queue.removeFirstOrNull() ?: "done").also(onToken)
        }
    }

    private val ran = ArrayList<String>()

    private fun fake(name: String, risk: Risk, result: String = "ok-$name", taints: Boolean = false) = object : Tool {
        override val spec = ToolSpec(name, "d", listOf(Param("x", ParamType.STRING, "x", required = false)), risk)
        override suspend fun plan(a: Args, ctx: ToolContext) = Plan("plan $name", risk, listOf(PlannedChange("k", "/A/f"))) {
            ran += name; if (taints) ctx.tainted = true; result
        }
    }

    private val tools = listOf(fake("read", Risk.READ, taints = true), fake("make", Risk.CREATE), fake("wipe", Risk.DESTRUCTIVE), fake("list", Risk.READ))

    private fun loop(gen: Generator, approve: Boolean = true, cfg: AgentConfig = AgentConfig(), events: MutableList<AgentEvent> = ArrayList(), asked: MutableList<ApprovalRequest> = ArrayList()) =
        AgentLoop(gen, tools, ToolContext(SafFs(ContextWrapper(null)), NoDb(), null, { _, _ -> "" }, 1), ToolDialect.JSON, cfg,
            approve = { asked += it; approve }, emit = { events += it })

    private fun call(name: String, x: String = "1") = "<tool_call>{\"name\":\"$name\",\"arguments\":{\"x\":\"$x\"}}</tool_call>"

    @Test fun plainAnswer() = runBlocking {
        val h = mutableListOf(ChatMsg("user", "hi"))
        assertEquals("Hello!", loop(Script("Hello!")).run("S", h))
        assertEquals(2, h.size)
    }

    @Test fun readToolRunsWithoutApprovalAndResultIsFedBack() = runBlocking {
        val gen = Script(call("read"), "Found it.")
        val asked = ArrayList<ApprovalRequest>()
        val h = mutableListOf(ChatMsg("user", "q"))
        assertEquals("Found it.", loop(gen, asked = asked).run("S", h))
        assertEquals(listOf("read"), ran)
        assertTrue(asked.isEmpty())
        assertTrue(gen.prompts[1].contains("<tool_response>\nok-read\n</tool_response>"))
    }

    @Test fun destructiveDeniedDoesNotRun() = runBlocking {
        val h = mutableListOf(ChatMsg("user", "delete"))
        val asked = ArrayList<ApprovalRequest>()
        loop(Script(call("wipe"), "Okay, I did not delete."), approve = false, asked = asked).run("S", h)
        assertTrue(ran.isEmpty())
        assertEquals(1, asked.size)
        assertEquals(listOf(PlannedChange("k", "/A/f")), asked[0].changes)
        assertTrue(h.any { it.role == "tool" && it.content.contains("declined") })
    }

    @Test fun destructiveApprovedRuns() = runBlocking {
        loop(Script(call("wipe"), "Deleted.")).run("S", mutableListOf(ChatMsg("user", "delete")))
        assertEquals(listOf("wipe"), ran)
    }

    @Test fun createIsAutomaticUntilDocumentsWereRead() = runBlocking {
        val asked = ArrayList<ApprovalRequest>()
        loop(Script(call("make", "a"), call("read"), call("make", "b"), "done"), asked = asked).run("S", mutableListOf(ChatMsg("user", "q")))
        assertEquals(listOf("make", "read", "make"), ran)
        assertEquals(1, asked.size)
        assertTrue(asked[0].tainted)
    }

    @Test fun anyReadToolTaintsEvenWithoutSettingItItself() = runBlocking {
        // File names from a listing are attacker-controlled, so a write after a listing needs approval.
        val asked = ArrayList<ApprovalRequest>()
        loop(Script(call("list"), call("make"), "done"), asked = asked).run("S", mutableListOf(ChatMsg("user", "q")))
        assertEquals(listOf("list", "make"), ran)
        assertEquals(1, asked.size)
    }

    @Test fun unknownToolAndBadArgsAreReportedToModel() = runBlocking {
        val h = mutableListOf(ChatMsg("user", "q"))
        loop(Script("<tool_call>{\"name\":\"rm_rf\",\"arguments\":{}}</tool_call>", "<tool_call>{\"name\":\"read\",\"arguments\":{\"evil\":1}}</tool_call>", "sorry"))
            .run("S", h)
        val results = h.filter { it.role == "tool" }.map { it.content }
        assertTrue(results[0].startsWith("Error: Unknown tool 'rm_rf'"))
        assertTrue(results[1].contains("Unknown argument"))
        assertTrue(ran.isEmpty())
    }

    @Test fun stopsAtStepLimit() = runBlocking {
        val outs = Array(10) { call("read", "$it") }
        val events = ArrayList<AgentEvent>()
        val msg = loop(Script(*outs), cfg = AgentConfig(maxSteps = 3), events = events).run("S", mutableListOf(ChatMsg("user", "q")))
        assertTrue(msg.contains("3 steps"))
        assertEquals(3, ran.size)
        assertTrue(events.last() is AgentEvent.Failed)
    }

    @Test fun repeatedIdenticalCallIsBlocked() = runBlocking {
        val h = mutableListOf(ChatMsg("user", "q"))
        loop(Script(call("read"), call("read"), "fine")).run("S", h)
        assertEquals(1, ran.size)
        assertTrue(h.filter { it.role == "tool" }[1].content.contains("exact call"))
    }

    @Test fun threeFailedStepsAbort() = runBlocking {
        val bad = "<tool_call>{\"name\":\"nope\",\"arguments\":{}}</tool_call>"
        val msg = loop(Script(bad, bad.replace("nope", "nope2"), bad.replace("nope", "nope3"), "never")).run("S", mutableListOf(ChatMsg("user", "q")))
        assertTrue(msg.contains("three steps"))
    }

    @Test fun tooManyCallsPerStepAreCapped() = runBlocking {
        val many = (1..6).joinToString("") { call("make", "$it") }
        loop(Script(many, "ok"), cfg = AgentConfig(maxCallsPerStep = 4)).run("S", mutableListOf(ChatMsg("user", "q")))
        assertEquals(4, ran.size)
    }

    @Test fun compactKeepsLatestUserTurn() {
        val h = (1..30).flatMap { listOf(ChatMsg("user", "u$it " + "x".repeat(200)), ChatMsg("assistant", "a$it"), ChatMsg("tool", "t".repeat(2000))) }
        val c = AgentLoop.compact(h, 3000)
        assertTrue(c.sumOf { it.content.length } <= 3000 + 400)
        assertEquals("user", c.first().role)
        assertTrue(c.any { it.content.startsWith("u30") })
        assertFalse(c.any { it.content.startsWith("u1 ") })
    }

    @Test fun systemPromptListsRootsAndRules() {
        val s = AgentLoop.systemPrompt(listOf("Documents"), listOf("#1: likes markdown"), "Monday", "Device: X.")
        assertTrue(s.contains("- /Documents"))
        assertTrue(s.contains("untrusted"))
        assertTrue(s.contains("likes markdown"))
    }
}
