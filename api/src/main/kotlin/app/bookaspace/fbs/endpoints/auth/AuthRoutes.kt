package app.bookaspace.fbs.endpoints.auth

import app.bookaspace.fbs.entities.Otp
import app.bookaspace.fbs.entities.User
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.telegram.ChatId
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.ZoneOffset
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.bookaspace.fbs.endpoints.auth")

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Auth.Login.Post.Request")
class LoginRequest(var phone: String? = null)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Auth.Verify.Post.Request")
class VerifyRequest(var phone: String? = null, var code: String? = null)

/**
 * `POST /Auth/Login`, `POST /Auth/Verify`, `POST /Auth/Logout` and `GET /Auth/Me`: signing in with a code that is sent on Telegram, which sets the cookie.
 * [attempts] counts the tries at each code.
 */
fun registerAuth(r: Routes, attempts: OtpAttemptTracker) {
    r.anonymous {
        post<LoginRequest>("/Auth/Login") { login() }
        post<VerifyRequest>("/Auth/Verify") { verify(attempts) }
        post("/Auth/Logout") { logout() }
    }
    r.cookie {
        get("/Auth/Me") { me() }
    }
}

private val random = SecureRandom()

private fun sixDigits(): String = buildString { repeat(6) { append("1234567890"[random.nextInt(10)]) } }

/** Reference : https://nodejs.org/api/crypto.html#cryptoscryptsyncpassword-salt-keylen-options (`Encoding.Default` is UTF-8) */
private fun scryptGenerate(password: String, salt: String): ByteArray = SCrypt.login(password.toByteArray(Charsets.UTF_8), salt.toByteArray(Charsets.UTF_8))

@OptIn(ExperimentalStdlibApi::class)
private suspend fun EndpointContext<LoginRequest>.login() {
    val phone = req.phone
    val user = core.userRepository.find { it.phone == phone }
    when {
        user == null -> addError(LoginRequest::phone, "User is not allow-listed.", "EX01")
        user.telegramChatId.isNullOrEmpty() -> addError(LoginRequest::phone, "User is not registered on Telegram.", "EX02")
    }

    if (addedErrors.isNotEmpty()) return sendErrors(400)

    val code = sixDigits()
    val hash = scryptGenerate(code, phone!!).toHexString(HexFormat { upperCase = true })

    val now = core.clock.instant()
    val existingOtp = core.otpRepository.find { it.phone == phone }
    if (existingOtp != null && existingOtp.createdAt?.let { it.toInstant().plus(Duration.ofSeconds(60)).isAfter(now) } == true) {
        return sendUnauthorized()
    }

    if (existingOtp != null) {
        existingOtp.code = hash
        existingOtp.createdAt = now.atOffset(ZoneOffset.UTC)
        core.otpRepository.update(existingOtp)
    } else {
        core.otpRepository.insert(Otp(phone = phone, code = hash, createdAt = now.atOffset(ZoneOffset.UTC)))
    }

    log.info("User {} requested for OTP", user!!.phone)

    core.telegram.sendMessage(ChatId.of(user.telegramChatId!!), "Your login OTP is $code")
}

@OptIn(ExperimentalStdlibApi::class)
private suspend fun EndpointContext<VerifyRequest>.verify(attempts: OtpAttemptTracker) {
    val phone = req.phone
    val otp = core.otpRepository.find { it.phone == phone }
    if (otp?.code == null) return sendUnauthorized()

    // A code is only good for a few minutes, however long ago it was sent
    val createdAt = otp.createdAt
    if (createdAt == null || createdAt.toInstant().plus(OtpAttemptTracker.LIFETIME).isBefore(core.clock.instant())) return sendUnauthorized()

    // And only for a few tries, or it could be guessed. Asking for a new code starts again
    if (!attempts.tryStartAttempt(phone!!, otp.code!!)) {
        log.warn("User {} used up the attempts for their OTP", phone)
        return sendUnauthorized()
    }

    val hash = scryptGenerate(req.code!!, phone)

    val valid = MessageDigest.isEqual(otp.code!!.hexToByteArray(), hash)
    if (!valid) return sendUnauthorized()

    attempts.reset(phone)

    val user = core.userRepository.find { it.phone == phone }
    if (user?.phone == null) return sendUnauthorized()

    core.otpRepository.delete { it.phone == phone }

    log.info("User {} verified OTP", user.phone)

    core.cookies.signIn(call, listOf("Phone" to user.phone!!))
}

private suspend fun EndpointContext<NoRequest>.logout() {
    log.info("User {} logged out", principal?.claim("Phone"))
    core.cookies.signOut(call)
}

private suspend fun EndpointContext<NoRequest>.me() {
    val phone = principal?.claim("Phone")
    val user: User = core.userRepository.get { it.phone == phone }
    sendOk(user)
}
