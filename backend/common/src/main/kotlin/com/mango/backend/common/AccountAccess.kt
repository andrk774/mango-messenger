package com.mango.backend.common

import java.sql.Connection
import java.util.UUID

fun Connection.isBlocked(userId: UUID): Boolean =
    queryOne("SELECT 1 FROM user_blocks WHERE user_id = ?", userId) { true } ?: false

/** Rotation keeps the preceding access token valid; explicit revocation does not. */
fun Connection.accountSessionAllowed(userId: UUID, sessionId: UUID): Boolean {
    val deviceCheck = if (hasE2eeSchema()) """
          AND (s.e2ee_device_id IS NULL OR EXISTS (
            SELECT 1 FROM e2ee_devices d WHERE d.id=s.e2ee_device_id AND d.user_id=u.id AND d.revoked_at IS NULL))
    """ else ""
    return queryOne("""
        SELECT 1 FROM users u JOIN sessions s ON s.user_id=u.id
        WHERE u.id=? AND s.id=? AND u.deleted_at IS NULL
          AND (s.revoked_at IS NULL OR s.revoked_reason='ROTATED')
          $deviceCheck
          AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE b.user_id=u.id)
    """.trimIndent(), userId, sessionId) { true } ?: false
}
