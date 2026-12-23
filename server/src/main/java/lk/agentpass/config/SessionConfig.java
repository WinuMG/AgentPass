package lk.agentpass.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

/**
 * Browser sessions are kept in Redis (Spring Session, {@code spring.session.*} in application.yml), so every server
 * copy behind a load balancer knows every login, and a restart or a rolling update logs nobody out.
 *
 * <p>The session cookie keeps exactly the rules it had when Tomcat kept the sessions:
 * <ul>
 *   <li>name {@code AGENTPASS_SESSION} (not JSESSIONID: cookies ignore the port, so another app on localhost would
 *       overwrite it), path {@code /}, HttpOnly, SameSite=Lax;</li>
 *   <li>Secure always when {@code COOKIE_SECURE=true}; otherwise Secure whenever the request came over https (as
 *       Tomcat did). Spring Session's own default would turn Secure off entirely when the setting is false.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class SessionConfig {

    @Bean
    CookieSerializer cookieSerializer(@Value("${server.servlet.session.cookie.name}") String name,
            @Value("${server.servlet.session.cookie.secure:false}") boolean alwaysSecure) {
        DefaultCookieSerializer cookies = new DefaultCookieSerializer();
        cookies.setCookieName(name);
        cookies.setCookiePath("/");
        cookies.setUseHttpOnlyCookie(true);
        cookies.setSameSite("Lax");
        if (alwaysSecure) {
            cookies.setUseSecureCookie(true);
        }
        return cookies;
    }
}
