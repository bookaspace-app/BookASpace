package app.bookaspace.fbs.endpoints.admin.users

import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Admin.Users.Post.Request")
class AdminRequest(var phone: String = "")

/**
 * `GET /Admin/Users` and `POST /Admin/Users/{Phone}/Admin`. Both are `AllowAnonymous` and look at the cookie themselves: somebody who isn't signed in,
 * or isn't an admin, is told by an exception, which is a 500, as it always was.
 */
fun registerAdminUsers(r: Routes) {
    r.anonymous {
        get("/Admin/Users") { listUsers() }
        post<AdminRequest>("/Admin/Users/{Phone}/Admin") { toggleAdmin() }
    }
}

private suspend fun EndpointContext<NoRequest>.listUsers() {
    val phone = principal?.claim("Phone") ?: throw IllegalStateException("User does not exist")
    val currentUser = core.userRepository.find { it.phone == phone }
    if (currentUser?.isAdmin != true) throw IllegalStateException("You do not have permission to access this resource.")

    sendOk(core.userRepository.getList())
}

private suspend fun EndpointContext<AdminRequest>.toggleAdmin() {
    val phone = principal?.claim("Phone") ?: throw IllegalStateException("User does not exist")
    val currentUser = core.userRepository.find { it.phone == phone }
    if (currentUser?.isAdmin != true) throw IllegalStateException("You do not have permission to manage admin status.")

    val targetUser = core.userRepository.find { it.phone == req.phone } ?: throw IllegalStateException("User does not exist.")

    targetUser.isAdmin = !targetUser.isAdmin
    core.userRepository.update(targetUser)

    sendOk(targetUser)
}
