package app.opaw.services

import android.content.Context
import app.opaw.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** The pet-avatar Edge Function (supabase/functions/pet-avatar), which builds 3D pets from one photo. */
internal val avatarBase = BuildConfig.SUPABASE_HOST.trim().let { host ->
    if (BuildConfig.PET_AVATARS && host.isNotEmpty()) "https://$host/functions/v1/pet-avatar" else ""
}
internal val hostedAvatars = avatarBase.isNotEmpty()

/** Debug builds carry a finished 3D pet (assets/pet-view/demo.glb) to try in the room for free. */
internal val avatarDemo = BuildConfig.DEBUG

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
            // A status call can run a build step (a vision model, about 20 seconds) before it answers.
            connection.readTimeout = 60000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("apikey", BuildConfig.SUPABASE_ANON_KEY.trim())
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", if (method == "PUT") "image/png" else "application/json")
                connection.outputStream.use { it.write(body) }
            }
            if (connection.responseCode !in 200..299) {
                val error = connection.errorStream?.bufferedReader()?.use { it.readText() }
                throw PackException(runCatching { JSONObject(error.orEmpty()).getJSONObject("error").getString("message") }
                    .getOrDefault("Couldn’t reach the 3D pet service. Try again."))
            }
            connection.inputStream.use { it.readBytes() }
        } finally { connection.disconnect() }
    }
}

/**
 * The finished 3D pet's model on this phone, downloaded once per build. A new build (a new
 * job id) gets a new file, and older ones for the same dog are removed.
 */
internal suspend fun PackService.avatarModel(context: Context, owner: String, dog: String, job: String): File {
    require(dog.matches(Regex("[a-zA-Z0-9_-]{1,100}")))
    val dir = File(File(context.filesDir, "pet-avatars"), dog)
    val name = "${job.filter { it.isLetterOrDigit() || it == '-' }}.glb"
    val file = File(dir, name)
    if (file.length() > 0) return file
    val bytes = avatarRequest(owner, dog, "/model")
    return withContext(Dispatchers.IO) {
        dir.mkdirs()
        dir.listFiles { f -> f.name != name }?.forEach { it.delete() }
        val partial = File(dir, "$name.part")
        partial.writeBytes(bytes)
        partial.renameTo(file)
        file
    }
}
