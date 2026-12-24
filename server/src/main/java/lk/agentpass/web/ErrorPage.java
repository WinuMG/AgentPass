package lk.agentpass.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorViewResolver;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.ModelAndView;

/**
 * What a browser shows when an address does not exist or a page fails: the React app, whose {@code NotFoundPage} takes
 * every address it does not know, instead of Spring Boot's "Whitelabel Error Page". The status stays what it was, and
 * a program (no {@code text/html} in {@code Accept}) still gets JSON.
 */
@Component
class ErrorPage implements ErrorViewResolver {

    private static final MediaType HTML = new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);

    private final Resource page;

    ErrorPage(@Value("classpath:/static/index.html") Resource page) {
        this.page = page;
    }

    @Override
    public ModelAndView resolveErrorView(HttpServletRequest request, HttpStatus status, Map<String, Object> model) {
        return page.exists() ? new ModelAndView(this::write) : null;
    }

    /** Written here and not forwarded: a forward keeps the method, and static files refuse a POST. */
    private void write(Map<String, ?> model, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        response.setContentType(HTML.toString());
        try (InputStream html = page.getInputStream()) {
            html.transferTo(response.getOutputStream());
        }
    }
}
