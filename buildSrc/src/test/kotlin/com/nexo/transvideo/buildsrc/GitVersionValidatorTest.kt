package com.nexo.transvideo.buildsrc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitVersionValidatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun manifestJson(
        activeChannel: String = "stable",
        stableName: String = "1.0.0",
        stableCode: Int = 1,
        stableStatus: String = "released",
        stableNotes: String = "Initial release",
        betaName: String = "1.1.0-beta.1",
        betaCode: Int = 2,
        betaStatus: String = "draft",
        betaNotes: String = "Beta preview",
    ): String = """
        {
          "schemaVersion": 1,
          "activeChannel": "$activeChannel",
          "minSupportedVersionCode": 1,
          "stable": {
            "versionName": "$stableName",
            "versionCode": $stableCode,
            "status": "$stableStatus",
            "releasedAt": "2026-12-18",
            "tag": "v$stableName",
            "commitSha": "",
            "releaseNotes": "$stableNotes"
          },
          "beta": {
            "versionName": "$betaName",
            "versionCode": $betaCode,
            "baseStableVersionCode": $stableCode,
            "status": "$betaStatus",
            "releasedAt": "2026-12-18",
            "tag": "beta-v$betaName",
            "commitSha": "",
            "releaseNotes": "$betaNotes"
          },
          "changelog": [
            {
              "channel": "stable",
              "versionName": "$stableName",
              "versionCode": $stableCode,
              "date": "2026-12-18",
              "tag": "v$stableName",
              "notes": ["$stableNotes"]
            },
            {
              "channel": "beta",
              "versionName": "$betaName",
              "versionCode": $betaCode,
              "date": "2026-12-18",
              "tag": "beta-v$betaName",
              "notes": ["$betaNotes"]
            }
          ]
        }
    """.trimIndent()

    private fun git(dir: File, vararg args: String): String {
        val process = ProcessBuilder(listOf("git") + args)
            .directory(dir)
            .redirectErrorStream(true)
            .start()
        val out = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        if (code != 0) {
            throw IllegalStateException("git ${args.joinToString(" ")} failed ($code): $out")
        }
        return out.trim()
    }

    private fun initRepoWithInitialRelease(): File {
        val repo = tempFolder.newFolder("repo")
        git(repo, "init")
        git(repo, "config", "user.email", "test@nexotransv.local")
        git(repo, "config", "user.name", "Test Runner")
        File(repo, "version.json").writeText(manifestJson())
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "chore: initial version 1.0.0")
        git(repo, "tag", "v1.0.0")
        return repo
    }

    @Test
    fun `valid monotonic beta release passes before tagging`() {
        val repo = initRepoWithInitialRelease()
        File(repo, "version.json").writeText(
            manifestJson(betaName = "1.1.0-beta.2", betaCode = 3, betaStatus = "released")
        )
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "chore: bump beta to 3")

        val res = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "beta", allowPendingTag = true),
        )
        assertTrue("Expected valid, errors=${res.errors}", res.isValid)
        assertEquals(3, res.activeChannel.versionCode)
    }

    @Test
    fun `major version bump to 2_0_0 and 2_1_0-beta_1 passes both stable and beta validation`() {
        val repo = initRepoWithInitialRelease()
        File(repo, "version.json").writeText(
            manifestJson(
                stableName = "1.0.0",
                stableCode = 1,
                stableStatus = "released",
                betaName = "1.1.0-beta.2",
                betaCode = 3,
                betaStatus = "draft",
            )
        )
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "chore: beta 1.1.0-beta.2")

        File(repo, "version.json").writeText(
            manifestJson(
                stableName = "2.0.0",
                stableCode = 4,
                stableStatus = "draft",
                betaName = "2.1.0-beta.1",
                betaCode = 5,
                betaStatus = "draft",
            )
        )
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "chore: bump major version to 2.0.0")

        val stableRes = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "stable", allowPendingTag = true),
        )
        val betaRes = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "beta", allowPendingTag = true),
        )
        assertTrue("Expected stable 2.0.0 valid, errors=${stableRes.errors}", stableRes.isValid)
        assertEquals("2.0.0", stableRes.activeChannel.versionName)
        assertEquals(4, stableRes.activeChannel.versionCode)
        assertTrue("Expected beta 2.1.0-beta.1 valid, errors=${betaRes.errors}", betaRes.isValid)
        assertEquals("2.1.0-beta.1", betaRes.activeChannel.versionName)
        assertEquals(5, betaRes.activeChannel.versionCode)
    }

    @Test
    fun `superseded historical collision and missing legacy tag do not block new 2_0_0 release`() {
        val repo = initRepoWithInitialRelease()
        // Simulate legacy commit that reused versionCode 2 for released 1.0.1 without creating tag v1.0.1
        File(repo, "version.json").writeText(
            manifestJson(
                stableName = "1.0.1",
                stableCode = 2,
                stableStatus = "released",
                betaName = "1.1.0-beta.2",
                betaCode = 3,
                betaStatus = "draft",
            )
        )
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "legacy commit with reused code 2 and no v1.0.1 tag")

        // Advance cleanly to 2.0.0 (code 4) and 2.1.0-beta.1 (code 5)
        File(repo, "version.json").writeText(
            manifestJson(
                stableName = "2.0.0",
                stableCode = 4,
                stableStatus = "draft",
                betaName = "2.1.0-beta.1",
                betaCode = 5,
                betaStatus = "draft",
            )
        )
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "chore: bump major version to 2.0.0")

        val stableRes = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "stable", allowPendingTag = true),
        )
        assertTrue("Expected 2.0.0 valid despite superseded history, errors=${stableRes.errors}", stableRes.isValid)
        assertTrue(stableRes.warnings.any { it.contains("v1.0.1") || it.contains("reused") })
    }

    @Test
    fun `duplicate versionCode fails validation`() {
        val repo = initRepoWithInitialRelease()
        File(repo, "version.json").writeText(
            manifestJson(betaName = "1.1.0-beta.2", betaCode = 1, betaStatus = "released")
        )
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "bad duplicate code")

        val res = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "beta", allowPendingTag = true),
        )
        assertFalse(res.isValid)
        assertTrue(res.errors.any { it.contains("Duplicate") || it.contains("reused") || it.contains("versionCode") })
    }

    @Test
    fun `downgraded versionCode fails validation`() {
        val repo = initRepoWithInitialRelease()
        File(repo, "version.json").writeText(
            manifestJson(betaName = "1.1.0-beta.2", betaCode = 3, betaStatus = "draft")
        )
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "bump beta to 3")

        // Now downgrade betaCode from 3 to 2 (or 2 already used by beta.1)
        File(repo, "version.json").writeText(
            manifestJson(betaName = "1.1.0-beta.1", betaCode = 2, betaStatus = "draft")
        )
        val res = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "beta", allowPendingTag = true),
        )
        assertFalse(res.isValid)
        assertTrue(res.errors.any { it.contains("downgraded") })
    }

    @Test
    fun `changing versionCode of already released versionName fails validation`() {
        val repo = initRepoWithInitialRelease()
        File(repo, "version.json").writeText(
            manifestJson(stableName = "1.0.0", stableCode = 5, stableStatus = "released")
        )
        val res = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "stable", allowPendingTag = true),
        )
        assertFalse(res.isValid)
        assertTrue(res.errors.any { it.contains("1.0.0") && it.contains("versionCode") })
    }

    @Test
    fun `editing changelog of released version without changing identity is allowed`() {
        val repo = initRepoWithInitialRelease()
        File(repo, "version.json").writeText(
            manifestJson(stableNotes = "Updated release notes clarifying offline ASR.")
        )
        git(repo, "add", "version.json")
        git(repo, "commit", "-m", "docs: clarify changelog for 1.0.0")

        val res = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "stable", allowPendingTag = false),
        )
        assertTrue("Expected changelog-only edit to pass, errors=${res.errors}", res.isValid)
    }

    @Test
    fun `existing release tag blocks duplicate release`() {
        val repo = initRepoWithInitialRelease()
        val res = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "stable", allowPendingTag = true),
        )
        assertFalse(res.isValid)
        assertTrue(res.errors.any { it.contains("already exists") })
    }

    @Test
    fun `missing tag for released version fails validation`() {
        val repo = initRepoWithInitialRelease()
        git(repo, "tag", "-d", "v1.0.0")
        val res = GitVersionValidator.validate(
            repo,
            options = VersionValidationOptions(releaseChannel = "stable", allowPendingTag = false),
        )
        assertFalse(res.isValid)
        assertTrue(res.errors.any { it.contains("Missing release Git tag") })
    }

    @Test
    fun `shallow clone fails validation`() {
        val origin = initRepoWithInitialRelease()
        File(origin, "version.json").writeText(manifestJson(betaName = "1.1.0-beta.2", betaCode = 3))
        git(origin, "add", "version.json")
        git(origin, "commit", "-m", "second commit")

        val shallowDir = tempFolder.newFolder("shallow")
        git(shallowDir, "clone", "--depth=1", "file://${origin.absolutePath}", ".")

        val res = GitVersionValidator.validate(shallowDir)
        assertFalse(res.isValid)
        assertTrue(res.errors.any { it.contains("Shallow Git clone") })
    }

    @Test
    fun `changelog generator keeps stable and beta separated`() {
        val repo = initRepoWithInitialRelease()
        val manifest = VersionManifest.load(File(repo, "version.json"))
        val stableMd = ChangelogGenerator.generateMarkdown(manifest, repo, channelFilter = "stable")
        val betaMd = ChangelogGenerator.generateMarkdown(manifest, repo, channelFilter = "beta")

        assertTrue(stableMd.contains("1.0.0"))
        assertFalse(stableMd.contains("1.1.0-beta.1"))
        assertTrue(betaMd.contains("1.1.0-beta.1"))
        assertFalse(betaMd.contains("1.0.0"))
    }
}
