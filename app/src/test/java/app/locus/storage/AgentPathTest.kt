package app.locus.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPathTest {
    @Test fun parsesAndNormalizes() {
        val p = AgentPath.parse(" /Documents//Invoices\\2026/ ").getOrThrow()
        assertEquals(listOf("Documents", "Invoices", "2026"), p.segments)
        assertEquals("/Documents/Invoices/2026", p.toString())
        assertEquals("Documents", p.root)
        assertEquals("/Documents/Invoices", p.parent.toString())
    }

    @Test fun rejectsTraversal() {
        assertTrue(AgentPath.parse("/Documents/../etc").isFailure)
        assertTrue(AgentPath.parse("/Documents/./x").isFailure)
        assertTrue(AgentPath.parse("..").isFailure)
    }

    @Test fun rejectsEmptyAndControl() {
        assertTrue(AgentPath.parse("").isFailure)
        assertTrue(AgentPath.parse("/").isFailure)
        assertTrue(AgentPath.parse("/A/b\u0001").isFailure)
    }

    @Test fun validatesNames() {
        assertTrue(AgentPath.validName("report.md").isSuccess)
        listOf("", "a/b", "a:b", "a*b", "q?", "x|y", "dot.", "..", "<x>", "evil\u202Etxt.exe", "a\u200Bb").forEach { assertTrue(it, AgentPath.validName(it).isFailure) }
    }

    @Test fun childRejectsBadNames() {
        val p = AgentPath.of("Docs")
        assertTrue(runCatching { p.child("../x") }.isFailure)
        assertEquals("/Docs/a.txt", p.child("a.txt").toString())
    }
}
