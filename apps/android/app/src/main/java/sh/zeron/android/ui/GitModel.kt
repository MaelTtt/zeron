package sh.zeron.android.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.zeron_core.CoreClient
import uniffi.zeron_core.DiffBody
import uniffi.zeron_core.GitAction
import uniffi.zeron_core.GitCommitInfo
import uniffi.zeron_core.GitDiff
import uniffi.zeron_core.GitException
import uniffi.zeron_core.GitFileKind
import uniffi.zeron_core.GitHistoryItem
import uniffi.zeron_core.GitScope
import uniffi.zeron_core.GitStage
import uniffi.zeron_core.GitStatus
import uniffi.zeron_core.GraphRow
import uniffi.zeron_core.gitGraph

enum class GitTab { Changes, History }

enum class ChangesScope(val label: String, val about: String) {
    Working("Working tree", "Since the last commit, staged or not"),
    Branch("Branch", "Everything since this branch left its base"),
    Turn("Last turn", "What this chat's last turn changed"),
}

enum class GitWork { Commit, Push, Pull, Fetch, Discard, Stage, Branch }

data class ChangedFile(
    val path: String,
    val oldPath: String?,
    val kind: GitFileKind,
    val additions: Int = 0,
    val deletions: Int = 0,
    val binary: Boolean = false,
    /** Null where there is nothing to stage: a branch, a turn, a commit. */
    val stage: GitStage? = null,
) {
    val name get() = path.substringAfterLast('/')
    val folder get() = path.substringBeforeLast('/', "")
}

fun Throwable.gitProblem(): GitProblem = when (this) {
    is GitException.Refused -> GitProblem(code, words)
    else -> GitProblem("other", message.orEmpty())
}

/** The files of the working tree with their stages, and the lines each gained and lost. */
internal fun workingFiles(status: GitStatus, changed: List<ChangedFile>): List<ChangedFile> {
    val counts = changed.associateBy { it.path }
    return status.files.map { file ->
        val count = counts[file.path]
        ChangedFile(file.path, file.oldPath, file.kind, count?.additions ?: 0, count?.deletions ?: 0, count?.binary ?: false, file.stage)
    }
}

/** The files of one diff, with what is open and folded among them. */
@Stable
class DiffFiles(private val scope: CoroutineScope) {
    var diff by mutableStateOf<GitDiff?>(null)
        private set
    var files by mutableStateOf<List<ChangedFile>>(emptyList())
        private set
    var open by mutableStateOf<Set<String>>(emptySet())
        private set
    var folded by mutableStateOf<Set<String>>(emptySet())
        private set
    var bodies by mutableStateOf<Map<String, DiffBody>>(emptyMap())
        private set

    /** Reads the open files' lines before showing any of it, so that an open diff never blinks. */
    suspend fun show(next: GitDiff?) {
        if (next != null && next.checksum() == diff?.checksum()) return
        val wanted = open
        val (list, lines) = withContext(Dispatchers.Default) {
            next?.files().orEmpty().map {
                ChangedFile(it.path, it.oldPath, it.kind, it.additions.toInt(), it.deletions.toInt(), it.binary)
            } to wanted.associateWith { next?.body(it) ?: DiffBody(emptyList(), false) }
        }
        diff = next
        files = list
        bodies = lines
        open = open intersect list.map { it.path }.toSet()
        for (path in open - lines.keys) read(path)
    }

    fun clear() {
        diff = null
        files = emptyList()
        open = emptySet()
        bodies = emptyMap()
    }

    fun toggle(path: String) {
        if (path in open) {
            open = open - path
            return
        }
        open = open + path
        if (path !in bodies) read(path)
    }

    private fun read(path: String) {
        val source = diff ?: return
        scope.launch {
            val body = withContext(Dispatchers.Default) { source.body(path) }
            if (diff === source) bodies = bodies + (path to body)
        }
    }

    fun fold(folder: String) {
        folded = if (folder in folded) folded - folder else folded + folder
    }
}

