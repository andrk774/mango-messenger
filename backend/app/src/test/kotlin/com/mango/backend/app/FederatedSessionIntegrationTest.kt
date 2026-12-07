package com.mango.backend.app

import com.mango.backend.auth.*
import com.mango.backend.common.*
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import java.time.Instant
import java.util.UUID

class FederatedSessionIntegrationTest : IntegrationTestBase() {
    @Test fun identityProvenanceLogoutScopeAndCallbackTombstone(): Unit = runBlocking {
        resetDatabase()
        val service = AuthService(database, AuthRepository(), PasswordHasher(config.password), TokenService(config.jwt,time), UuidV7Generator(),time,mail)
        val issuer = "https://id.example.test/" + UUID.randomUUID()
        val at = Instant.now().minusSeconds(30)
        val identity = OidcClient.Identity(issuer,"subject","federated@example.test",true,"sid-one",at)
        assertNull(service.federatedLogin("custom",identity))
        val first = service.federatedLogin("mango",identity)!!
        val second = service.federatedLogin("mango",identity.copy(sid="sid-two"))!!
        assertEquals(first.userId,second.userId)
        assertEquals("mango",service.sessionProvider(first.sessionId))
        assertThrows(AppException.Conflict::class.java) { runBlocking {
            service.federatedLogin("mango",identity.copy(subject="different"),"other_user","Other")
        } }
        val rotated = service.refresh(first.refreshToken,null,null)
        assertEquals("mango",service.sessionProvider(rotated.sessionId))
        val logout = OidcClient.Logout(issuer,"subject","sid-one","logout-1",at.plusSeconds(10))
        service.federatedLogout("mango",logout)
        service.federatedLogout("mango",logout) // Idempotent replay cannot extend revocation.
        database.readOnly { c ->
            assertFalse(c.accountSessionAllowed(first.userId,first.sessionId), "Rotated access JWT must be denied after IdP logout")
            assertFalse(c.accountSessionAllowed(rotated.userId,rotated.sessionId))
            assertTrue(c.accountSessionAllowed(second.userId,second.sessionId))
        }
        assertThrows(AppException.Unauthorized::class.java) { runBlocking { service.refresh(rotated.refreshToken,null,null) } }
        assertThrows(AppException.Unauthorized::class.java) { runBlocking { service.refresh(first.refreshToken,null,null) } }
        service.refresh(second.refreshToken,null,null) // Different provider session survives.
        assertThrows(AppException.Unauthorized::class.java) { runBlocking { service.federatedLogin("mango",identity) } }
        val newer = service.federatedLogin("mango",identity.copy(issuedAt=at.plusSeconds(20)))!!
        service.federatedLogout("mango",logout)
        service.refresh(newer.refreshToken,null,null) // Replay must not revoke a later login.
        service.federatedLogout("mango",logout.copy(sid=null,id="logout-all",issuedAt=at.plusSeconds(40)))
        assertThrows(AppException.Unauthorized::class.java) { runBlocking { service.federatedLogin("mango",identity.copy(sid="new-sid")) } }
    }
    @Test fun automaticMangoEnrollmentUsesClaimsAndHandlesCollisions(): Unit = runBlocking {
        resetDatabase()
        val service = AuthService(database, AuthRepository(), PasswordHasher(config.password), TokenService(config.jwt,time), UuidV7Generator(),time,mail)
        val identity = OidcClient.Identity("https://id.example.test", "one", "one@example.test", true,
            preferredUsername = "andrei", name = "Andrei Karnaukhov")
        val first = service.federatedLogin("mango", identity)!!
        database.readOnly { c ->
            val profile = AuthRepository().findUserById(c, first.userId)!!
            assertEquals("andrei", profile.username)
            assertEquals("Andrei Karnaukhov", profile.displayName)
        }
        assertEquals(first.userId, service.federatedLogin("mango", identity)!!.userId)
        val other = service.federatedLogin("mango", identity.copy(subject="two", email="two@example.test"))!!
        assertNotEquals(first.userId, other.userId)
        database.readOnly { c -> assertTrue(AuthRepository().findUserById(c, other.userId)!!.username.startsWith("andrei_")) }
        assertThrows(AppException.Conflict::class.java) { runBlocking { service.federatedLogin("mango", identity.copy(subject="three")) } }
        assertThrows(AppException.Forbidden::class.java) { runBlocking { service.federatedLogin("mango", identity.copy(subject="four", emailVerified=false)) } }
    }
    @Test fun explicitLinkRequiresPasswordAndLiveLocalSession(): Unit = runBlocking {
        resetDatabase()
        val settings = mapOf("CUSTOM_OIDC_ENABLED" to "true", "CUSTOM_OIDC_ISSUER" to "https://id.example.test", "CUSTOM_OIDC_CLIENT_ID" to "test", "CUSTOM_OIDC_CLIENT_SECRET" to "test", "ACCOUNT_LINKING_ENABLED" to "true")
        val service = AuthService(database,AuthRepository(),PasswordHasher(config.password),TokenService(config.jwt,time),UuidV7Generator(),time,mail,federation=FederatedAuthConfig.load(settings::get))
        val email="local@example.test"
        service.register(RegisterCommand(email,"Strong-test-password-192!","Local","local_user"))
        service.verifyEmail(email,mail.tokenFor(email))
        val session=service.login(LoginCommand(email,"Strong-test-password-192!",null,null,null))
        assertThrows(AppException.Unauthorized::class.java) { runBlocking { service.proveLink(session.userId,session.sessionId,"wrong") } }
        service.proveLink(session.userId,session.sessionId,"Strong-test-password-192!")
        val identity=OidcClient.Identity("https://id.example.test/"+UUID.randomUUID(),"linked-sub","different@example.test",true,"sid",Instant.now())
        service.linkIdentity(session.userId,session.sessionId,"custom",identity)
        assertEquals(session.userId,service.federatedLogin("custom",identity)!!.userId)
        assertThrows(AppException.Conflict::class.java) { runBlocking { service.linkIdentity(session.userId,session.sessionId,"custom",identity.copy(subject="another")) } }
        service.logout(session.sessionId)
        assertThrows(AppException.Unauthorized::class.java) { runBlocking { service.linkIdentity(session.userId,session.sessionId,"custom",identity) } }
    }}
