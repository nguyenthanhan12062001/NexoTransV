import com.nexo.transvideo.buildsrc.ChangelogGenerator
import com.nexo.transvideo.buildsrc.GitVersionValidator
import com.nexo.transvideo.buildsrc.VersionManifest
import com.nexo.transvideo.buildsrc.VersionValidationOptions
import org.gradle.api.logging.Logging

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
  val repoRootDir = layout.projectDirectory.asFile
  val manifestFile = layout.projectDirectory.file("version.json").asFile
  val channelProvider = providers.gradleProperty("releaseChannel")
  val allowPendingProvider = providers.gradleProperty("allowPendingTag").map { it.toBoolean() }
  val checkTagsProvider = providers.gradleProperty("checkTagsExist").map { it.toBoolean() }
  outputs.upToDateWhen { false }

  doLast {
    val result = GitVersionValidator.validate(
      repoRoot = repoRootDir,
      manifestFile = manifestFile,
      options = VersionValidationOptions(
        releaseChannel = channelProvider.orNull,
        allowPendingTag = allowPendingProvider.getOrElse(false),
        checkTagsExist = checkTagsProvider.getOrElse(true),
      ),
    )
    val logger = Logging.getLogger("validateVersionManifest")
    result.warnings.forEach { warning ->
      logger.warn("version.json warning: $warning")
    }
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
  val repoRootDir = layout.projectDirectory.asFile
  val manifestFile = layout.projectDirectory.file("version.json").asFile
  val changelogAllFile = layout.projectDirectory.file("CHANGELOG.md").asFile
  val changelogStableFile = layout.projectDirectory.file("CHANGELOG_STABLE.md").asFile
  val changelogBetaFile = layout.projectDirectory.file("CHANGELOG_BETA.md").asFile
  outputs.upToDateWhen { false }

  doLast {
    val manifest = VersionManifest.load(manifestFile)
    changelogAllFile.writeText(
      ChangelogGenerator.generateMarkdown(manifest, repoRootDir, channelFilter = null)
    )
    changelogStableFile.writeText(
      ChangelogGenerator.generateMarkdown(manifest, repoRootDir, channelFilter = "stable")
    )
    changelogBetaFile.writeText(
      ChangelogGenerator.generateMarkdown(manifest, repoRootDir, channelFilter = "beta")
    )
    Logging.getLogger("generateChangelog").lifecycle(
      "Generated CHANGELOG.md, CHANGELOG_STABLE.md, and CHANGELOG_BETA.md."
    )
  }
}