@Stable
class GitModel(private val core: CoreClient, val chatId: String, private val scope: CoroutineScope) {
    var status by mutableStateOf<GitStatus?>(null)
        private set
    var which by mutableStateOf(ChangesScope.Working)
        private set
    val changes = DiffFiles(scope)
    /** Whether [changes] holds what [which] asks for. */
    var loaded by mutableStateOf(false)
        private set
    var loadProblem by mutableStateOf<GitProblem?>(null)
        private set
    var acting by mutableStateOf<GitWork?>(null)
        private set
    var actProblem by mutableStateOf<Pair<GitWork, GitProblem>?>(null)
    var message by mutableStateOf("")

    val history = HistoryModel(this, core, chatId, scope)

    private val loading = Mutex()
    private val staging = Mutex()
    private var stagings by mutableIntStateOf(0)
    /** What git last said, before the ticks now under way. */
    private var settled: GitStatus? = null
    private var refused = false
    private var shown: String? = null

    val files: List<ChangedFile>
        get() {
            val status = status
            return if (which == ChangesScope.Working && status != null) workingFiles(status, changes.files) else changes.files
        }

    /** The branch and how much changed, without the diff. */
    suspend fun peek() {
        try {
            sync(core.gitStatus(chatId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The tab itself says what is wrong when it is opened.
        }
    }

    internal fun sync(now: GitStatus) {
        if (stagings == 0) status = now
    }

    suspend fun load(force: Boolean = false) = loading.withLock {
        val asked = which
        try {
            val now = core.gitStatus(chatId)
            // A tick made meanwhile isn't in this answer; the last one to finish loads again.
            if (stagings > 0) return@withLock
            val key = "$asked ${now.revision} ${now.headSha} ${now.base}"
            if (force || key != shown || !loaded) {
                val scope = when (asked) {
                    ChangesScope.Working -> GitScope.Working
                    ChangesScope.Branch -> GitScope.Branch(now.base ?: throw GitException.Refused("no_base", ""))
                    ChangesScope.Turn -> GitScope.Turn
                }
                val diff = if (asked == ChangesScope.Working && now.files.isEmpty()) null else core.gitDiff(chatId, now.root, scope)
                if (which != asked || stagings > 0) return@withLock
                changes.show(diff)
                shown = key
            }
            status = now
            loaded = true
            loadProblem = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (which == asked) loadProblem = e.gitProblem()
        }
    }

    fun reload() {
        loadProblem = null
        scope.launch { load(force = true) }
    }

    fun choose(next: ChangesScope) {
        if (next == which) return
        which = next
        loaded = false
        shown = null
        changes.clear()
        reload()
    }

    /** Ticks show at once; git hears of them one after the other. */
    fun stage(paths: List<String>, on: Boolean) = stage(on, paths.toSet(), if (on) GitAction.Stage(paths) else GitAction.Unstage(paths))

    fun stageAll(on: Boolean) = stage(on, null, if (on) GitAction.StageAll else GitAction.UnstageAll)

    private fun stage(on: Boolean, paths: Set<String>?, action: GitAction) {
        val before = status ?: return
        if (stagings == 0) settled = before
        status = before.copy(
            files = before.files.map {
                if (paths == null || it.path in paths) it.copy(stage = if (on) GitStage.STAGED else GitStage.UNSTAGED) else it
            },
        )
        stagings++
        scope.launch {
            try {
                staging.withLock { core.runGit(chatId, action) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actProblem = GitWork.Stage to e.gitProblem()
                refused = true
            } finally {
                stagings--
            }
            if (stagings > 0) return@launch
            // The reload puts the truth back, unless the computer can't be reached for it either.
            if (refused) status = settled
            refused = false
            load(force = true)
        }
    }

    fun act(work: GitWork, action: GitAction, then: () -> Unit = {}): Job? {
        if (acting != null) return null
        acting = work
        actProblem = null
        return scope.launch {
            val done = try {
                staging.withLock { core.runGit(chatId, action) }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actProblem = work to e.gitProblem()
                false
            } finally {
                acting = null
            }
            if (done) then()
            load(force = true)
            if (work != GitWork.Discard && history.opened) history.load()
        }
    }

    fun commit(push: Boolean, amend: Boolean) {
        act(GitWork.Commit, GitAction.Commit(message.trim(), amend)) {
            message = ""
            if (push) act(GitWork.Push, GitAction.Push)
        }
    }

    fun push() { act(GitWork.Push, GitAction.Push) }

    fun pull(thenPush: Boolean = false) {
        act(GitWork.Pull, GitAction.Pull) { if (thenPush) push() }
    }

    fun discard(paths: List<String>) { act(GitWork.Discard, GitAction.Discard(paths)) }
}

@Stable
class HistoryModel(private val git: GitModel, private val core: CoreClient, private val chatId: String, private val scope: CoroutineScope) {
    var commits by mutableStateOf<List<GitHistoryItem>>(emptyList())
        private set
    var graph by mutableStateOf<List<GraphRow>>(emptyList())
        private set
    var head by mutableStateOf<String?>(null)
        private set
    var next by mutableStateOf<UInt?>(null)
        private set
    var query by mutableStateOf("")
        private set
    var everyBranch by mutableStateOf(false)
        private set
    var opened by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var problem by mutableStateOf<GitProblem?>(null)
        private set

    var chosen by mutableStateOf<GitHistoryItem?>(null)
        private set
    var detail by mutableStateOf<GitCommitInfo?>(null)
        private set
    var detailProblem by mutableStateOf<GitProblem?>(null)
        private set
    val detailFiles = DiffFiles(scope)
    var detailLoaded by mutableStateOf(false)
        private set
    private var choosing: Job? = null
    private var searching: Job? = null
    private var asked = 0

    suspend fun load() {
        val turn = ++asked
        try {
            val status = core.gitStatus(chatId)
            val page = core.gitHistory(chatId, query.trim(), everyBranch, 0u, maxOf(PAGE, commits.size.coerceAtMost(200)).toUInt())
            val rows = withContext(Dispatchers.Default) { draw(page.commits) }
            if (turn != asked) return
            commits = page.commits
            graph = rows
            head = page.headSha
            next = page.nextCursor
            problem = null
            opened = true
            git.sync(status)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (turn == asked) problem = e.gitProblem()
        }
    }

    /** A search leaves out commits between two it finds, so there is no line to draw. */
    private fun draw(list: List<GitHistoryItem>): List<GraphRow> = if (query.isBlank()) gitGraph(list) else emptyList()

    fun reload() {
        problem = null
        scope.launch { load() }
    }

    fun more() {
        val cursor = next ?: return
        if (loadingMore) return
        loadingMore = true
        val turn = asked
        scope.launch {
            try {
                val page = core.gitHistory(chatId, query.trim(), everyBranch, cursor, PAGE.toUInt())
                val known = commits.mapTo(HashSet()) { it.sha }
                val all = commits + page.commits.filter { it.sha !in known }
                val rows = withContext(Dispatchers.Default) { draw(all) }
                if (turn == asked) {
                    commits = all
                    graph = rows
                    next = page.nextCursor
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (turn == asked) problem = e.gitProblem()
            } finally {
                loadingMore = false
            }
        }
    }

    fun search(text: String) {
        query = text
        asked++
        searching?.cancel()
        searching = scope.launch {
            delay(250)
            load()
        }
    }

    fun toggleEveryBranch() {
        everyBranch = !everyBranch
        reload()
    }

    fun choose(commit: GitHistoryItem?) {
        choosing?.cancel()
        chosen = commit
        detail = null
        detailProblem = null
        detailLoaded = false
        detailFiles.clear()
        if (commit == null) return
        choosing = scope.launch {
            try {
                detail = core.gitCommit(chatId, commit.sha)
                val root = git.status?.root ?: core.gitStatus(chatId).root
                detailFiles.show(core.gitDiff(chatId, root, GitScope.Commit(commit.sha)))
                detailLoaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                detailProblem = e.gitProblem()
            }
        }
    }

    fun openParent(sha: String) {
        choose(commits.firstOrNull { it.sha == sha } ?: GitHistoryItem(sha, emptyList(), "", "", "", 0, emptyList()))
    }

    private companion object {
        const val PAGE = 50
    }
}
