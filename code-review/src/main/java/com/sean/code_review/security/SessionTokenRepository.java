package com.sean.code_review.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;

/** Keeps a person's GitHub token inside their own sign-in, so it disappears when that ends. */
class SessionTokenRepository implements OAuth2AuthorizedClientRepository {

    private static final String ATTRIBUTE = "token-";

    /** Only what is needed. Spring's own object would bring the app's client secret along. */
    private record Token(String principal, String value, Instant issuedAt, Instant expiresAt,
                         String refreshValue, Instant refreshIssuedAt, Instant refreshExpiresAt) implements Serializable {
        @Serial
        private static final long serialVersionUID = 1;
    }

    private final ClientRegistrationRepository registrations;

    SessionTokenRepository(ClientRegistrationRepository registrations) {
        this.registrations = registrations;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String id, Authentication who, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        ClientRegistration registration = registrations.findByRegistrationId(id);
        if (session == null || registration == null || !(session.getAttribute(ATTRIBUTE + id) instanceof Token t)) {
            return null;
        }
        return (T) new OAuth2AuthorizedClient(registration, t.principal(),
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, t.value(), t.issuedAt(), t.expiresAt()),
                t.refreshValue() == null ? null
                        : new OAuth2RefreshToken(t.refreshValue(), t.refreshIssuedAt(), t.refreshExpiresAt()));
    }

    @Override
    public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication who,
                                     HttpServletRequest request, HttpServletResponse response) {
        OAuth2AccessToken access = client.getAccessToken();
        OAuth2RefreshToken refresh = client.getRefreshToken();
        request.getSession().setAttribute(ATTRIBUTE + client.getClientRegistration().getRegistrationId(), new Token(
                client.getPrincipalName(), access.getTokenValue(), access.getIssuedAt(), access.getExpiresAt(),
                refresh == null ? null : refresh.getTokenValue(),
                refresh == null ? null : refresh.getIssuedAt(), refresh == null ? null : refresh.getExpiresAt()));
    }

    @Override
    public void removeAuthorizedClient(String id, Authentication who, HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(ATTRIBUTE + id);
        }
    }
}
