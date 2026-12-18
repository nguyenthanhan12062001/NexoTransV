package com.nexo.transvideo.buildsrc

import java.io.File

object ChangelogGenerator {

    fun generateMarkdown(
        manifest: VersionManifest,
        repoRoot: File,
        channelFilter: String? = null,
    ): String {
        val entries = manifest.changelog
            .filter { channelFilter == null || it.channel == channelFilter.lowercase() }
            .sortedByDescending { it.versionCode }

        val title = when (channelFilter?.lowercase()) {
            "stable" -> "# NexoTransV Changelog (Stable)"
            "beta" -> "# NexoTransV Changelog (Beta)"
            else -> "# NexoTransV Changelog"
        }

        val sb = StringBuilder()
        sb.appendLine(title)
        sb.appendLine()
        if (channelFilter == null) {
            sb.appendLine("> Stable and Beta release histories are tracked independently.")
            sb.appendLine()
        }

        if (entries.isEmpty()) {
            sb.appendLine("_No releases recorded for this channel yet._")
            return sb.toString()
        }

        for (entry in entries) {
            val tag = entry.tag.ifBlank {
                if (entry.channel == "beta") "beta-v${entry.versionName}" else "v${entry.versionName}"
            }
            sb.appendLine("## [${entry.versionName}] (code ${entry.versionCode}) — ${entry.channel.uppercase()} — ${entry.date}")
            sb.appendLine("- Tag: `$tag`")
            if (entry.notes.isEmpty()) {
                sb.appendLine("- No release notes recorded.")
            } else {
                for (note in entry.notes) {
                    sb.appendLine("- $note")
                }
            }
            val gitCommits = fetchGitCommitsForTag(repoRoot, tag)
            if (gitCommits.isNotEmpty()) {
                sb.appendLine("- Git history:")
                gitCommits.take(15).forEach { line ->
                    sb.appendLine("  - $line")
                }
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun fetchGitCommitsForTag(repoRoot: File, tag: String): List<String> {
        if (!File(repoRoot, ".git").exists()) return emptyList()
        val exists = GitVersionValidator.runGit(repoRoot, "rev-parse", "--verify", "refs/tags/$tag")
        if (!exists.success) return emptyList()
        val log = GitVersionValidator.runGit(repoRoot, "log", "-n", "10", "--format=%h %s (%ad)", "--date=short", tag)
        if (!log.success || log.output.isBlank()) return emptyList()
        return log.output.lines().filter { it.isNotBlank() }
    }
}
