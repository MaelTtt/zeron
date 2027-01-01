package sh.zeron.android.ui

data class GitProblem(val code: String, val words: String)

data class GitSaid(val title: String, val body: String, val retry: Boolean)

/** The desktop's words for what stopped git (`plugins-builtin/git/locales/en.json`). */
fun gitSaid(problem: GitProblem, device: String, remote: String = "origin"): GitSaid = when (problem.code) {
    "offline" -> GitSaid("Can't reach $device", "It's offline or asleep. Its changes show here once it's back.", true)
    "timeout" -> GitSaid("git took too long", "It may still be working on $device. Try again in a moment.", true)
    "old_engine" -> GitSaid("A newer Zeron is needed on $device", "Update Zeron there to use Git with this chat.", false)
    "not_a_repo" -> GitSaid("Not a git repository", "This chat's folder isn't in a git repository, so there's nothing to compare.", false)
    "rejected" -> GitSaid("The branch moved on $remote", "It has commits you don't. Pull them first, then push.", true)
    "auth" -> GitSaid("$remote said no", "git on $device couldn't sign in to it. Check its credentials there.", true)
    "network" -> GitSaid("Can't reach $remote", "$device couldn't connect to it. Check its network.", true)
    "nothing_staged" -> GitSaid("Nothing is staged", "Tick the files to commit first.", false)
    "no_identity" -> GitSaid("git doesn't know who you are", "Set your name and email for git on $device (git config user.name, user.email).", false)
    "dirty" -> GitSaid("Your changes are in the way", "Switching would overwrite them. Commit or discard them first.", false)
    "pull_conflicts" -> GitSaid("Pulling would conflict", "Your commits and theirs change the same lines. Nothing was changed: merge them in your editor or a terminal.", false)
    "no_base" -> GitSaid("No base branch", "There's no main or master to compare this branch with.", false)
    "no_turn" -> GitSaid("No turn seen yet", "Changes since a turn show once this chat starts its next one.", false)
    "detached" -> GitSaid("No branch to push", "The checkout is on a commit, not a branch. Make a branch first.", false)
    "no_remote" -> GitSaid("Nowhere to push", "This repository has no remote.", false)
    "no_upstream" -> GitSaid("Not on the remote yet", "Push the branch first.", false)
    "bad_name" -> GitSaid("Not a branch name", "Branch names can't have spaces, \"..\", or end in \"/\" or \".lock\".", false)
    "exists" -> GitSaid("That branch exists", "There's a branch by that name already: switch to it instead.", false)
    "no_message" -> GitSaid("No message", "Say what changed, and why.", false)
    "unfinished" -> GitSaid("Something is unfinished", "A merge or rebase is still going in this folder. Finish it on $device first.", false)
    "unsafe_dir" -> GitSaid("Git won't work in this folder", "Git doesn't trust a folder another user owns. On $device, add it with git config --global --add safe.directory, then try again.", false)
    "locked" -> GitSaid("Another git command is running here", "Wait for it to finish, then try again. If nothing is running, remove .git/index.lock on $device.", true)
    else -> GitSaid(
        firstSaid(problem.words) ?: "git couldn't do it",
        "Git stopped in this chat's folder on $device. Try again; if it keeps happening, run the same there in a terminal to see all of it.",
        true,
    )
}

private fun firstSaid(words: String): String? = words.lineSequence()
    .map { it.trim() }
    .firstOrNull { it.isNotEmpty() && !it.startsWith("hint:") }
    ?.replaceFirst(Regex("^(fatal|error|warning):\\s*"), "")
    ?.replaceFirstChar { it.uppercase() }

fun counted(n: Int, one: String, many: String = one + "s"): String = if (n == 1) "1 $one" else "$n $many"

fun unfinishedName(state: String): String = when (state) {
    "merge" -> "Merging"
    "rebase" -> "Rebasing"
    "cherryPick" -> "Cherry-picking"
    else -> "Reverting"
}

/** A note on a line, as the chat's draft takes it. */
fun lineNote(path: String, line: UInt?, old: Boolean, note: String): String =
    "`$path${line?.let { ":$it" }.orEmpty()}`${if (old) " (old)" else ""}: ${note.trim()}"
