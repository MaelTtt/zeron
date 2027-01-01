package sh.zeron.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.zeron_core.DiffBody
import uniffi.zeron_core.DiffLine
import uniffi.zeron_core.DiffLineKind
import uniffi.zeron_core.GitFileKind
import uniffi.zeron_core.GitStage
import uniffi.zeron_core.GitStatus
import uniffi.zeron_core.GitStatusFile

class GitRowsTest {
    private fun file(path: String, old: String? = null, binary: Boolean = false) =
        ChangedFile(path, old, GitFileKind.MODIFIED, binary = binary)

    private fun body(vararg lines: String, cut: Boolean = false) =
        DiffBody(lines.mapIndexed { i, text -> DiffLine(DiffLineKind.ADDED, null, (i + 1).toUInt(), text, emptyList()) }, cut)

    private fun rows(files: List<ChangedFile>, open: Set<String> = emptySet(), folded: Set<String> = emptySet(), bodies: Map<String, DiffBody> = emptyMap(), note: NotedLine? = null) =
        diffRows(files, open, folded, bodies, note).map { it.key }

    @Test fun foldersHoldTheirFilesInOrder() {
        assertEquals(
            listOf("d:", "f:README.md", "d:src", "f:src/a.rs", "f:src/B.rs"),
            rows(listOf(file("src/B.rs"), file("README.md"), file("src/a.rs"))),
        )
    }

    @Test fun aFoldedFolderHidesItsOpenFiles() {
        assertEquals(listOf("d:src"), rows(listOf(file("src/a.rs")), open = setOf("src/a.rs"), folded = setOf("src"), bodies = mapOf("src/a.rs" to body("x"))))
    }

    @Test fun aNoteSitsUnderItsLine() {
        assertEquals(
            listOf("d:", "f:a", "l:a:0", "n:a:0", "l:a:1"),
            rows(listOf(file("a")), open = setOf("a"), bodies = mapOf("a" to body("x", "y")), note = NotedLine("a", 0)),
        )
    }

    @Test fun anOpenFileWithoutLinesSaysWhy() {
        fun foot(file: ChangedFile, body: DiffBody?) =
            (diffRows(listOf(file), setOf(file.path), emptySet(), listOfNotNull(body?.let { file.path to it }).toMap()).last() as DiffRow.Foot).text
        assertEquals(null, foot(file("a"), null))
        assertTrue(foot(file("a", binary = true), null)!!.contains("binary"))
        assertTrue(foot(file("a", old = "b"), body())!!.startsWith("Moved"))
        assertTrue(foot(file("a"), body("x", cut = true))!!.contains("long"))
    }

    @Test fun workingFilesKeepTheirStageAndGainTheirCounts() {
        val status = GitStatus(
            "/r", "1", "main", "abc", null, 0u, 0u, null, 0u, 0u, null, null,
            listOf(
                GitStatusFile("a", null, GitFileKind.MODIFIED, GitStage.PARTIAL),
                GitStatusFile("new", null, GitFileKind.ADDED, GitStage.UNSTAGED),
            ),
        )
        val files = workingFiles(status, listOf(ChangedFile("a", null, GitFileKind.MODIFIED, 3, 1), ChangedFile("gone", null, GitFileKind.DELETED, 0, 9)))
        assertEquals(listOf("a", "new"), files.map { it.path })
        assertEquals(listOf(3, 0), files.map { it.additions })
        assertEquals(listOf(GitStage.PARTIAL, GitStage.UNSTAGED), files.map { it.stage })
    }

    @Test fun aLineNoteNamesItsPlace() {
        assertEquals("`src/a.rs:12`: rename this", lineNote("src/a.rs", 12u, false, " rename this\n"))
        assertEquals("`src/a.rs:4` (old): keep it", lineNote("src/a.rs", 4u, true, "keep it"))
    }

    @Test fun gitsOwnWordsAreUsedWhenItHasNone() {
        val said = gitSaid(GitProblem("other", "hint: try x\nfatal: bad object abc\nmore"), "blackbox")
        assertEquals("Bad object abc", said.title)
        assertEquals("git couldn't do it", gitSaid(GitProblem("other", ""), "blackbox").title)
        assertEquals("The branch moved on origin", gitSaid(GitProblem("rejected", ""), "blackbox").title)
    }
}
