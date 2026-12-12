package com.mango.backend.app

import com.mango.backend.common.accountSessionAllowed
import com.mango.backend.common.hasE2eeSchema
import com.mango.backend.messaging.MessagingRepository
import org.junit.jupiter.api.Test
import java.sql.SQLException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LegacySchemaIntegrationTest : IntegrationTestBase() {
    @Test fun `ordinary chat queries work before the E2EE migrations`() {
        postgres.createConnection("").use { connection ->
            connection.autoCommit = false
            try {
                connection.createStatement().use { statement ->
                    statement.execute("ALTER TABLE e2ee_groups RENAME TO qa_hidden_e2ee_groups")
                    statement.execute("ALTER TABLE e2ee_devices RENAME TO qa_hidden_e2ee_devices")
                    statement.execute("ALTER TABLE sessions RENAME COLUMN e2ee_device_id TO qa_hidden_e2ee_device_id")
                }
                assertEquals(false, connection.hasE2eeSchema())
                val missing = UUID.randomUUID()
                assertEquals(emptyList(), MessagingRepository().conversationsFor(connection, missing, 20))
                assertEquals(null, MessagingRepository().conversationFor(connection, missing, missing))
                MessagingRepository().requireLegacyWritesAllowed(connection, missing)
                assertEquals(false, connection.accountSessionAllowed(missing, missing))
            } finally {
                connection.rollback()
            }
        }
    }

    @Test fun `a partial migration cannot enable plaintext writes`() {
        postgres.createConnection("").use { connection ->
            connection.autoCommit = false
            try {
                connection.createStatement().use { it.execute("ALTER TABLE e2ee_groups RENAME TO qa_hidden_e2ee_groups") }
                assertFailsWith<SQLException> { MessagingRepository().requireLegacyWritesAllowed(connection, UUID.randomUUID()) }
            } finally {
                connection.rollback()
            }
        }
    }
}
