package com.mango.backend.app

import org.testcontainers.containers.PostgreSQLContainer
import java.net.URI
import java.sql.Connection
import java.sql.DriverManager

/** Optional dedicated PostgreSQL tunnel for hosts without Docker. Never use application DB settings. */
class AuditTestDatabase {
    private val externalUrl = System.getenv("MANGO_AUDIT_TEST_DB_URL")?.takeIf { it.isNotBlank() }
    private val container by lazy {
        PostgreSQLContainer("postgres:17-alpine").withDatabaseName("mango_test").withUsername("mango").withPassword("mango")
    }
    init {
        if (externalUrl != null) {
            val uri = URI(externalUrl.removePrefix("jdbc:"))
            require(externalUrl.startsWith("jdbc:postgresql://") && uri.host == "127.0.0.1" && uri.port > 0 &&
                uri.path.matches(Regex("/mango_audit_[a-z0-9_]+")) && uri.userInfo == null && uri.query == null && uri.fragment == null) {
                "Audit DB must be a loopback tunnel with a dedicated mango_audit_ database name"
            }
            require(System.getenv("MANGO_AUDIT_TEST_DB_RESET") == "dedicated-disposable-database") { "Explicit test reset acknowledgement required" }
            require(!System.getenv("MANGO_AUDIT_TEST_DB_PASSWORD").isNullOrBlank()) { "Audit DB password required" }
        }
    }
    val jdbcUrl: String get() = externalUrl ?: container.jdbcUrl
    val username: String get() = if (externalUrl != null) "mango_audit" else container.username
    val password: String get() = if (externalUrl != null) System.getenv("MANGO_AUDIT_TEST_DB_PASSWORD") else container.password
    fun start() { if (externalUrl == null) container.start() else createConnection("").use { check(it.isValid(5)) } }
    fun createConnection(query: String): Connection {
        require(query.isEmpty())
        return if (externalUrl == null) container.createConnection(query) else DriverManager.getConnection(jdbcUrl, username, password)
    }
}
