package ke.carhire;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import ke.carhire.exceptions.ApiError;
import ke.carhire.repositories.CredentialRepository;
import ke.carhire.services.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
    properties = {
      "carhire.password=test-only-owner-password",
      "carhire.storage=target/test-recovery-attachments",
      "carhire.recovery.from=sender@example.test",
      "carhire.recovery.public-url=https://app.example.test/",
      "spring.mail.host=smtp.example.test",
      "spring.mail.username=test-smtp-user",
      "spring.mail.password=test-only-smtp-password"
    })
@AutoConfigureMockMvc
@Testcontainers
class PasswordRecoveryTest {
  @Container @ServiceConnection
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

  @MockitoBean JavaMailSender mail;
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate db;
  @Autowired ObjectMapper json;
  @Autowired PasswordRecoveryService recovery;
  @Autowired OwnerCredentials credentials;
  @Autowired CredentialRepository credentialRecords;
  @Autowired BCryptPasswordEncoder encoder;
  @Autowired PlatformTransactionManager transactions;
  private static final String ORIGINAL = "test-only-owner-password",
      NEW = "recovered-owner-password";

  @BeforeEach
  void reset() {
    db.update("DELETE FROM password_reset_tokens");
    db.update(
        "UPDATE owner_credentials SET password_hash=?,bootstrap_password_hash=?,version=0,reset_requested_at=NULL,recovery_email='owner@example.test',sender_email='sender@example.test',pending_email=NULL,email_verification_hash=NULL WHERE id=true",
        encoder.encode(ORIGINAL),
        encoder.encode(ORIGINAL));
  }

  private String requestLink() {
    recovery.request("owner", UUID.randomUUID().toString());
    var sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(mail).send(sent.capture());
    SimpleMailMessage email = sent.getValue();
    assertArrayEquals(new String[] {"owner@example.test"}, email.getTo());
    assertTrue(email.getText().contains("https://app.example.test/#reset-password="));
    return email.getText().split("#reset-password=")[1].split("\\s")[0];
  }

