package io.sovereign.app.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Where the read-only console lives.
 *
 * The console is a static bundle built into this jar under {@code static/console}, so Spring's own
 * resource handling serves it and the two share one origin. That is deliberate rather than
 * incidental: a separately hosted console would need CORS configured on every endpoint, and a
 * service that permits cross-origin writes is a different security proposition from one that does
 * not. There is no CORS configuration anywhere in Sovereign because there is no second origin.
 *
 * <p>All this class adds is the courtesy redirects. Opening the service's root in a browser should
 * land on the console rather than on a 404, and {@code /console} should behave like
 * {@code /console/} the way every reader expects a directory URL to.
 *
 * <p>When the console has not been built — which is every local {@code mvn spring-boot:run}, since
 * the bundle is produced by the Docker build — these redirects resolve to nothing and return 404.
 * That is the right outcome: the API is unaffected, and {@code npm run dev} serves the console on
 * its own port against this service anyway.
 */
@Configuration
public class ConsoleRouting implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/", "/console/index.html");
        registry.addRedirectViewController("/console", "/console/index.html");
        registry.addRedirectViewController("/console/", "/console/index.html");
    }
}
