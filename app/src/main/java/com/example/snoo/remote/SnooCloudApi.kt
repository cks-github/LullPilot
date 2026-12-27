package com.example.snoo.remote

import com.example.snoo.model.AwsIoTConfig
import com.example.snoo.model.RealtimeAuthBundle
import com.example.snoo.model.SnooCredentials
import com.example.snoo.model.SnooDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

interface SnooCloudApi {
    suspend fun authorize(email: String, password: String): SnooCredentials
    suspend fun refreshSession(current: SnooCredentials): SnooCredentials
    suspend fun getDevices(credentials: SnooCredentials): List<SnooDevice>
    suspend fun authorizeRealtime(credentials: SnooCredentials): RealtimeAuthBundle
}

/**
 * Native Kotlin implementation of Happiest Baby SNOO cloud authentication,
 * device discovery, and real-time token authorization matching `python-snoo`.
 *
 * Security boundaries:
 * - Enforces HTTPS-only requests against a strict host allowlist.
 * - Never logs passwords, tokens, or Authorization headers.
 */
class HttpSnooCloudApi(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) : SnooCloudApi {

    override suspend fun authorize(email: String, password: String): SnooCredentials =
        withContext(Dispatchers.IO) {
            val cleanEmail = email.trim()
            if (cleanEmail.isBlank() || password.isEmpty()) {
                throw SnooAuthException("Email and password are required.")
            }

            // Primary flow: AWS Cognito USER_PASSWORD_AUTH (used by Happiest Baby app & python-snoo)
            val cognitoPayload = JSONObject().apply {
                put("AuthFlow", "USER_PASSWORD_AUTH")
                put("ClientId", COGNITO_CLIENT_ID)
                put(
                    "AuthParameters",
                    JSONObject().apply {
                        put("USERNAME", cleanEmail)
                        put("PASSWORD", password)
                    },
                )
            }

            val cognitoBody = cognitoPayload.toString()
                .toByteArray(StandardCharsets.UTF_8)
                .toRequestBody(MEDIA_TYPE_AMZ_JSON)

            val cognitoRequest = Request.Builder()
                .url(verifiedUrl(COGNITO_ENDPOINT))
                .post(cognitoBody)
                .header("X-Amz-Target", "AWSCognitoIdentityProviderService.InitiateAuth")
                .header("Accept", "application/json")
                .header("User-Agent", MOBILE_USER_AGENT)
                .build()

            try {
                httpClient.newCall(cognitoRequest).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        return@withContext parseCognitoAuthResponse(
                            email = cleanEmail,
                            password = password,
                            existingRefreshToken = null,
                            rawBody = rawBody,
                        )
                    }

                    val cognitoError = parseErrorDetail(rawBody)
                    if (cognitoError.type.contains("NotAuthorized", ignoreCase = true) ||
                        cognitoError.type.contains("UserNotFound", ignoreCase = true) ||
                        cognitoError.message.contains("Incorrect username or password", ignoreCase = true)
                    ) {
                        throw SnooAuthException(
                            "Incorrect SNOO email or password. Please verify your Happiest Baby account credentials.",
                        )
                    }
                    if (cognitoError.type.contains("TooManyRequests", ignoreCase = true) ||
                        response.code == 429
                    ) {
                        throw SnooAuthException(
                            "Too many sign-in attempts. Please wait a minute and try again.",
                            requiresReauth = false,
                        )
                    }
                    if (cognitoError.type.contains("UserNotConfirmed", ignoreCase = true)) {
                        throw SnooAuthException(
                            "Your Happiest Baby account email is not confirmed yet.",
                        )
                    }

                    // Fallback to legacy Happiest Baby login route if Cognito client/flow changes
                    return@withContext authorizeLegacyFallback(
                        email = cleanEmail,
                        password = password,
                        priorCognitoError = cognitoError,
                        priorStatusCode = response.code,
                    )
                }
            } catch (e: SnooException) {
                throw e
            } catch (e: IOException) {
                throw SnooNetworkException(
                    "Unable to reach Happiest Baby authentication servers. Check your internet connection.",
                    cause = e,
                )
            }
        }

    private fun authorizeLegacyFallback(
        email: String,
        password: String,
        priorCognitoError: ErrorDetail,
        priorStatusCode: Int,
    ): SnooCredentials {
        val payload = JSONObject().apply {
            put("username", email)
            put("password", password)
        }
        val legacyBody = payload.toString()
            .toByteArray(StandardCharsets.UTF_8)
            .toRequestBody(MEDIA_TYPE_JSON)

        val request = Request.Builder()
            .url(verifiedUrl("$LEGACY_HB_BASE_URL/us/v2/login"))
            .post(legacyBody)
            .header("Accept", "application/json")
            .header("User-Agent", MOBILE_USER_AGENT)
            .build()

        httpClient.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (response.isSuccessful) {
                val json = JSONObject(rawBody)
                val accessToken = json.optString("access_token").takeIf { it.isNotBlank() }
                    ?: json.optString("accessToken").takeIf { it.isNotBlank() }
                val idToken = json.optString("id_token").takeIf { it.isNotBlank() }
                    ?: json.optString("idToken").takeIf { it.isNotBlank() }
                val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }
                    ?: json.optString("refreshToken").takeIf { it.isNotBlank() }
                val expiresIn = json.optLong("expires_in", json.optLong("expiresIn", 3600L))
                if (accessToken == null && idToken == null) {
                    throw SnooAuthException("Authentication succeeded without returning an access token.")
                }
                return SnooCredentials(
                    email = email,
                    password = password,
                    accessToken = accessToken,
                    idToken = idToken,
                    refreshToken = refreshToken,
                    expiresAtEpochMs = System.currentTimeMillis() + expiresIn * 1000L,
                )
            }
            if (response.code == 401 || response.code == 403) {
                throw SnooAuthException(
                    "Incorrect SNOO email or password. Please check your Happiest Baby credentials.",
                )
            }

            val cognitoDetail = listOf(priorCognitoError.type, priorCognitoError.message)
                .filter { it.isNotBlank() }
                .joinToString(": ")
            val reason = if (cognitoDetail.isNotBlank()) {
                "Sign-in failed ($cognitoDetail)."
            } else {
                "Sign-in failed (Cognito HTTP $priorStatusCode, fallback HTTP ${response.code})."
            }
            throw SnooAuthException(reason)
        }
    }

    override suspend fun refreshSession(current: SnooCredentials): SnooCredentials =
        withContext(Dispatchers.IO) {
            val refreshToken = current.refreshToken?.takeIf { it.isNotBlank() }
                ?: return@withContext authorize(current.email, current.password)

            val payload = JSONObject().apply {
                put("AuthFlow", "REFRESH_TOKEN_AUTH")
                put("ClientId", COGNITO_CLIENT_ID)
                put(
                    "AuthParameters",
                    JSONObject().apply {
                        put("REFRESH_TOKEN", refreshToken)
                    },
                )
            }
            val body = payload.toString()
                .toByteArray(StandardCharsets.UTF_8)
                .toRequestBody(MEDIA_TYPE_AMZ_JSON)

            val request = Request.Builder()
                .url(verifiedUrl(COGNITO_ENDPOINT))
                .post(body)
                .header("X-Amz-Target", "AWSCognitoIdentityProviderService.InitiateAuth")
                .header("Accept", "application/json")
                .header("User-Agent", MOBILE_USER_AGENT)
                .build()

            try {
                httpClient.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        return@withContext parseCognitoAuthResponse(
                            email = current.email,
                            password = current.password,
                            existingRefreshToken = refreshToken,
                            rawBody = rawBody,
                        )
                    }
                }
            } catch (_: IOException) {
                // Fall through to full re-auth or surface network error
            }

            authorize(current.email, current.password)
        }

    override suspend fun getDevices(credentials: SnooCredentials): List<SnooDevice> =
        withContext(Dispatchers.IO) {
            val candidateTokens = candidateBearerTokens(credentials)
            if (candidateTokens.isEmpty()) {
                throw SnooAuthException("Missing session token. Please sign in again.")
            }

            var sawAuthFailure = false
            var lastHttpCode: Int? = null

            for (url in DEVICE_ENDPOINTS) {
                val checkedUrl = verifiedUrl(url)
                for (token in candidateTokens) {
                    val request = Request.Builder()
                        .url(checkedUrl)
                        .get()
                        .header("Authorization", "Bearer $token")
                        .header("Accept", "application/json")
                        .header("Accept-Language", "US")
                        .header("User-Agent", MOBILE_USER_AGENT)
                        .build()

                    try {
                        httpClient.newCall(request).execute().use { response ->
                            val rawBody = response.body?.string().orEmpty()
                            if (response.isSuccessful) {
                                val devices = parseDevicesPayload(rawBody)
                                if (devices.isNotEmpty()) {
                                    return@withContext devices
                                }
                                // Valid 200 with empty list: keep checking only if another endpoint has data,
                                // or fall back to pubnub/authorize below.
                                lastHttpCode = response.code
                                return@use
                            }
                            lastHttpCode = response.code
                            if (response.code == 401 || response.code == 403) {
                                sawAuthFailure = true
                                // Try alternate token (accessToken vs idToken) on same URL
                            } else if (response.code == 404) {
                                // Endpoint path not mounted on this host/version; move to next candidate URL
                                break
                            }
                        }
                    } catch (e: IOException) {
                        throw SnooNetworkException(
                            "Network error while fetching connected SNOO devices.",
                            cause = e,
                        )
                    }
                }
            }

            // Fallback: Happiest Baby's /us/me/v10/pubnub/authorize also returns `snoo.serialNumbers`
            try {
                val realtimeAuth = authorizeRealtime(credentials)
                if (realtimeAuth.serialNumbers.isNotEmpty()) {
                    return@withContext realtimeAuth.serialNumbers.map { serial ->
                        SnooDevice(
                            serialNumber = serial,
                            name = "SNOO ${serial.takeLast(4)}",
                        )
                    }
                }
                // Authenticated cleanly against pubnub/authorize, just zero paired bassinets
                return@withContext emptyList()
            } catch (e: SnooAuthException) {
                throw e
            } catch (_: SnooException) {
                // Fall through to report original error below
            }

            if (sawAuthFailure) {
                throw SnooAuthException(
                    "Your SNOO session was rejected while loading devices. Please sign in again.",
                )
            }
            if (lastHttpCode == 200) {
                return@withContext emptyList()
            }
            throw SnooNetworkException(
                "Could not load SNOO devices from Happiest Baby cloud (HTTP ${lastHttpCode ?: "unknown"}).",
            )
        }

    override suspend fun authorizeRealtime(credentials: SnooCredentials): RealtimeAuthBundle =
        withContext(Dispatchers.IO) {
            val candidateTokens = candidateBearerTokens(credentials)
            if (candidateTokens.isEmpty()) {
                throw SnooAuthException("Missing session token while authorizing live stream.")
            }

            val bodyJson = JSONObject().apply {
                put("advertiserId", "")
                put("appVersion", "1.8.7")
                put("device", "panther")
                put("deviceHasGSM", true)
                put("locale", "en")
                put("os", "Android")
                put("osVersion", "14")
                put("platform", "Android")
                put("timeZone", "America/New_York")
                put("userCountry", "US")
                put("vendorId", "eyqurgwYQSqmnExnzyiLO5")
            }
            val bodyBytes = bodyJson.toString().toByteArray(StandardCharsets.UTF_8)

            var lastCode: Int? = null
            var sawAuthError = false

            for (url in REALTIME_AUTH_ENDPOINTS) {
                val checkedUrl = verifiedUrl(url)
                for (token in candidateTokens) {
                    val request = Request.Builder()
                        .url(checkedUrl)
                        .post(bodyBytes.toRequestBody(MEDIA_TYPE_JSON))
                        .header("Authorization", "Bearer $token")
                        .header("Accept", "application/json")
                        .header("Accept-Language", "US")
                        .header("User-Agent", MOBILE_USER_AGENT)
                        .build()

                    try {
                        httpClient.newCall(request).execute().use { response ->
                            val rawBody = response.body?.string().orEmpty()
                            if (response.isSuccessful) {
                                return@withContext parseRealtimeAuthPayload(rawBody)
                            }
                            lastCode = response.code
                            if (response.code == 401 || response.code == 403) {
                                sawAuthError = true
                            } else if (response.code == 404) {
                                break
                            }
                        }
                    } catch (e: IOException) {
                        throw SnooNetworkException(
                            "Network error while authorizing live bassinet stream.",
                            cause = e,
                        )
                    }
                }
            }

            if (sawAuthError) {
                throw SnooAuthException(
                    "Session expired while authorizing live bassinet stream.",
                )
            }
            throw SnooNetworkException(
                "Unable to authorize real-time bassinet connection (HTTP ${lastCode ?: "unknown"}).",
            )
        }

    private fun candidateBearerTokens(credentials: SnooCredentials): List<String> {
        // Happiest Baby /hds/me/v11/devices and /us/me/v10/pubnub/authorize authenticate with Cognito IdToken
        return listOfNotNull(
            credentials.idToken?.takeIf { it.isNotBlank() },
            credentials.accessToken?.takeIf { it.isNotBlank() },
        ).distinct()
    }

    internal fun parseCognitoAuthResponse(
        email: String,
        password: String,
        existingRefreshToken: String?,
        rawBody: String,
    ): SnooCredentials {
        val root = JSONObject(rawBody)
        val result = root.optJSONObject("AuthenticationResult")
            ?: throw SnooAuthException("Unexpected authentication response from Happiest Baby.")
        val accessToken = result.optString("AccessToken").takeIf { it.isNotBlank() }
        val idToken = result.optString("IdToken").takeIf { it.isNotBlank() }
        val refreshToken = result.optString("RefreshToken").takeIf { it.isNotBlank() }
            ?: existingRefreshToken
        val expiresIn = result.optLong("ExpiresIn", 3600L).coerceAtLeast(60L)
        if (accessToken == null && idToken == null) {
            throw SnooAuthException("Authentication did not include an active session token.")
        }
        return SnooCredentials(
            email = email,
            password = password,
            accessToken = accessToken,
            idToken = idToken,
            refreshToken = refreshToken,
            expiresAtEpochMs = System.currentTimeMillis() + expiresIn * 1000L,
        )
    }

    internal fun parseDevicesPayload(rawBody: String): List<SnooDevice> {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return emptyList()

        val jsonArray: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                obj.optJSONArray("snoo")
                    ?: obj.optJSONArray("devices")
                    ?: obj.optJSONArray("items")
                    ?: JSONArray()
            }
            else -> JSONArray()
        }

        val devices = mutableListOf<SnooDevice>()
        for (i in 0 until jsonArray.length()) {
            val item = jsonArray.optJSONObject(i) ?: continue
            val serial = item.optString("serialNumber").takeIf { it.isNotBlank() }
                ?: item.optString("serial_number").takeIf { it.isNotBlank() }
                ?: item.optString("serial").takeIf { it.isNotBlank() }
                ?: continue
            val rawName = item.optString("name").takeIf { it.isNotBlank() }
                ?: item.optString("babyName").takeIf { it.isNotBlank() }
                ?: item.optString("deviceName").takeIf { it.isNotBlank() }
                ?: "SNOO ${serial.takeLast(4)}"
            val firmware = item.optString("firmwareVersion").takeIf { it.isNotBlank() }
                ?: item.optString("firmware").takeIf { it.isNotBlank() }
            val serviceStatus = item.optString("serviceStatus").takeIf { it.isNotBlank() }
                ?: item.optString("status").takeIf { it.isNotBlank() }

            val awsIoTObj = item.optJSONObject("awsIoT")
                ?: item.optJSONObject("aws_iot")
                ?: item.optJSONObject("awsIot")
            val clientEndpoint = awsIoTObj?.optString("clientEndpoint")?.takeIf { it.isNotBlank() }
                ?: awsIoTObj?.optString("client_endpoint")?.takeIf { it.isNotBlank() }
                ?: awsIoTObj?.optString("endpoint")?.takeIf { it.isNotBlank() }
            val thingName = awsIoTObj?.optString("thingName")?.takeIf { it.isNotBlank() }
                ?: awsIoTObj?.optString("thing_name")?.takeIf { it.isNotBlank() }
            val awsIoT = if (clientEndpoint != null && thingName != null) {
                AwsIoTConfig(
                    clientEndpoint = clientEndpoint.trim(),
                    thingName = thingName.trim(),
                )
            } else {
                null
            }

            devices.add(
                SnooDevice(
                    serialNumber = serial.trim(),
                    name = rawName.trim(),
                    firmwareVersion = firmware,
                    serviceStatus = serviceStatus,
                    awsIoT = awsIoT,
                ),
            )
        }
        return devices
    }

    internal fun parseRealtimeAuthPayload(rawBody: String): RealtimeAuthBundle {
        val root = JSONObject(rawBody)
        val snooObj = root.optJSONObject("snoo") ?: root
        val token = snooObj.optString("token").takeIf { it.isNotBlank() }
            ?: root.optString("token").takeIf { it.isNotBlank() }
            ?: throw SnooNetworkException("Real-time authorization did not return a stream token.")

        val serialsArray = snooObj.optJSONArray("serialNumbers")
            ?: root.optJSONArray("serialNumbers")
            ?: JSONArray()
        val serials = buildList {
            for (i in 0 until serialsArray.length()) {
                serialsArray.optString(i).takeIf { it.isNotBlank() }?.let(::add)
            }
        }

        val expiresIn = root.optLong("expiresIn", snooObj.optLong("expiresIn", 10_800L))
            .coerceAtLeast(120L)
        val publishKey = snooObj.optString("publishKey").takeIf { it.isNotBlank() }
            ?: root.optString("publishKey").takeIf { it.isNotBlank() }
            ?: DEFAULT_PUBNUB_PUB_KEY
        val subscribeKey = snooObj.optString("subscribeKey").takeIf { it.isNotBlank() }
            ?: root.optString("subscribeKey").takeIf { it.isNotBlank() }
            ?: DEFAULT_PUBNUB_SUB_KEY
        val mqttHost = snooObj.optString("mqttHost").takeIf { it.isNotBlank() }
            ?: root.optString("mqttHost").takeIf { it.isNotBlank() }

        return RealtimeAuthBundle(
            token = token,
            serialNumbers = serials,
            expiresAtEpochMs = System.currentTimeMillis() + expiresIn * 1000L,
            publishKey = publishKey,
            subscribeKey = subscribeKey,
            mqttHost = mqttHost,
        )
    }

    internal data class ErrorDetail(val type: String, val message: String)

    internal fun parseErrorDetail(rawBody: String): ErrorDetail {
        return try {
            val json = JSONObject(rawBody)
            val type = json.optString("__type")
                .ifBlank { json.optString("code") }
                .ifBlank { json.optString("error") }
            val message = json.optString("message")
                .ifBlank { json.optString("Message") }
                .ifBlank { json.optString("error_description") }
            ErrorDetail(type = type, message = message)
        } catch (_: Exception) {
            ErrorDetail("", "")
        }
    }

    private fun verifiedUrl(rawUrl: String): String {
        val parsed = rawUrl.toHttpUrlOrNull()
            ?: throw SnooNetworkException("Invalid cloud endpoint URL.")
        if (parsed.scheme != "https" || parsed.host !in ALLOWED_HOSTS) {
            throw SnooNetworkException("Blocked request to untrusted host.")
        }
        return parsed.toString()
    }

    companion object {
        const val COGNITO_ENDPOINT = "https://cognito-idp.us-east-1.amazonaws.com/"
        const val COGNITO_CLIENT_ID = "6kqofhc8hm394ielqdkvli0oea"
        const val HB_BASE_URL = "https://api-us-east-1-prod.happiestbaby.com"
        const val LEGACY_HB_BASE_URL = "https://snoo-api.happiestbaby.com"
        const val PUBNUB_BASE_URL = "https://happiestbaby.pubnubapi.com"
        const val MOBILE_USER_AGENT = "okhttp/4.12.0"

        val DEVICE_ENDPOINTS = listOf(
            "$HB_BASE_URL/hds/me/v11/devices",
            "$HB_BASE_URL/ds/me/v10/devices",
            "$HB_BASE_URL/us/me/v10/devices",
            "$LEGACY_HB_BASE_URL/ds/me/devices",
            "$HB_BASE_URL/ds/me/devices",
        )

        val REALTIME_AUTH_ENDPOINTS = listOf(
            "$HB_BASE_URL/us/me/v10/pubnub/authorize",
            "$LEGACY_HB_BASE_URL/us/me/v10/pubnub/authorize",
        )

        const val DEFAULT_PUBNUB_PUB_KEY = "pub-c-699074b0-7664-4be2-abf8-dcbb9b6cd2bf"
        const val DEFAULT_PUBNUB_SUB_KEY = "sub-c-97bade2a-483d-11e6-8b3b-02ee2ddab7fe"

        val ALLOWED_HOSTS = setOf(
            "cognito-idp.us-east-1.amazonaws.com",
            "api-us-east-1-prod.happiestbaby.com",
            "snoo-api.happiestbaby.com",
            "happiestbaby.pubnubapi.com",
            "ps.pndsn.com",
        )

        private val HOST_LABEL_REGEX = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")

        fun isTrustedAwsIoTHost(host: String): Boolean {
            val normalized = host.trim().lowercase()
            if (!HOST_LABEL_REGEX.matches(normalized)) return false
            return normalized.endsWith(".amazonaws.com") ||
                normalized.endsWith(".happiestbaby.com")
        }

        private val MEDIA_TYPE_JSON = "application/json; charset=UTF-8".toMediaType()
        private val MEDIA_TYPE_AMZ_JSON = "application/x-amz-json-1.1".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