  @Test
  void emailLinkResetsOncePersistsAcrossRestartAndExpiresExistingSessions() throws Exception {
    var oldPrincipal = credentials.loadUserByUsername("owner");
    MockHttpSession session =
        (MockHttpSession)
            mvc.perform(
                    post("/api/v1/auth/login")
                        .with(csrf())
                        .param("username", "owner")
                        .param("password", ORIGINAL))
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);
    String token = requestLink();
    String stored = db.queryForObject("SELECT token_hash FROM password_reset_tokens", String.class);
    assertNotEquals(token, stored);
    assertEquals(64, stored.length());
    long records = db.queryForObject("SELECT count(*) FROM records", Long.class);
    mvc.perform(
            post("/api/v1/auth/password-reset/confirm")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("token", token, "password", NEW))))
        .andExpect(status().isOk());
    assertTrue(encoder.matches(NEW, credentials.loadUserByUsername("owner").getPassword()));
    assertFalse(encoder.matches(ORIGINAL, credentials.loadUserByUsername("owner").getPassword()));
    mvc.perform(get("/api/v1/auth/me").session(session)).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/auth/me").with(user(oldPrincipal)))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            post("/api/v1/auth/login")
                .with(csrf())
                .param("username", "owner")
                .param("password", NEW))
        .andExpect(status().isOk());
    assertThrows(ApiError.class, () -> recovery.reset(token, ORIGINAL, "replay"));
    var restarted =
        new OwnerCredentials(credentialRecords, encoder, transactions, "owner", ORIGINAL);
    assertTrue(encoder.matches(NEW, restarted.loadUserByUsername("owner").getPassword()));
    assertEquals(records, db.queryForObject("SELECT count(*) FROM records", Long.class));
    var adminReset =
        new OwnerCredentials(
            credentialRecords, encoder, transactions, "owner", "new-deployment-secret");
    assertTrue(
        encoder.matches(
            "new-deployment-secret", adminReset.loadUserByUsername("owner").getPassword()));
  }

  @Test
  void rejectsExpiredLinksWrongTokensAndWeakPasswordsWithoutConsumingAValidLink() {
    String token = requestLink();
    assertThrows(ApiError.class, () -> recovery.reset("x".repeat(43), NEW, "invalid"));
    assertThrows(ApiError.class, () -> recovery.reset(token, "too-short", "weak"));
    assertThrows(ApiError.class, () -> recovery.reset(token, "\u00e9".repeat(40), "long"));
    assertEquals(1, db.queryForObject("SELECT count(*) FROM password_reset_tokens", Integer.class));
    db.update("UPDATE password_reset_tokens SET expires_at=now()-interval '1 second'");
    assertThrows(ApiError.class, () -> recovery.reset(token, NEW, "expired"));
    assertTrue(encoder.matches(ORIGINAL, credentials.loadUserByUsername("owner").getPassword()));
  }

  @Test
  void doesNotRevealAccountsAndThrottlesAbuseAndRequiresCsrf() throws Exception {
    for (String username : List.of("owner", "not-an-account"))
      mvc.perform(
              post("/api/v1/auth/password-reset/request")
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(json.writeValueAsString(Map.of("username", username))))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.message").value(PasswordRecoveryService.REQUEST_MESSAGE));
    verify(mail, times(1)).send(any(SimpleMailMessage.class));
    mvc.perform(
            post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden());
    String address = UUID.randomUUID().toString();
    for (int i = 0; i < 5; i++) recovery.request("not-an-account", address);
    assertEquals(
        429,
        assertThrows(ApiError.class, () -> recovery.request("not-an-account", address))
            .status()
            .value());
  }

  @Test
  void ownerControlsSenderAndMustVerifyANewPersonalRecoveryEmail() throws Exception {
    mvc.perform(get("/api/v1/auth/profile")).andExpect(status().isUnauthorized());
    mvc.perform(
            post("/api/v1/auth/profile/sender")
                .with(user("owner").roles("OWNER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of("email", "new-sender@example.test", "password", ORIGINAL))))
        .andExpect(status().isOk());
    mvc.perform(
            post("/api/v1/auth/profile/recovery-email")
                .with(user("owner").roles("OWNER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of("email", "personal@example.test", "password", ORIGINAL))))
        .andExpect(status().isOk());
    var sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(mail).send(sent.capture());
    assertArrayEquals(new String[] {"personal@example.test"}, sent.getValue().getTo());
    assertEquals("new-sender@example.test", sent.getValue().getFrom());
    assertEquals("owner@example.test", credentialRecords.profile().recoveryEmail());
    assertEquals("personal@example.test", credentialRecords.profile().pendingEmail());
    String token = sent.getValue().getText().split("#verify-recovery-email=")[1].split("\\s")[0];
    mvc.perform(
            post("/api/v1/auth/recovery-email/confirm")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("token", token))))
        .andExpect(status().isOk());
    assertEquals("personal@example.test", credentialRecords.profile().recoveryEmail());
    assertNull(credentialRecords.profile().pendingEmail());
    assertThrows(ApiError.class, () -> recovery.confirmEmail(token, "verification-replay"));
    mvc.perform(
            post("/api/v1/auth/profile/sender")
                .with(user("owner").roles("OWNER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of("email", "attacker@example.test", "password", "wrong-password"))))
        .andExpect(status().isUnauthorized());
    assertEquals("new-sender@example.test", credentialRecords.profile().senderEmail());
  }

  @Test
  void recoveryContractDocumentsProfileAndPublicResetEndpoints() throws Exception {
    String document =
        mvc.perform(get("/v3/api-docs").with(user("owner").roles("OWNER")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.paths['/api/v1/auth/profile']").exists())
            .andExpect(jsonPath("$.paths['/api/v1/auth/password-reset/confirm']").exists())
            .andExpect(jsonPath("$.paths['/api/v1/auth/recovery-email/confirm']").exists())
            .andReturn()
            .getResponse()
            .getContentAsString();
    java.nio.file.Files.writeString(java.nio.file.Path.of("target/openapi.json"), document);
  }

  @Test
  void deliveryFailureIsExplicitAndRollsBackTheToken() {
    doThrow(new MailSendException("test delivery failure"))
        .when(mail)
        .send(any(SimpleMailMessage.class));
    assertEquals(
        503,
        assertThrows(ApiError.class, () -> recovery.request("owner", "delivery-failure"))
            .status()
            .value());
    assertEquals(0, db.queryForObject("SELECT count(*) FROM password_reset_tokens", Integer.class));
  }
}
