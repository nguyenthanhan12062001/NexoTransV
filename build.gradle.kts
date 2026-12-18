import com.nexo.transvideo.buildsrc.ChangelogGenerator
import com.nexo.transvideo.buildsrc.GitVersionValidator
import com.nexo.transvideo.buildsrc.VersionManifest
import com.nexo.transvideo.buildsrc.VersionValidationOptions

// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
  alias(libs.plugins.secrets) apply false
  alias(libs.plugins.google.services) apply false
}

tasks.register("validateVersionManifest") {
  group = "verification"
  description = "Validates version.json against full Git history and Git release tags."
  doLast {
    val channelProp = project.findProperty("releaseChannel")?.toString()
    val allowPending = project.findProperty("allowPendingTag")?.toString()?.toBoolean() ?: false
    val checkTags = project.findProperty("checkTagsExist")?.toString()?.toBoolean() ?: true
    val result = GitVersionValidator.validate(
      repoRoot = rootProject.projectDir,
      manifestFile = rootProject.file("version.json"),
      options = VersionValidationOptions(
        releaseChannel = channelProp,
        allowPendingTag = allowPending,
        checkTagsExist = checkTags,
      ),
    )
    if (!result.isValid) {
      val details = result.errors.joinToString(separator = "\n - ", prefix = "\n - ")
      throw GradleException("version.json validation failed:$details")
    }
    logger.lifecycle(
      "version.json valid: channel=${result.activeChannel.channel}, " +
        "versionName=${result.activeChannel.versionName}, " +
        "versionCode=${result.activeChannel.versionCode}, " +
        "checkedCommits=${result.checkedCommits}"
    )
  }
}

tasks.register("generateChangelog") {
  group = "documentation"
  description = "Generates CHANGELOG.md, CHANGELOG_STABLE.md, and CHANGELOG_BETA.md from version.json and Git history."
  doLast {
    val manifest = VersionManifest.load(rootProject.file("version.json"))
    rootProject.file("CHANGELOG.md").writeText(
      ChangelogGenerator.generateMarkdown(manifest, rootProject.projectDir, channelFilter = null)
    )
    rootProject.file("CHANGELOG_STABLE.md").writeText(
      ChangelogGenerator.generateMarkdown(manifest, rootProject.projectDir, channelFilter = "stable")
    )
    rootProject.file("CHANGELOG_BETA.md").writeText(
      ChangelogGenerator.generateMarkdown(manifest, rootProject.projectDir, channelFilter = "beta")
    )
    logger.lifecycle("Generated CHANGELOG.md, CHANGELOG_STABLE.md, and CHANGELOG_BETA.md.")
  }
}
