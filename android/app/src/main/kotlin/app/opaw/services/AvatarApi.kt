package app.opaw.services

import app.opaw.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal val avatarBase = BuildConfig.OPAW_AVATAR_URL.trimEnd('/')
internal val hostedAvatars = avatarBase.isNotEmpty()

internal val localAvatarDemo = BuildConfig.DEBUG && avatarBase == "https://192.168.1.5:8443"

internal suspend fun PackService.avatarRequest(
    owner: String, dog: String, suffix: String = "", method: String = "GET", body: ByteArray? = null,
): ByteArray {
    val token = avatarToken(owner)
    return withContext(Dispatchers.IO) {
        require(avatarBase.startsWith("https://") && dog.matches(Regex("[a-zA-Z0-9_-]{1,100}")))
        val connection = URL("$avatarBase/pets/$dog$suffix").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = method
            connection.connectTimeout = 15000
            connection.readTimeout = 45000
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", if (method == "PUT") "image/png" else "application/json")
                connection.outputStream.use { it.write(body) }
            }
            if (connection.responseCode !in 200..299) {
                val error = connection.errorStream?.bufferedReader()?.use { it.readText() }
                throw PackException(runCatching { JSONObject(error.orEmpty()).getJSONObject("error").getString("message") }
                    .getOrDefault("Couldn’t reach the avatar service. Try again."))
            }
            connection.inputStream.use { it.readBytes() }
        } finally { connection.disconnect() }
    }
}
