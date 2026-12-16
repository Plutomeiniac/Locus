package app.locus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GithubSkillsTest {
    @Test fun parsesRepoTreeAndBlobLinks() {
        assertEquals(GithubSkills.Link("a", "b", null, ""), GithubSkills.parseLink("https://github.com/a/b.git/"))
        assertEquals(GithubSkills.Link("a", "b", "main", "skills/x"), GithubSkills.parseLink("github.com/a/b/tree/main/skills/x"))
        assertEquals(GithubSkills.Link("a", "b", "v1", "s/SKILL.md"), GithubSkills.parseLink("https://www.github.com/a/b/blob/v1/s/SKILL.md?plain=1"))
    }

    @Test fun rejectsNonGithubAndTraversal() {
        assertNull(GithubSkills.parseLink("https://example.com/a/b"))
        assertNull(GithubSkills.parseLink("https://github.com/a/b/tree/main/../x"))
        assertNull(GithubSkills.parseLink("https://github.com/a/b/issues/1"))
        assertNull(GithubSkills.parseLink("https://github.com/a"))
    }

    @Test fun picksSkillFilesUnderPrefixOnly() {
        val paths = listOf("SKILL.md", "a/SKILL.md", "a/b/skill.md", "ab/SKILL.md", "a/README.md")
        assertEquals(listOf("SKILL.md", "a/SKILL.md", "a/b/skill.md", "ab/SKILL.md"), GithubSkills.pickSkillFiles(paths, ""))
        assertEquals(listOf("a/SKILL.md", "a/b/skill.md"), GithubSkills.pickSkillFiles(paths, "a"))
        assertEquals(GithubSkills.MAX_SKILLS, GithubSkills.pickSkillFiles((1..20).map { "s$it/SKILL.md" }, "").size)
    }

    @Test fun nonHttpsLinkIsRefusedBeforeAnyRequest() {
        assertTrue(runCatching { GithubSkills.fetch("http://example.com/x.md", "ua") }.exceptionOrNull()?.message!!.contains("https"))
        assertTrue(runCatching { GithubSkills.fetch("file:///sdcard/x.md", "ua") }.isFailure)
    }
}
