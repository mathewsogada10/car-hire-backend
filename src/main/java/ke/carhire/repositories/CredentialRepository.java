package ke.carhire.repositories;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class CredentialRepository {
  public record Credentials(String hash, long version) {}

  public record Profile(String recoveryEmail, String senderEmail, String pendingEmail) {}

  private final JdbcTemplate db;

  public CredentialRepository(JdbcTemplate db) {
    this.db = db;
  }

  public void seed(String hash) {
    db.update(
        "INSERT INTO owner_credentials(id,password_hash,bootstrap_password_hash) VALUES (true,?,?) ON CONFLICT DO NOTHING",
        hash,
        hash);
  }

  public String bootstrapHashForUpdate() {
    return db.queryForObject(
        "SELECT bootstrap_password_hash FROM owner_credentials WHERE id=true FOR UPDATE",
        String.class);
  }

  public Credentials current() {
    return db.queryForObject(
        "SELECT password_hash,version FROM owner_credentials WHERE id=true",
        (rs, row) -> new Credentials(rs.getString(1), rs.getLong(2)));
  }

  public long version() {
    return db.queryForObject("SELECT version FROM owner_credentials WHERE id=true", Long.class);
  }

  public Profile profile() {
    return db.queryForObject(
        "SELECT recovery_email,sender_email,pending_email FROM owner_credentials WHERE id=true",
        (rs, row) -> new Profile(rs.getString(1), rs.getString(2), rs.getString(3)));
  }

  public void setSender(String email) {
    db.update("UPDATE owner_credentials SET sender_email=? WHERE id=true", email);
  }

  public void beginEmailVerification(String email, String hash) {
    db.update(
        "UPDATE owner_credentials SET pending_email=?,email_verification_hash=?,email_verification_expires_at=now()+interval '24 hours',email_verification_version=version WHERE id=true",
        email,
        hash);
  }

  public boolean confirmEmail(String hash) {
    int changed =
        db.update(
            "UPDATE owner_credentials SET recovery_email=pending_email,pending_email=NULL,email_verification_hash=NULL,email_verification_expires_at=NULL,email_verification_version=NULL WHERE id=true AND email_verification_hash=? AND email_verification_expires_at>now() AND email_verification_version=version",
            hash);
    if (changed == 1) db.update("DELETE FROM password_reset_tokens");
    return changed == 1;
  }

  public void replaceBootstrap(String hash) {
    db.update(
        "UPDATE owner_credentials SET password_hash=?,bootstrap_password_hash=?,version=version+1,reset_requested_at=NULL WHERE id=true",
        hash,
        hash);
    db.update("DELETE FROM password_reset_tokens");
  }

  public boolean claimRecoveryEmail() {
    return db.update(
            "UPDATE owner_credentials SET reset_requested_at=now() WHERE id=true AND (reset_requested_at IS NULL OR reset_requested_at < now() - interval '1 minute')")
        == 1;
  }

  public void addResetToken(String hash) {
    db.update("DELETE FROM password_reset_tokens WHERE expires_at <= now()");
    db.update(
        "INSERT INTO password_reset_tokens(token_hash,credential_version,expires_at) SELECT ?,version,now() + interval '15 minutes' FROM owner_credentials WHERE id=true",
        hash);
  }

  public long lockVersion() {
    return db.queryForObject(
        "SELECT version FROM owner_credentials WHERE id=true FOR UPDATE", Long.class);
  }

  public boolean validToken(String hash, long version) {
    return db.queryForObject(
            "SELECT count(*) FROM password_reset_tokens WHERE token_hash=? AND credential_version=? AND expires_at>now()",
            Integer.class,
            hash,
            version)
        == 1;
  }

  public void replacePassword(String hash) {
    db.update(
        "UPDATE owner_credentials SET password_hash=?,version=version+1,reset_requested_at=NULL WHERE id=true",
        hash);
    db.update("DELETE FROM password_reset_tokens");
  }
}
