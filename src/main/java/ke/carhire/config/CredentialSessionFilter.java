package ke.carhire.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import ke.carhire.services.OwnerCredentials;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class CredentialSessionFilter extends OncePerRequestFilter {
  private final OwnerCredentials credentials;

  public CredentialSessionFilter(OwnerCredentials credentials) {
    this.credentials = credentials;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    var authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null
        && authentication.getPrincipal() instanceof OwnerCredentials.OwnerUser owner
        && owner.version() != credentials.version()) {
      SecurityContextHolder.clearContext();
      var session = request.getSession(false);
      if (session != null) session.invalidate();
      response.sendError(401);
      return;
    }
    chain.doFilter(request, response);
  }
}
