package ke.carhire.services;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import ke.carhire.exceptions.ApiError;
import ke.carhire.repositories.CredentialRepository;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PasswordRecoveryService {
  public static final String REQUEST_MESSAGE =
      "If the account matches, a reset link will be sent to its configured recovery email. Check your inbox and spam folder.";
  private final CredentialRepository records;
  private final OwnerCredentials credentials;
  private final BCryptPasswordEncoder encoder;
  private final SessionRegistry sessions;
  private final JavaMailSender mail;
  private final String defaultFrom, publicUrl;
  private final AuthService auth;
  private final boolean configured;
  private final Map<String, Limit> limits = new HashMap<>();

  private record Limit(int count, long until) {}

  public PasswordRecoveryService(
      CredentialRepository records,
      OwnerCredentials credentials,
      AuthService auth,
      BCryptPasswordEncoder encoder,
      SessionRegistry sessions,
      ObjectProvider<JavaMailSender> mail,
      @Value("${carhire.recovery.from:}") String from,
      @Value("${carhire.recovery.public-url:}") String publicUrl,
      @Value("${spring.mail.host:}") String host,
      @Value("${spring.mail.username:}") String smtpUser,
      @Value("${spring.mail.password:}") String smtpPassword,
      @Value("${spring.mail.properties.mail.smtp.auth:true}") boolean smtpAuth) {
    this.records = records;
    this.credentials = credentials;
    this.encoder = encoder;
    this.sessions = sessions;
    this.mail = mail.getIfAvailable();
    this.auth = auth;
    this.defaultFrom = from;
    this.publicUrl = publicUrl;
    configured =
        !publicUrl.isBlank()
            && !host.isBlank()
            && this.mail != null
            && (!smtpAuth || (!smtpUser.isBlank() && !smtpPassword.isBlank()));
    if (configured) {
      URI uri = URI.create(publicUrl);
      boolean localHttp =
          "http".equals(uri.getScheme())
              && uri.getHost() != null
              && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost());
      if ((!"https".equals(uri.getScheme()) && !localHttp)
          || uri.getHost() == null
          || uri.getUserInfo() != null
          || uri.getQuery() != null
          || uri.getFragment() != null)
        throw new IllegalStateException(
            "PUBLIC_APP_URL must be a fixed HTTPS application URL (HTTP allowed only on loopback), without credentials, query or fragment");
    }
  }

  private synchronized void limit(String key, int maximum) {
    long now = System.currentTimeMillis();
    limits.entrySet().removeIf(e -> e.getValue().until <= now);
    Limit prior = limits.getOrDefault(key, new Limit(0, now + 300000));
    if (prior.count >= maximum || (limits.size() >= 10000 && !limits.containsKey(key)))
      throw new ApiError(
          HttpStatus.TOO_MANY_REQUESTS, "Too many recovery attempts. Retry after five minutes.");
    limits.put(key, new Limit(prior.count + 1, prior.until));
  }

  @Transactional
  public void request(String username, String address) {
    limit("request:" + address, 5);
    requireDelivery();
    if (username == null || !credentials.owner().equalsIgnoreCase(username.trim())) return;
    String recipient = records.profile().recoveryEmail();
    if (recipient == null) return;
    if (!records.claimRecoveryEmail()) return;
    String token = newToken();
    records.addResetToken(hash(token));
    send(
        recipient,
        "Reset your Car Hire password",
        "A password reset was requested for your Car Hire workspace.",
        "reset-password",
        token,
        "15 minutes",
        "Your password has not changed.");
  }

  public record Profile(
      String username,
      String recoveryEmail,
      String pendingRecoveryEmail,
      String senderEmail,
      boolean emailDeliveryConfigured) {}

  public Profile profile() {
    var profile = records.profile();
    return new Profile(
        credentials.owner(),
        profile.recoveryEmail(),
        profile.pendingEmail(),
        sender(),
        configured && !sender().isBlank());
  }

  @Transactional
  public void setSender(String email, String password) {
    auth.verify(password);
    records.setSender(validEmail(email));
  }

  @Transactional
  public void verifyEmail(String email, String password, String address) {
    limit("verify:" + address, 5);
    limit("verify:owner", 5);
    auth.verify(password);
    requireDelivery();
    email = validEmail(email);
    String token = newToken();
    records.beginEmailVerification(email, hash(token));
    send(
        email,
        "Verify your Car Hire recovery email",
        "Confirm this email address for your Car Hire owner profile.",
        "verify-recovery-email",
        token,
        "24 hours",
        "Your existing recovery email stays active until you confirm the new address.");
  }

  @Transactional
  public void confirmEmail(String token, String address) {
    limit("verify-confirm:" + address, 10);
    if (token == null || !token.matches("[A-Za-z0-9_-]{43}") || !records.confirmEmail(hash(token)))
      throw ApiError.invalid(
          "This verification link is invalid, expired or already used. Send a new verification email from Settings.");
  }

  private String validEmail(String value) {
    try {
      if (value == null || value.length() > 254 || value.contains("\r") || value.contains("\n"))
        throw new jakarta.mail.internet.AddressException();
      value = value.trim();
      var email = new jakarta.mail.internet.InternetAddress(value, true);
      email.validate();
      if (!email.getAddress().equals(value) || email.getPersonal() != null)
        throw new jakarta.mail.internet.AddressException();
      return value;
    } catch (jakarta.mail.internet.AddressException e) {
      throw ApiError.invalid("Enter a valid email address");
    }
  }

  private String sender() {
    String from = records.profile().senderEmail();
    return from == null ? defaultFrom : from;
  }

  private void requireDelivery() {
    if (!configured || sender().isBlank())
      throw new ApiError(
          HttpStatus.SERVICE_UNAVAILABLE,
          "Email recovery is not configured. Set the sender in Settings and ask the server administrator to configure SMTP delivery.");
  }

  private static String newToken() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private void send(
      String recipient,
      String subject,
      String introduction,
      String parameter,
      String token,
      String expiry,
      String extra) {
    SimpleMailMessage message = new SimpleMailMessage();
    message.setTo(recipient);
    message.setFrom(sender());
    message.setSubject(subject);
    message.setText(
        introduction
            + "\n\n"
            + publicUrl
            + "#"
            + parameter
            + "="
            + token
            + "\n\nThis link expires in "
            + expiry
            + " and can be used once. If you did not request this, ignore this email. "
            + extra);
    try {
      mail.send(message);
    } catch (MailException e) {
      LoggerFactory.getLogger(getClass())
          .warn("Password recovery email delivery failed ({})", e.getClass().getSimpleName());
      throw new ApiError(
          HttpStatus.SERVICE_UNAVAILABLE,
          "Unable to deliver the recovery email. Contact the server administrator or try again later.");
    }
  }

  @Transactional
  public void reset(String token, String password, String address) {
    limit("confirm:" + address, 10);
    if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw invalidToken();
    OwnerCredentials.validatePassword(password);
    long version = records.lockVersion();
    if (!records.validToken(hash(token), version)) throw invalidToken();
    records.replacePassword(encoder.encode(password));
    for (Object principal : sessions.getAllPrincipals())
      if (principal instanceof UserDetails user && credentials.owner().equals(user.getUsername()))
        sessions.getAllSessions(principal, false).forEach(session -> session.expireNow());
  }

  private ApiError invalidToken() {
    return ApiError.invalid(
        "This reset link is invalid, expired or already used. Request a new link.");
  }

  private static String hash(String token) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }
}
