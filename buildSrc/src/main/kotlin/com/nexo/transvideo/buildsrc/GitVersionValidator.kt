package com.nexo.transvideo.buildsrc

import java.io.File

data class VersionValidationOptions(
    val releaseChannel: String? = null,
    val allowPendingTag: Boolean = false,
    val checkTagsExist: Boolean = true,
)

data class VersionValidationResult(
    val isValid: Boolean,
    val activeChannel: ChannelVersionInfo,
    val errors: List<String>,
    val warnings: List<String>,
    val checkedCommits: Int,
)

object GitVersionValidator {

    fun validate(
        repoRoot: File,
        manifestFile: File = File(repoRoot, "version.json"),
        options: VersionValidationOptions = VersionValidationOptions(),
    ): VersionValidationResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val manifest = try {
            VersionManifest.load(manifestFile)
        } catch (ex: Exception) {
            throw IllegalStateException("Failed to parse version.json: ${ex.message}", ex)
        }

        val targetInfo = manifest.resolveChannel(options.releaseChannel)

        if (manifest.minSupportedVersionCode > targetInfo.versionCode) {
            errors.add(
                "minSupportedVersionCode (${manifest.minSupportedVersionCode}) exceeds ${targetInfo.channel}.versionCode (${targetInfo.versionCode})."
            )
        }
        if (manifest.stable.versionCode == manifest.beta.versionCode) {
            errors.add(
                "stable.versionCode and beta.versionCode cannot be equal (${manifest.stable.versionCode})."
            )
        }
        validateTagFormat(manifest.stable) { errors.add(it) }
        validateTagFormat(manifest.beta) { errors.add(it) }

        val gitDir = File(repoRoot, ".git")
        if (!gitDir.exists()) {
            errors.add("Git repository (.git) not found at ${repoRoot.absolutePath}. Full Git history is required.")
            return VersionValidationResult(false, targetInfo, errors, warnings, 0)
        }

        val shallowCheck = runGit(repoRoot, "rev-parse", "--is-shallow-repository")
        if (!shallowCheck.success) {
            errors.add("Failed to query Git repository state: ${shallowCheck.output}")
            return VersionValidationResult(false, targetInfo, errors, warnings, 0)
        }
        if (shallowCheck.output.trim() == "true") {
            errors.add("Shallow Git clone detected. Checkout with fetch-depth: 0 so full version history can be validated.")
            return VersionValidationResult(false, targetInfo, errors, warnings, 0)
        }

        val headCheck = runGit(repoRoot, "rev-parse", "--verify", "HEAD")
        if (!headCheck.success) {
            errors.add("Repository has no commits (HEAD missing). Commit version.json before validating.")
            return VersionValidationResult(false, targetInfo, errors, warnings, 0)
        }
        val headSha = headCheck.output.trim()

        val logRes = runGit(repoRoot, "log", "--reverse", "--format=%H", "--", "version.json")
        if (!logRes.success) {
            errors.add("Unable to read Git history for version.json: ${logRes.output}")
            return VersionValidationResult(false, targetInfo, errors, warnings, 0)
        }

        val commits = logRes.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (commits.isEmpty()) {
            errors.add("version.json has no commit history in Git.")
            return VersionValidationResult(false, targetInfo, errors, warnings, 0)
        }

        val latestVersionCommitSha = commits.last()

        // Track historical identities from oldest commit to newest commit.
        // Key: "channel:versionName" -> versionCode
        val seenCodeByIdentity = mutableMapOf<String, Int>()
        val seenIdentityByCode = mutableMapOf<Int, String>()
        val releasedIdentities = mutableMapOf<String, ChannelVersionInfo>()
        var maxCodeSeen = 0

