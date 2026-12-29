// Field names from clerk/clerk-android @2e96bde (MIT), read as documentation; no code copied.
package dev.terncode.connect

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** What the instance offers, from `GET /v1/environment`. Names only. */
class ClerkEnvironment(json: JsonObject) {
    private val attributes = json.obj("user_settings")?.obj("attributes").orEmpty().filterValues { (it as? JsonObject)?.flag("enabled") == true }
        .mapValues { it.value as JsonObject }

    /** Null when the answer does not say. */
    val nativeApi: Boolean? = json.obj("auth_config")?.obj("native_settings")?.flag("api_enabled")
    val firstFactors: List<String> = names(attributes.values.filter { it.flag("used_for_first_factor") == true }.flatMap { it.strings("first_factors") })
    val secondFactors: List<String> = names(attributes.values.filter { it.flag("used_for_second_factor") == true }.flatMap { it.strings("second_factors") })
    val attributeNames: List<String> = names(attributes.keys)
    val social: List<String> = names(json.obj("user_settings")?.obj("social").orEmpty().filterValues { (it as? JsonObject)?.flag("enabled") == true }.keys)
    val minimumVersionRules: Int = json.obj("native_app_settings")?.obj("minimum_supported_version")?.list("android")?.size ?: 0
    val captchaAtSignUp: Boolean? = json.obj("user_settings")?.obj("sign_up")?.flag("captcha_enabled")

    /** The first field without which [usable] means nothing, or null. Missing is not the same as not offered. */
    val missing: String? = when {
        json.obj("user_settings") == null -> "user_settings"
        json.obj("user_settings")?.obj("attributes") == null -> "attributes"
        attributes.values.any { it.flag("used_for_first_factor") == null } -> "used_for_first_factor"
        attributes.values.any { it.flag("used_for_first_factor") == true && "first_factors" !in it } -> "first_factors"
        else -> null
    }

    /** Methods this client can use. Everything else needs a redirect or T3's own app (plan 4.4.4). */
    val usable: List<String> = firstFactors.filter { it in SignIn.FIRST_FACTORS }

    private fun names(raw: Collection<String>) = raw.map { SafeName.code(it)!! }.distinct().sorted()
}

class ClerkFactor(json: JsonObject) {
    val strategy: String = json.string("strategy").orEmpty()
    val emailAddressId: String? = json.string("email_address_id")
}

/** A sign-in attempt and the only question that matters: what is required next. */
class SignIn(json: JsonObject) {
    val id: String = json.string("id")?.takeIf(ID::matches) ?: throw ConnectFailure("sign-in", null, "unexpected_answer", "sign_in_id")
    val status: String = json.string("status").orEmpty()
    private val first = factors(json, "supported_first_factors")
    private val second = factors(json, "supported_second_factors")
    private val sessionId = json.string("created_session_id")?.takeIf(ID::matches)

    sealed interface Next {
        class First(val factors: List<ClerkFactor>) : Next

        /** A second factor, or ([newDevice]) the check Clerk calls client trust. */
        class Second(val factors: List<ClerkFactor>, val newDevice: Boolean) : Next
        class Complete(val sessionId: String) : Next
    }

    /** Anything that is not known by name ends the attempt and says so. */
    fun next(): Next = when (status) {
        "complete" -> Next.Complete(sessionId ?: throw ConnectFailure("sign-in", null, "unexpected_answer", "session_id"))
        "needs_first_factor" -> Next.First(usable(first, FIRST_FACTORS))
        "needs_second_factor" -> Next.Second(usable(second, SECOND_FACTORS), newDevice = false)
        "needs_client_trust" -> Next.Second(usable(second, SECOND_FACTORS), newDevice = true)
        else -> throw ConnectFailure("sign-in", null, "unsupported_step", SafeName.code(status))
    }

    private fun factors(json: JsonObject, key: String) = (json[key] as? JsonArray)?.filterIsInstance<JsonObject>()?.map(::ClerkFactor)

    private fun usable(listed: List<ClerkFactor>?, known: Set<String>): List<ClerkFactor> {
        val factors = listed ?: throw ConnectFailure("sign-in", null, ConnectFailure.INCOMPLETE, SafeName.code("${status}_factors_missing"))
        return factors.filter { it.strategy in known && (it.strategy != "email_code" || it.emailAddressId != null) }.ifEmpty {
            if (factors.any { it.strategy == "email_code" || it.strategy.isEmpty() })
                throw ConnectFailure("sign-in", null, ConnectFailure.INCOMPLETE, SafeName.code("${status}_factor_field_missing"))
            val offered = factors.map { SafeName.code(it.strategy) }.distinct().joinToString("_or_").ifEmpty { "none" }
            throw ConnectFailure("sign-in", null, "no_usable_method", SafeName.code("${status}_$offered"))
        }
    }

    companion object {
        val FIRST_FACTORS = setOf("email_code", "password")
        val SECOND_FACTORS = setOf("totp", "backup_code", "email_code")
        internal val ID = Regex("[A-Za-z0-9_]{1,100}")
    }
}

/** Reads a JWT without verifying it: for showing names and lifetimes, never for a decision about trust. */
class JwtPeek(token: Secret) {
    private val claims: JsonObject = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(String(base64UrlDecode(token.reveal().split(".")[1]), Charsets.UTF_8)) as JsonObject
    }.getOrNull() ?: throw ConnectFailure("token", null, "unexpected_answer", "not_a_jwt")

    val claimNames: List<String> = claims.keys.map(SafeName::claim).distinct().sorted()
    val audiences: List<String> = claims.strings("aud").ifEmpty { listOfNotNull(claims.string("aud")) }
    val subject: String? = claims.string("sub")
    val lifetimeSeconds: Long? = claims.number("exp")?.let { exp -> claims.number("iat")?.let { exp - it } }
}
