package com.jaoafa.vcspeaker.handover

import com.jaoafa.vcspeaker.VCSpeaker
import com.jaoafa.vcspeaker.api.handover.HandoverServer
import com.jaoafa.vcspeaker.configs.EnvSpec
import com.jaoafa.vcspeaker.tools.VCSpeakerUserAgent
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.*

@Serializable
data class GitHubAsset(
    @SerialName("browser_download_url")
    val browserDownloadURL: String,
    @SerialName("content_type")
    val contentType: String,
    @SerialName("name")
    val name: String,
    /**
     * Size of the asset in bytes. Null if the size was not provided by the GitHub API response.
     */
    val size: Long? = null,
)

@Serializable
data class GitHubRelease(
    @SerialName("html_url")
    val htmlURL: String,
    @SerialName("tag_name")
    val tagName: String,
    @SerialName("assets")
    val assets: List<GitHubAsset>,
    val body: String
)

object Handover {
    private val logger = KotlinLogging.logger { }

    val serverIds = listOf(
        "apple",
        "banana",
        "orange",
        "grape",
        "strawberry",
        "pear",
        "peach",
        "cherry",
        "lemon",
        "blueberry"
    )

    private val client = HttpClient(CIO) {
        VCSpeakerUserAgent()

        install(ContentNegotiation) {
            json(Json {
                ignoreUnknownKeys = true
            })
        }

        install(HttpTimeout) {
            requestTimeoutMillis = 100000
        }
    }

    var prodUpdateInDevWarned = false

    private fun File.jarVersion(): String? = try {
        java.util.jar.JarFile(this).use { jar ->
            jar.manifest?.mainAttributes?.getValue("VCSpeaker-Version")
        }
    } catch (e: Exception) {
        logger.warn(e) { "Failed to read manifest from ${this.name}. Re-downloading will be triggered." }
        null
    }

    fun shouldContinueUpdate(nextVersion: String, bypassDevLock: Boolean = false): Boolean {
        // tagName ... v1.2.3
        // version ... 1.2.3
        if (nextVersion == VCSpeaker.version) { // up to date
            logger.info { "Already up-to-date. VCSpeaker v${nextVersion}" }
            return false
        } else if (VCSpeaker.isDev()) { // tags don't match, but VCSpeaker is in dev mode
            if (!bypassDevLock && !prodUpdateInDevWarned) { // no bypassDevLock, warn only once
                logger.warn { "Production Update Found. To simulate update process, use \"/update bypassdevlock\" (v${VCSpeaker.version} on local)" }

                prodUpdateInDevWarned = true
                return false
            } else if (!bypassDevLock) { // no bypassDevLock
                return false
            } else { // bypassDevLock
                logger.info { "Bypassing production update lock in dev mode..." }
                logger.info { "Updating to VCSpeaker v${nextVersion} (v${VCSpeaker.version} on local)" }
            }
        } else {
            logger.info { "Update found! VCSpeaker v${nextVersion} (v${VCSpeaker.version} on local)" }
        }

        return true
    }

    /**
     * GitHub Releases から最新のリリースを取得し、更新があればダウンロードします。
     * jar archive は ./updates に保存されます。
     *
     * @throws IllegalStateException GitHub Releases から jar archive が見つからなかった場合
     * @return ダウンロードした [File]; 更新がなければ null を返します。
     */
    suspend fun downloadUpdate(bypassDevLock: Boolean = false): File? {
        val repo = VCSpeaker.config[EnvSpec.updateRepo]
        val url = "https://api.github.com/repos/$repo/releases/latest"

        logger.info { "Checking update from $repo" }

        val response = client.get(url)
        val release = response.body<GitHubRelease>()

        val releaseVersion = release.tagName.removePrefix("v")

        val shouldContinue = shouldContinueUpdate(releaseVersion, bypassDevLock)
        if (!shouldContinue) return null

        val asset = release.assets.firstOrNull { it.contentType == "application/java-archive" }
            ?: throw IllegalStateException("No jar found in release ${release.tagName}")

        val jar = File("./updates/${asset.name}")

        if (jar.exists()) {
            val existingVersion = jar.jarVersion()
            val existingSize = jar.length()
            val expectedSize = asset.size

            val versionMatches = existingVersion == releaseVersion
            val sizeMatches = expectedSize == null || expectedSize == existingSize

            if (versionMatches && sizeMatches) {
                logger.info { "Found existing jar file: ${jar.absolutePath} (version=$existingVersion, size=${existingSize} bytes). Not downloading." }
                return jar
            }

            logger.warn { "Existing jar ${jar.name} is stale (version=${existingVersion ?: "unknown"}, size=${existingSize} bytes, expected version=$releaseVersion, expected size=$expectedSize). Re-downloading." }

            try {
                if (!jar.delete() && jar.exists()) {
                    logger.error {
                        "Failed to delete existing jar file: ${jar.absolutePath}. " +
                                "CanWrite=${jar.canWrite()}, Exists=${jar.exists()}, " +
                                "Readable=${jar.canRead()}, Executable=${jar.canExecute()}. " +
                                "Aborting update."
                    }
                    return null
                }
            } catch (e: Exception) {
                logger.error(e) {
                    "Exception occurred while deleting existing jar file: ${jar.absolutePath}. " +
                            "CanWrite=${jar.canWrite()}, Exists=${jar.exists()}, " +
                            "Readable=${jar.canRead()}, Executable=${jar.canExecute()}. " +
                            "Aborting update."
                }
                return null
            }
        }

        var lastProgressUpdate = System.currentTimeMillis()

        val jarResponse = client.get(asset.browserDownloadURL) {
            onDownload { bytesSentTotal, contentLength ->
                if (System.currentTimeMillis() - lastProgressUpdate < 1000) return@onDownload

                val percent = if (contentLength != null) {
                    ((bytesSentTotal.toDouble() / contentLength) * 100).toInt()
                } else {
                    0
                }

                lastProgressUpdate = System.currentTimeMillis()

                logger.info { "Downloading ${asset.name}. $bytesSentTotal/$contentLength bytes received ($percent%)" }
            }
        }

        if (!File("./updates").exists())
            File("./updates").mkdirs()

        jar.writeBytes(jarResponse.body())

        return jar
    }

