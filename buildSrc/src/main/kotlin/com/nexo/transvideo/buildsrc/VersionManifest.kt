package com.nexo.transvideo.buildsrc

import java.io.File

data class ChannelVersionInfo(
    val channel: String,
    val versionName: String,
    val versionCode: Int,
    val status: String,
    val releasedAt: String,
    val tag: String,
    val commitSha: String,
    val releaseNotes: String,
    val baseStableVersionCode: Int? = null,
)

data class ChangelogEntry(
    val channel: String,
    val versionName: String,
    val versionCode: Int,
    val date: String,
    val tag: String,
    val notes: List<String>,
)

data class VersionManifest(
    val schemaVersion: Int,
    val activeChannel: String,
    val minSupportedVersionCode: Int,
    val stable: ChannelVersionInfo,
    val beta: ChannelVersionInfo,
    val changelog: List<ChangelogEntry>,
) {
    fun resolveChannel(requestedChannel: String?): ChannelVersionInfo {
        val effective = (requestedChannel?.takeIf { it.isNotBlank() } ?: activeChannel).lowercase()
        return when (effective) {
            "stable" -> stable
            "beta" -> beta
            else -> throw IllegalArgumentException("Unsupported release channel: '$effective'. Expected 'stable' or 'beta'.")
        }
    }

    companion object {
        fun load(file: File): VersionManifest {
            require(file.exists()) { "Missing version manifest at ${file.absolutePath}" }
            return parse(file.readText(Charsets.UTF_8))
        }

        fun parse(jsonText: String): VersionManifest {
            val root = SimpleJson.parseObject(jsonText)
            val schemaVersion = (root["schemaVersion"] as? Number)?.toInt() ?: 1
            val activeChannel = (root["activeChannel"] as? String)?.lowercase()
                ?: throw IllegalArgumentException("Missing activeChannel in version.json")
            val minSupported = (root["minSupportedVersionCode"] as? Number)?.toInt() ?: 1

            val stableObj = asMap(root["stable"], "stable")
            val betaObj = asMap(root["beta"], "beta")

            val stable = parseChannel("stable", stableObj)
            val beta = parseChannel("beta", betaObj)

            @Suppress("UNCHECKED_CAST")
            val rawChangelog = root["changelog"] as? List<Map<String, Any?>> ?: emptyList()
            val changelog = rawChangelog.map { item ->
                @Suppress("UNCHECKED_CAST")
                val notes = (item["notes"] as? List<Any?>)?.mapNotNull { it?.toString() } ?: emptyList()
                ChangelogEntry(
                    channel = (item["channel"] as? String)?.lowercase() ?: "stable",
                    versionName = (item["versionName"] as? String).orEmpty(),
                    versionCode = (item["versionCode"] as? Number)?.toInt() ?: 0,
                    date = (item["date"] as? String).orEmpty(),
                    tag = (item["tag"] as? String).orEmpty(),
                    notes = notes,
                )
            }

            return VersionManifest(
                schemaVersion = schemaVersion,
                activeChannel = activeChannel,
                minSupportedVersionCode = minSupported,
                stable = stable,
                beta = beta,
                changelog = changelog,
            )
        }

        private fun parseChannel(channel: String, map: Map<String, Any?>): ChannelVersionInfo {
            val versionName = (map["versionName"] as? String)?.trim().orEmpty()
            val versionCode = (map["versionCode"] as? Number)?.toInt() ?: 0
            require(versionName.isNotEmpty()) { "$channel.versionName must not be blank" }
            require(versionCode > 0) { "$channel.versionCode must be > 0" }
            return ChannelVersionInfo(
                channel = channel,
                versionName = versionName,
                versionCode = versionCode,
                status = (map["status"] as? String)?.lowercase() ?: "draft",
                releasedAt = (map["releasedAt"] as? String).orEmpty(),
                tag = (map["tag"] as? String).orEmpty(),
                commitSha = (map["commitSha"] as? String).orEmpty(),
                releaseNotes = (map["releaseNotes"] as? String).orEmpty(),
                baseStableVersionCode = (map["baseStableVersionCode"] as? Number)?.toInt(),
            )
        }

        @Suppress("UNCHECKED_CAST")
        private fun asMap(value: Any?, key: String): Map<String, Any?> =
            value as? Map<String, Any?> ?: throw IllegalArgumentException("Missing object '$key' in version.json")
    }
}
