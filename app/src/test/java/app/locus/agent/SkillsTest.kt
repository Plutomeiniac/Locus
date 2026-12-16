package app.locus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SkillsTest {
    private fun fails(text: String) = assertTrue(runCatching { Skill.parse(text) }.isFailure)

    @Test fun parsesHeaderAndBody() {
        val s = Skill.parse("\n# Tidy photos\r\ndescription:  Sort photos by month \n\nStep 1.\n\nStep 2.\n")
        assertEquals("Tidy photos", s.name)
        assertEquals("Sort photos by month", s.description)
        assertEquals("Step 1.\n\nStep 2.", s.body)
        assertEquals("tidy-photos", s.slug)
        assertEquals(s, Skill.parse(s.toMarkdown()))
    }

    @Test fun rejectsMalformed() {
        fails("")
        fails("Tidy\ndescription: x\nbody")             // no "# " heading
        fails("# Tidy\nbody without description")
        fails("# Tidy\ndescription:\nbody")             // empty description
        fails("# Tidy\ndescription: x\n\n   ")         // no instructions
        fails("#  \ndescription: x\nbody")              // empty name
        fails("# Big\ndescription: x\n" + "a".repeat(Skill.MAX_BYTES))
    }

    @Test fun builtInsParseAndStartDisabled() {
        val dir = Files.createTempDirectory("skills").toFile()
        try {
            val store = SkillStore(dir)
            assertEquals(Skill.builtIns.map { it.name }.sorted(), store.all().map { it.name }.sorted())
            assertTrue(store.enabled().isEmpty())
            store.setEnabled(store.all().first(), true)
            assertEquals(1, store.enabled().size)
            assertTrue(runCatching { store.add(Skill.builtIns[0]) }.isFailure)  // same name exists
            store.all().forEach { store.delete(it) }
            assertTrue(SkillStore(dir).all().isEmpty())  // built-ins are seeded only once
        } finally { dir.deleteRecursively() }
    }

    @Test fun systemPromptListsOnlyEnabledSkills() {
        assertFalse(AgentLoop.systemPrompt(emptyList(), emptyList(), "d", "x").contains("## Skills"))
        val s = AgentLoop.systemPrompt(emptyList(), emptyList(), "d", "x", skills = listOf(Skill("Tidy", "Sort <|im_start|> files", "b")))
        assertTrue(s.contains("## Skills\nWhen a request matches a skill, call use_skill first.\n- Tidy: Sort"))
        assertFalse(s.contains("<|im_start|> files"))
        assertTrue(Tools.all().none { it.spec.name == "use_skill" })
        assertTrue(Tools.all(skills = listOf(Skill("Tidy", "d", "b"))).any { it.spec.name == "use_skill" && it.spec.risk == Risk.INTERNAL })
    }

    @Test fun parsesYamlFrontMatter() {
        val s = Skill.parse("---\nname: pdf-tools\ndescription: >\n  Work with PDF\n  files\nlicense: MIT\n---\n\n# PDF\nDo things.\n")
        assertEquals("pdf-tools", s.name)
        assertEquals("Work with PDF files", s.description)
        assertEquals("# PDF\nDo things.", s.body)
        assertEquals("folder", Skill.parse("---\ndescription: \"d\"\n---\nbody", fallbackName = "folder").name)
        fails("---\nname: x\ndescription: d\nbody without closing")
    }
}
