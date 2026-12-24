package org.cssnr.zipline.db

import org.cssnr.zipline.api.ServerApi.User

class UserRepository(private val dao: UserDao) {
    suspend fun updateUser(url: String, user: User, totpEnabledOverride: Boolean? = null): UserEntity {
        val existing = dao.getUserByUrl(url)
        val resolvedTotpEnabled = totpEnabledOverride
            ?: (user.totpEnabled || !user.totpSecret.isNullOrEmpty())
        // Preserve totpSecret only if we have no better signal; not used by UI.
        val resolvedTotpSecret = when {
            !user.totpSecret.isNullOrEmpty() -> user.totpSecret
            resolvedTotpEnabled -> existing?.totpSecret
            else -> null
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
