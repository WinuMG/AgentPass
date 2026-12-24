package lk.agentpass.web;

import java.time.Duration;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Serves the React user pages, which are built into {@code classpath:/static} (see {@code pom.xml}).
 *
 * <p>The pages come from AgentPass itself, on the same origin as the API, so the session cookie, the CSRF cookie and
 * later the {@code /authorize → /login} redirect work without any cross-site setup.
 */
@Configuration(proxyBeanMethods = false)
public class WebConfig implements WebMvcConfigurer {

    /**
     * Every page route gets {@code index.html}; React Router then shows the right page. The bare address leads to the
     * account page, which asks for a login when there is none.
     */
    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/", "/account");
        SpaPages.ROUTES.forEach(route -> registry.addViewController(route).setViewName("forward:/index.html"));
    }

    /**
     * Vite puts a content hash in every file name under {@code /assets/}, so those files never change and browsers
     * may keep them for a year. {@code index.html} is not cached, so a new release is picked up at once.
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/assets/**")
                .addResourceLocations("classpath:/static/assets/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
    }
}
