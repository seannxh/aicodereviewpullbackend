package com.sean.code_review.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;

/**
 * Keeps sign-ins in the database, so a restart signs nobody out. A sign-in holds the person's GitHub token, so all of
 * it is locked with the data key. Without that key nothing is stored and sign-ins stay in memory.
 */
@Configuration
@Conditional(DatabaseSignIns.HasDataKey.class)
// expired ones are cleared once an hour: every minute, the default, would keep a sleeping database awake
@EnableJdbcHttpSession(cleanupCron = "0 0 * * * *")
public class DatabaseSignIns {

    private static final Logger log = LoggerFactory.getLogger(DatabaseSignIns.class);
    private static final String PLACE = "session";

    static class HasDataKey implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return StringUtils.hasText(context.getEnvironment().getProperty("app.data-key"));
        }
    }

    /** The name is the one Spring Session looks for. */
    @Bean
    public GenericConversionService springSessionConversionService(DataCipher cipher) {
        var toBytes = new SerializingConverter();
        var fromBytes = new DeserializingConverter(DatabaseSignIns.class.getClassLoader());
        var service = new GenericConversionService();
        service.addConverter(Object.class, byte[].class, value -> cipher.lock(toBytes.convert(value), PLACE));
        service.addConverter(byte[].class, Object.class, stored -> {
            try {
                // opening it first also proves that this server wrote it, so nothing foreign is ever deserialized
                return fromBytes.convert(cipher.open(stored, PLACE));
            } catch (RuntimeException e) {
                // the key was swapped out, or a library changed its classes: the person signs in again
                log.info("A stored sign-in can no longer be read ({})", e.getClass().getSimpleName());
                return null;
            }
        });
        return service;
    }

    @Bean
    public CookieSerializer cookieSerializer(DataCipher cipher,
                                             @Value("${server.servlet.session.cookie.secure:true}") boolean secure) {
        var cookies = new SignedCookies(cipher);
        cookies.setUseSecureCookie(secure);
        cookies.setUseHttpOnlyCookie(true);
        cookies.setSameSite("Lax");
        return cookies;
    }

    /** Before Spring Security, on error pages too. */
    @Bean
    public FilterRegistrationBean<SessionRepositoryFilter<?>> sessionFilter(SessionRepositoryFilter<?> filter) {
        var registration = new FilterRegistrationBean<SessionRepositoryFilter<?>>(filter);
        registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR);
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER);
        return registration;
    }

    @Bean
    public OAuth2AuthorizedClientRepository authorizedClientRepository(ClientRegistrationRepository registrations) {
        return new SessionTokenRepository(registrations);
    }

    /** The table shows session ids. A signature on the cookie keeps someone who can read the table from using one. */
    static class SignedCookies extends DefaultCookieSerializer {

        private final DataCipher cipher;

        SignedCookies(DataCipher cipher) {
            this.cipher = cipher;
        }

        @Override
        public void writeCookieValue(CookieValue cookie) {
            String id = cookie.getCookieValue();
            // an empty value clears the cookie
            super.writeCookieValue(id.isEmpty() ? cookie
                    : new CookieValue(cookie.getRequest(), cookie.getResponse(), id + "." + cipher.sign(id)));
        }

        @Override
        public List<String> readCookieValues(HttpServletRequest request) {
            return super.readCookieValues(request).stream().map(this::verified).filter(Objects::nonNull).toList();
        }

        private String verified(String value) {
            int dot = value.lastIndexOf('.');
            return dot > 0 && cipher.isSigned(value.substring(0, dot), value.substring(dot + 1))
                    ? value.substring(0, dot) : null;
        }
    }
}
