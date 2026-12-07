package com.mango.backend.common

import java.sql.Connection
import java.time.Instant
import java.util.UUID

/** Take before user/session row locks when changing MLS device authorization. */
fun Connection.e2eeRevocationGate() {
    queryOne("SELECT pg_advisory_xact_lock(681691868129324)") { true }
}

/** Caller holds the owning user row lock; refresh uses the same lock. */
fun Connection.sessionFamily(sessionId: UUID): List<UUID> = query("""
    WITH RECURSIVE ancestors AS (
      SELECT id,previous_session_id FROM sessions WHERE id=?
      UNION
      SELECT s.id,s.previous_session_id FROM sessions s JOIN ancestors a ON a.previous_session_id=s.id
    ), family AS (
      SELECT id FROM ancestors WHERE previous_session_id IS NULL
      UNION
      SELECT s.id FROM sessions s JOIN family f ON s.previous_session_id=f.id
    ) SELECT id FROM family
""".trimIndent(), sessionId) { it.uuid("id") }

/** Keep MLS membership rows so every affected chat stays frozen until rotation. */
fun Connection.revokeE2eeDevice(user: UUID, device: UUID, now: Instant): List<UUID> {
    update("UPDATE e2ee_devices SET revoked_at=COALESCE(revoked_at,?) WHERE id=? AND user_id=?", now, device, user)
    return query("""
      UPDATE sessions SET revoked_at=?,revoked_reason='E2EE_REVOKED'
      WHERE user_id=? AND e2ee_device_id=? AND (revoked_at IS NULL OR revoked_reason='ROTATED') RETURNING id
    """.trimIndent(), now, user, device) { it.uuid("id") }
}
