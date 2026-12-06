package com.mango.backend.auth

import com.mango.backend.common.queryOne
import com.mango.backend.common.uuid
import java.sql.Connection
import java.util.UUID

/** Call only after validating the provider's ID token and proving ownership of the local account.
 * No lookup by email or names: an external identity is exclusively (issuer, subject).
 * The caller owns the transaction. Conflicts never reassign an existing identity.
 */
class FederatedIdentityRepository {
    fun findUser(connection: Connection, issuer: String, subject: String): UUID? = connection.queryOne(
        """SELECT l.local_user_id FROM federated_identity_links l
           JOIN users u ON u.id=l.local_user_id
           WHERE l.issuer=? AND l.subject=? AND u.deleted_at IS NULL""",
        issuer, subject,
    ) { it.uuid("local_user_id") }

    fun link(connection: Connection, id: UUID, userId: UUID, providerId: String, issuer: String, subject: String): Boolean {
        require(providerId in setOf("mango", "custom"))
        require(issuer.isNotBlank() && issuer.length <= 2048)
        require(subject.isNotBlank() && subject.length <= 255)
        return connection.queryOne(
            """INSERT INTO federated_identity_links(id,local_user_id,provider_id,issuer,subject)
               SELECT ?,id,?,?,? FROM users WHERE id=? AND deleted_at IS NULL
               ON CONFLICT DO NOTHING RETURNING id""",
            id, providerId, issuer, subject, userId,
        ) { it.uuid("id") } != null
    }
}