        for (sha in commits) {
            val showRes = runGit(repoRoot, "show", "$sha:version.json")
            if (!showRes.success) continue
            val hist = runCatching { VersionManifest.parse(showRes.output) }.getOrNull() ?: continue
            val isHistoricalSupersededCommit = sha != latestVersionCommitSha
            val sink: MutableList<String> = if (isHistoricalSupersededCommit) warnings else errors
            for (ch in listOf(hist.stable, hist.beta)) {
                val id = "${ch.channel}:${ch.versionName}"
                val prevCodeForId = seenCodeByIdentity[id]
                if (prevCodeForId != null && prevCodeForId != ch.versionCode) {
                    sink.add(
                        "History violation at commit ${sha.take(8)}: versionName '${ch.versionName}' (${ch.channel}) changed versionCode from $prevCodeForId to ${ch.versionCode}."
                    )
                }
                val prevIdForCode = seenIdentityByCode[ch.versionCode]
                if (prevIdForCode != null && prevIdForCode != id) {
                    sink.add(
                        "History violation at commit ${sha.take(8)}: versionCode ${ch.versionCode} reused across '$prevIdForCode' and '$id'."
                    )
                }
                if (prevCodeForId == null && ch.versionCode <= maxCodeSeen) {
                    sink.add(
                        "History violation at commit ${sha.take(8)}: new version '$id' has versionCode ${ch.versionCode} <= previous max $maxCodeSeen."
                    )
                }
                seenCodeByIdentity.putIfAbsent(id, ch.versionCode)
                seenIdentityByCode.putIfAbsent(ch.versionCode, id)
                if (ch.versionCode > maxCodeSeen) {
                    maxCodeSeen = ch.versionCode
                }
                if (ch.status == "released") {
                    releasedIdentities[id] = ch
                }
            }
        }

        // Check current working tree manifest against historical records (handles uncommitted edits before commit/release too).
        for (ch in listOf(manifest.stable, manifest.beta)) {
            val id = "${ch.channel}:${ch.versionName}"
            val prevCodeForId = seenCodeByIdentity[id]
            if (prevCodeForId != null && prevCodeForId != ch.versionCode) {
                errors.add(
                    "Immutable version rule violated: '${ch.versionName}' (${ch.channel}) already exists with versionCode $prevCodeForId, cannot change to ${ch.versionCode}."
                )
            }
            val prevIdForCode = seenIdentityByCode[ch.versionCode]
            if (prevIdForCode != null && prevIdForCode != id) {
                errors.add(
                    "Duplicate versionCode ${ch.versionCode}: already assigned to '$prevIdForCode', cannot assign to '$id'."
                )
            }
            if (prevCodeForId == null && ch.versionCode <= maxCodeSeen) {
                errors.add(
                    "Monotonic versionCode rule violated: new '$id' uses versionCode ${ch.versionCode}, which must be > highest previously issued versionCode ($maxCodeSeen)."
                )
            }
            // Also ensure a previously released versionName cannot be altered in identity if status was released
            val prevReleased = releasedIdentities[id]
            if (prevReleased != null && prevReleased.versionCode != ch.versionCode) {
                errors.add(
                    "Released version '$id' cannot change versionCode (${prevReleased.versionCode} -> ${ch.versionCode})."
                )
            }
        }

        // Ensure current working tree does not downgrade below HEAD's versionCode for each channel
        val headManifestText = runGit(repoRoot, "show", "$headSha:version.json")
        if (headManifestText.success) {
            runCatching { VersionManifest.parse(headManifestText.output) }.getOrNull()?.let { headManifest ->
                if (manifest.stable.versionCode < headManifest.stable.versionCode) {
                    errors.add(
                        "Stable versionCode downgraded (${headManifest.stable.versionCode} -> ${manifest.stable.versionCode})."
                    )
                }
                if (manifest.beta.versionCode < headManifest.beta.versionCode) {
                    errors.add(
                        "Beta versionCode downgraded (${headManifest.beta.versionCode} -> ${manifest.beta.versionCode})."
                    )
                }
            }
        }

