package com.nuvio.tv.core.cast

import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class CastReceiverServer(
    port: Int = 0,
    private val coordinator: TvCastCoordinator,
    private val onBringToFront: () -> Unit,
) : NanoHTTPD("0.0.0.0", port) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override fun serve(session: IHTTPSession): Response {
        val expectedHash = coordinator.currentAccountHash()
            ?: return jsonResponse(Response.Status.FORBIDDEN, """{"error":"TV not signed in"}""")

        val providedHash = session.headers["x-nuvio-account-hash"]?.trim()
        if (providedHash.isNullOrEmpty() || !providedHash.equals(expectedHash, ignoreCase = true)) {
            return jsonResponse(Response.Status.FORBIDDEN, """{"error":"Account mismatch"}""")
        }

        val uri = session.uri?.trimEnd('/').orEmpty().ifEmpty { "/" }
        return when {
            session.method == Method.GET && uri == "/status" -> {
                jsonResponse(Response.Status.OK, json.encodeToString(coordinator.getStatus()))
            }

            session.method == Method.POST && uri == "/play" -> {
                val body = readBody(session)
                val request = runCatching {
                    json.decodeFromString<CastPlayRequest>(body)
                }.onFailure { error ->
                    android.util.Log.e("TvCast", "Failed to decode /play payload: ${error.message}")
                }.getOrNull() ?: return jsonResponse(
                    Response.Status.BAD_REQUEST,
                    """{"error":"Invalid play payload"}""",
                )
                android.util.Log.i(
                    "TvCast",
                    "POST /play received: title=${request.title}, contentId=${request.contentId}, videoId=${request.videoId}, hasStreamUrl=${!request.streamUrl.isNullOrBlank()}"
                )
                coordinator.submitPlayRequest(request)
                onBringToFront()
                jsonResponse(Response.Status.OK, """{"ok":true}""")
            }

            session.method == Method.POST && uri == "/control" -> {
                val body = readBody(session)
                val request = runCatching {
                    json.decodeFromString<CastControlRequest>(body)
                }.getOrNull() ?: return jsonResponse(
                    Response.Status.BAD_REQUEST,
                    """{"error":"Invalid control payload"}""",
                )
                val status = coordinator.handleControl(request)
                jsonResponse(Response.Status.OK, json.encodeToString(status))
            }

            else -> jsonResponse(Response.Status.NOT_FOUND, """{"error":"Not found"}""")
        }
    }

    private fun readBody(session: IHTTPSession): String {
        val files = HashMap<String, String>()
        runCatching { session.parseBody(files) }
        return files["postData"].orEmpty()
    }

    private fun jsonResponse(status: Response.Status, body: String): Response =
        newFixedLengthResponse(status, "application/json", body)
}
