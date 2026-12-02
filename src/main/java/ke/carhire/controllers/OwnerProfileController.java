package ke.carhire.controllers;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import ke.carhire.services.PasswordRecoveryService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class OwnerProfileController {
  private final PasswordRecoveryService recovery;

  public OwnerProfileController(PasswordRecoveryService recovery) {
    this.recovery = recovery;
  }

  public record UpdateEmail(String email, String password) {}

  public record VerifyEmail(String token) {}

  @GetMapping("/profile")
  PasswordRecoveryService.Profile profile() {
    return recovery.profile();
  }

  @PostMapping("/profile/sender")
  Map<String, String> sender(@RequestBody UpdateEmail body) {
    recovery.setSender(body.email(), body.password());
    return Map.of("message", "Sender saved. Your SMTP provider must authorize this address.");
  }

  @PostMapping("/profile/recovery-email")
  Map<String, String> email(@RequestBody UpdateEmail body, HttpServletRequest request) {
    recovery.verifyEmail(body.email(), body.password(), request.getRemoteAddr());
    return Map.of(
        "message", "Verification email sent. Open its link to enable recovery for this address.");
  }

  @PostMapping("/recovery-email/confirm")
  Map<String, String> confirm(@RequestBody VerifyEmail body, HttpServletRequest request) {
    recovery.confirmEmail(body.token(), request.getRemoteAddr());
    return Map.of(
        "message",
        "Your recovery email is verified. Password reset links will be sent to this address.");
  }
}
