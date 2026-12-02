package ke.carhire.controllers;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import ke.carhire.services.PasswordRecoveryService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/password-reset")
public class PasswordRecoveryController {
  private final PasswordRecoveryService recovery;

  public PasswordRecoveryController(PasswordRecoveryService recovery) {
    this.recovery = recovery;
  }

  public record Request(String username) {}

  public record Confirm(String token, String password) {}

  @PostMapping("/request")
  Map<String, String> request(@RequestBody Request body, HttpServletRequest request) {
    recovery.request(body.username(), request.getRemoteAddr());
    return Map.of("message", PasswordRecoveryService.REQUEST_MESSAGE);
  }

  @PostMapping("/confirm")
  Map<String, String> confirm(@RequestBody Confirm body, HttpServletRequest request) {
    recovery.reset(body.token(), body.password(), request.getRemoteAddr());
    var session = request.getSession(false);
    if (session != null) session.invalidate();
    return Map.of(
        "message",
        "Password updated. Sign in with your new password. Update the saved backend password on any syncing Android devices too.");
  }
}
