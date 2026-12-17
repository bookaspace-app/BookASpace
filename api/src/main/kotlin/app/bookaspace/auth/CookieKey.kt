package app.bookaspace.auth

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64

/**
 * The key that cookies are encrypted and signed with (AES-256-GCM does both), which ASP.NET kept in the Data Protection key ring. By default that
 * lived inside the container and was regenerated on every redeploy, logging everyone out, so `DataProtection:KeysPath` points at a persistent volume to
 * keep sessions across deploys: the key is made the first time and read from then on. Without it the key is made for this run and nobody keeps it.
 */
class CookieKey private constructor(internal val bytes: ByteArray) {
    companion object {
        private const val FILE = "bookaspace-cookie-key.txt"

        /** A key that only this run knows. */
        fun ephemeral(): CookieKey = CookieKey(ByteArray(32).also { SecureRandom().nextBytes(it) })

        /** The key in [keysPath], made if there is none yet (two instances starting together end up with the same one). */
        fun persisted(keysPath: String): CookieKey {
            val directory = Path.of(keysPath)
            Files.createDirectories(directory)
            val file = directory.resolve(FILE)
            if (!Files.exists(file)) {
                val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
                val temporary = Files.createTempFile(directory, "key", ".tmp")
                try {
                    try {
                        Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
                    } catch (_: UnsupportedOperationException) {
                    }
                    Files.writeString(temporary, Base64.getEncoder().encodeToString(fresh), StandardOpenOption.TRUNCATE_EXISTING)
                    // Whoever gets there first keeps theirs
                    try {
                        Files.move(temporary, file)
                    } catch (_: java.nio.file.FileAlreadyExistsException) {
                    }
                } finally {
                    Files.deleteIfExists(temporary)
                }
            }

            return CookieKey(Base64.getDecoder().decode(Files.readString(file).trim()))
        }
    }
}
