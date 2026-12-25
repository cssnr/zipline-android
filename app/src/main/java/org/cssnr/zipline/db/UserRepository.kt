package org.cssnr.zipline.db

import org.cssnr.zipline.api.ServerApi.User

class UserRepository(private val dao: UserDao) {
    suspend fun updateUser(url: String, user: User, totpEnabledOverride: Boolean? = null): UserEntity {
        val existing = dao.getUserByUrl(url)
        // Null totpEnabled means the server omitted it (older Zipline); fall back to totpSecret.
        val resolvedTotpEnabled = totpEnabledOverride
            ?: (user.totpEnabled ?: !user.totpSecret.isNullOrEmpty())
        // Preserve an existing totpSecret only while TOTP is enabled; not used by UI.
        val resolvedTotpSecret = if (resolvedTotpEnabled) {
            user.totpSecret?.takeIf { it.isNotEmpty() } ?: existing?.totpSecret
        } else {
            null
        }
        val userEntity = UserEntity(
            url = url,
            id = user.id,
            username = user.username,
            createdAt = user.createdAt,
            updatedAt = user.updatedAt,
            role = user.role,
            totpSecret = resolvedTotpSecret,
            totpEnabled = resolvedTotpEnabled,
            refreshedAt = System.currentTimeMillis(),
        )
        dao.insertUser(userEntity)
        return userEntity
    }
}
