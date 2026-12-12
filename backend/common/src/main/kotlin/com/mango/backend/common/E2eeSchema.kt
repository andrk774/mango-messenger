package com.mango.backend.common

import java.sql.Connection
import java.sql.SQLException

/** Existing non-E2EE installations must not query preview tables or columns.
 * A partially installed schema fails closed; an SQL/permission error is never
 * treated as permission to write plaintext. No setting can disable protection
 * when the complete E2EE schema exists.
 */
fun Connection.hasE2eeSchema(): Boolean = queryOne("""
    SELECT to_regclass('public.e2ee_groups') IS NOT NULL AS groups_present,
           to_regclass('public.e2ee_devices') IS NOT NULL AS devices_present,
           EXISTS(SELECT 1 FROM information_schema.columns
                  WHERE table_schema='public' AND table_name='sessions'
                  AND column_name='e2ee_device_id') AS binding_present
""".trimIndent()) { row ->
    val parts = listOf(row.getBoolean("groups_present"), row.getBoolean("devices_present"), row.getBoolean("binding_present"))
    if (parts.any { it } && !parts.all { it }) throw SQLException("Incomplete E2EE schema; migration required")
    parts.all { it }
} ?: throw SQLException("Unable to determine E2EE schema")