        // Validate Git tags for released versions
        if (options.checkTagsExist) {
            val allToVerifyTags = LinkedHashMap<String, ChannelVersionInfo>()
            releasedIdentities.forEach { (k, v) -> allToVerifyTags[k] = v }
            for (ch in listOf(manifest.stable, manifest.beta)) {
                val id = "${ch.channel}:${ch.versionName}"
                if (ch.status == "released") {
                    allToVerifyTags[id] = ch
                }
            }

            for ((_, ch) in allToVerifyTags) {
                val expectedTag = expectedTagFor(ch)
                val currentChannel = manifest.resolveChannel(ch.channel)
                val isSupersededHistorical =
                    ch.versionName != currentChannel.versionName || ch.versionCode != currentChannel.versionCode
                val tagSink: MutableList<String> = if (isSupersededHistorical) warnings else errors
                val isCurrentTargetPendingRelease =
                    options.allowPendingTag && ch.channel == targetInfo.channel && ch.versionName == targetInfo.versionName

                val tagLookup = runGit(repoRoot, "rev-list", "-n", "1", "refs/tags/$expectedTag")
                if (isCurrentTargetPendingRelease) {
                    if (tagLookup.success) {
                        errors.add("Release tag '$expectedTag' already exists on commit ${tagLookup.output.trim().take(8)}. Cannot create duplicate release.")
                    }
                    continue
                }

                if (!tagLookup.success || tagLookup.output.isBlank()) {
                    tagSink.add("Missing release Git tag '$expectedTag' for released ${ch.channel} ${ch.versionName} (code ${ch.versionCode}).")
                    continue
                }

                val tagCommit = tagLookup.output.trim()
                val ancestor = runGit(repoRoot, "merge-base", "--is-ancestor", tagCommit, headSha)
                if (!ancestor.success) {
                    tagSink.add("Release tag '$expectedTag' points to commit ${tagCommit.take(8)} which is not an ancestor of HEAD (${headSha.take(8)}).")
                }

                if (ch.commitSha.isNotBlank() && !tagCommit.startsWith(ch.commitSha) && !ch.commitSha.startsWith(tagCommit)) {
                    tagSink.add("Release tag '$expectedTag' points to ${tagCommit.take(8)} but version.json specifies commitSha '${ch.commitSha}'.")
                }
            }
        }

        return VersionValidationResult(
            isValid = errors.isEmpty(),
            activeChannel = targetInfo,
            errors = errors,
            warnings = warnings,
            checkedCommits = commits.size,
        )
    }

    fun expectedTagFor(info: ChannelVersionInfo): String =
        if (info.tag.isNotBlank()) info.tag
        else if (info.channel == "beta") "beta-v${info.versionName}"
        else "v${info.versionName}"

    private fun validateTagFormat(info: ChannelVersionInfo, onError: (String) -> Unit) {
        val tag = expectedTagFor(info)
        if (info.channel == "stable" && tag.startsWith("beta-")) {
            onError("Stable tag '$tag' must not use beta prefix.")
        }
        if (info.channel == "beta" && !tag.startsWith("beta-")) {
            onError("Beta tag '$tag' must start with 'beta-v' to stay isolated from stable tags.")
        }
        if (tag.startsWith("workflow-")) {
            onError("App release tag '$tag' must not use workflow tag prefix 'workflow-'.")
        }
    }

    internal data class GitCmdResult(val success: Boolean, val output: String)

    internal fun runGit(repoRoot: File, vararg args: String): GitCmdResult {
        return try {
            val process = ProcessBuilder(listOf("git") + args)
                .directory(repoRoot)
                .redirectErrorStream(true)
                .start()
            val out = process.inputStream.bufferedReader().readText().trim()
            val exit = process.waitFor()
            GitCmdResult(exit == 0, out)
        } catch (ex: Exception) {
            GitCmdResult(false, ex.message ?: "git execution failed")
        }
    }
}
