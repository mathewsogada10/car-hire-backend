package ke.carhire.services;

import java.nio.charset.StandardCharsets;
import ke.carhire.repositories.CredentialRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@DependsOnDatabaseInitialization
public class OwnerCredentials implements UserDetailsService {
  public static final class OwnerUser extends User {
    private final long version;

    public OwnerUser(String owner, CredentialRepository.Credentials credentials) {
      super(
          owner,
          credentials.hash(),
          org.springframework.security.core.authority.AuthorityUtils.createAuthorityList(
              "ROLE_OWNER"));
      this.version = credentials.version();
    }

    public long version() {
      return version;
    }
  }

  private final CredentialRepository records;
  private final String owner;

  public OwnerCredentials(
      CredentialRepository records,
      BCryptPasswordEncoder encoder,
      PlatformTransactionManager transactions,
      @Value("${carhire.owner}") String owner,
      @Value("${carhire.password}") String password) {
    this.records = records;
    this.owner = owner;
    validatePassword(password);
    new TransactionTemplate(transactions)
        .executeWithoutResult(
            status -> {
              String hash = encoder.encode(password);
              records.seed(hash);
              String bootstrap = records.bootstrapHashForUpdate();
              // An explicitly changed deployment secret remains the administrator's recovery
              // fallback.
              if (!encoder.matches(password, bootstrap)) {
                records.replaceBootstrap(hash);
              }
            });
  }

  public static void validatePassword(String password) {
    if (password == null
        || password.length() < 12
        || password.getBytes(StandardCharsets.UTF_8).length > 72)
      throw ke.carhire.exceptions.ApiError.invalid(
          "Password must contain at least 12 characters and at most 72 UTF-8 bytes");
  }

  public String owner() {
    return owner;
  }

  public long version() {
    return records.version();
  }

  public boolean recoveryConfigured() {
    return records.profile().recoveryEmail() != null;
  }

  @Override
  public UserDetails loadUserByUsername(String username) {
    if (!owner.equalsIgnoreCase(username)) throw new UsernameNotFoundException("Unknown owner");
    return new OwnerUser(owner, records.current());
  }
}