    /**
     * Updates VCSpeaker using the given jar archive.
     * The jar is copied to the current working directory as `update-<version>.jar`.
     * Falls back to a timestamp-based name if the version cannot be read from the manifest.
     * Cleans up old `update-*.jar` files before copying to prevent accumulation.
     * After the update, a new process is launched and the current process exits.
     *
     * @param jar jar archive to update to
     */
    fun updateTo(jar: File) {
        logger.info { "Updating to ${jar.name}..." }

        // Copy to a version-based filename so that different versions get different filenames,
        // avoiding overwriting a running update jar during chain updates.
        // Falls back to a timestamp if the version cannot be read from the manifest.
        val rawVersion = jar.jarVersion() ?: System.currentTimeMillis().toString()

        // Use Path normalization to prevent path traversal via a malicious jar manifest.
        // Resolve the candidate path and verify it stays within the current directory.
        val baseDir = File(".").toPath().toAbsolutePath().normalize()
        val candidatePath = baseDir.resolve("update-$rawVersion.jar").normalize()
        val updateJarName = if (candidatePath.startsWith(baseDir) && candidatePath.parent == baseDir) {
            "update-$rawVersion.jar"
        } else {
            logger.warn { "Unsafe version string in manifest: '$rawVersion'. Falling back to timestamp-based name." }
            "update-${System.currentTimeMillis()}.jar"
        }

        // Copy first, then clean up old update-*.jar files.
        // Copying before deletion ensures no downtime window if the copy fails.
        val updateJar = jar.copyTo(File("./$updateJarName"), overwrite = true)

        // Delete old update-*.jar files (log a warning on failure, but continue)
        File(".").listFiles { f -> f.name.matches(Regex("update-.*\\.jar")) && f.name != updateJarName }
            ?.forEach { old ->
                if (!old.delete()) {
                    logger.warn { "Failed to delete old update jar: ${old.absolutePath}" }
                }
            }

        val handoverServer = HandoverServer(
            onReadyCalled = {
                VCSpeaker.removeShutdownHook()
                VCSpeaker.dataServer?.stopSuspend()
            },
            onServerReady = { server ->
                val preservedArgs = filterArgs(VCSpeaker.args)

                val command = buildList {
                    add("java")
                    add("-jar")
                    add(updateJar.absolutePath)
                    addAll(preservedArgs) // keep original CLI options (e.g., config path, store path, dev id)
                    add("--handover-stdin")
                }

                val process = ProcessBuilder(command)
                    .redirectOutput(File("./handover.log"))
                    .redirectError(File("./handover.log"))
                    .start()

                process.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write(server.getConnectionInfo().encode())
                    writer.newLine()
                    writer.flush()
                }

                logger.info { "Update launched." }
            }
        )
        runBlocking { VCSpeaker.handoverServer?.stopSuspend() }
        VCSpeaker.handoverServer = handoverServer
        handoverServer.start()
    }

    internal fun filterArgs(args: Array<String>): List<String> {
        val flags = setOf("--handover-stdin")
        val options = setOf("--update-api-port", "--wait-for", "--api-token")

        return args.filterIndexed { index, arg ->
            when {
                arg in flags -> false
                arg in options -> false
                index > 0 && args[index - 1] in options -> false
                else -> true
            }
        }
    }

    /**
     * autoUpdate が true の場合に、自動更新を初期化します。
     * 5 分ごとに更新をチェックし、更新があれば自動的に更新を行います。
     */
    fun initAutoUpdate() {
        if (!(VCSpeaker.options.autoUpdate ?: VCSpeaker.config[EnvSpec.autoUpdate])) {
            logger.info { "Automatic update is disabled. To turn it on, start VCSpeaker with --auto-update flag." }
            return
        }

        Timer().schedule(object : TimerTask() {
            override fun run() {
                try {
                    logger.info { "Auto update is enabled. Checking for updates..." }

                    val jar = runBlocking { downloadUpdate() }

                    if (jar != null) {
                        updateTo(jar)
                    } else {
                        logger.info { "Not updating." }
                    }
                } catch (e: Exception) {
                    logger.error(e) { "Failed to check for updates." }
                }
            }
        }, 0, 5 * 60 * 1000)
    }
}
