package com.OnETA.security;

import com.OnETA.common.exception.GlobalExceptionHandler;
import com.OnETA.config.SecurityConfig;
import com.OnETA.config.SwaggerConfig;
import com.OnETA.controller.RootController;
import com.OnETA.entity.Role;
import com.OnETA.repository.UserRepository;
import com.OnETA.service.AuthService;
import com.OnETA.service.CustomOAuth2UserService;
import com.OnETA.service.OAuth2CodeStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@SpringBootTest(
        classes = ProductionWebSmokeTest.SmokeApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.profiles.active=",
                "spring.security.oauth2.client.registration.google.client-id=smoke-client-id",
                "spring.security.oauth2.client.registration.google.client-secret=smoke-client-secret",
                "spring.security.oauth2.client.registration.google.scope=profile,email",
                "jwt.secret=smoke-test-jwt-secret-key-at-least-32-bytes-long-123456",
                "jwt.access-expiration=3600000",
                "jwt.refresh-expiration=1209600000",
                "server.forward-headers-strategy=framework",
                "springdoc.api-docs.enabled=true",
                "springdoc.swagger-ui.enabled=true"
        }
)
class ProductionWebSmokeTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtProvider jwtProvider;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    @Test
    void rootGetAndHeadReturn200AndPostReturns405() throws Exception {
        HttpResponse<String> getRes = httpClient.send(
                HttpRequest.newBuilder(uri("/")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(getRes.statusCode()).isEqualTo(200);
        assertThat(getRes.body()).contains("\"code\":\"SUCCESS\"", "\"service\":\"OnETA\"", "\"status\":\"UP\"");

        HttpResponse<Void> headRes = httpClient.send(
                HttpRequest.newBuilder(uri("/")).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(headRes.statusCode()).isEqualTo(200);

        HttpResponse<String> postRes = httpClient.send(
                HttpRequest.newBuilder(uri("/")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(postRes.statusCode()).isEqualTo(405);
        assertThat(postRes.body()).contains("\"code\":\"C003\"");
    }

    @Test
    void unknownPermittedAndAuthenticatedPathsReturn404C008InsteadOf500() throws Exception {
        HttpResponse<String> faviconRes = httpClient.send(
                HttpRequest.newBuilder(uri("/favicon.ico")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(faviconRes.statusCode()).isEqualTo(404);
        assertThat(faviconRes.body()).contains("\"code\":\"C008\"");

        HttpResponse<String> authMissingRes = httpClient.send(
                HttpRequest.newBuilder(uri("/api/auth/does-not-exist")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(authMissingRes.statusCode()).isEqualTo(404);
        assertThat(authMissingRes.body()).contains("\"code\":\"C008\"");

        String token = jwtProvider.createAccessToken("smoke@on-eta.com", Role.USER.getKey());
        HttpResponse<String> authedMissingRes = httpClient.send(
                HttpRequest.newBuilder(uri("/api/does-not-exist"))
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(authedMissingRes.statusCode()).isEqualTo(404);
        assertThat(authedMissingRes.body()).contains("\"code\":\"C008\"");
    }

    @Test
    void corsPreflightReturns200AndUnauthenticatedMyPageReturns401() throws Exception {
        HttpResponse<String> preflightRes = httpClient.send(
                HttpRequest.newBuilder(uri("/api/auth/login"))
                        .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                        .header("Origin", "https://on-eta.com")
                        .header("Access-Control-Request-Method", "POST")
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(preflightRes.statusCode()).isEqualTo(200);
        assertThat(preflightRes.headers().firstValue("Access-Control-Allow-Origin"))
                .contains("https://on-eta.com");

        HttpResponse<String> myPageRes = httpClient.send(
                HttpRequest.newBuilder(uri("/api/mypage")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(myPageRes.statusCode()).isEqualTo(401);
        assertThat(myPageRes.body()).contains("\"code\":\"C007\"");
    }

    @Test
    void swaggerUiAndOpenApiDocsKeepWorkingWithoutExposingHiddenRoot() throws Exception {
        HttpResponse<String> docsRes = httpClient.send(
                HttpRequest.newBuilder(uri("/v3/api-docs")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(docsRes.statusCode()).isEqualTo(200);
        assertThat(docsRes.body()).contains("\"openapi\"");
        assertThat(docsRes.body()).doesNotContain("\"/\":");

        HttpResponse<String> swaggerRes = httpClient.send(
                HttpRequest.newBuilder(uri("/swagger-ui/index.html")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(swaggerRes.statusCode()).isEqualTo(200);
        assertThat(swaggerRes.body()).contains("swagger-ui");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://on-eta.com.evil.com/steal",
            "https://on-eta.com@evil.com/steal",
            "http://localhost.evil.com/steal",
            "oneta://oauth/callback-evil",
            "oneta://evil/callback"
    })
    void googleOAuthStartNeverSetsRedirectUriCookieForDisallowedTargets(String maliciousRedirect) throws Exception {
        String encoded = URLEncoder.encode(maliciousRedirect, StandardCharsets.UTF_8);
        HttpResponse<Void> res = httpClient.send(
                HttpRequest.newBuilder(uri("/oauth2/authorization/google?redirect_uri=" + encoded))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.discarding());

        assertThat(res.statusCode()).isEqualTo(302);
        assertThat(res.headers().firstValue("Location").orElse(""))
                .startsWith("https://accounts.google.com/o/oauth2/v2/auth");
        List<String> setCookies = res.headers().allValues("Set-Cookie");
        assertThat(setCookies).anyMatch(c -> c.startsWith("oauth2_auth_request="));
        assertThat(setCookies).noneMatch(c -> c.startsWith("redirect_uri="));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "oneta://oauth/callback",
            "https://on-eta.com/auth/callback",
            "https://www.on-eta.com/auth/callback",
            "http://localhost:8081/auth/callback"
    })
    void googleOAuthStartSetsRedirectUriCookieForAllowedTargets(String allowedRedirect) throws Exception {
        String encoded = URLEncoder.encode(allowedRedirect, StandardCharsets.UTF_8);
        HttpResponse<Void> res = httpClient.send(
                HttpRequest.newBuilder(uri("/oauth2/authorization/google?redirect_uri=" + encoded))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.discarding());

        assertThat(res.statusCode()).isEqualTo(302);
        List<String> setCookies = res.headers().allValues("Set-Cookie");
        assertThat(setCookies).anyMatch(c -> c.startsWith("redirect_uri=" + allowedRedirect + ";"));
    }

    @Test
    void forwardedHttpsHeadersPreserveExternalCallbackOriginOnOAuthStart() throws Exception {
        String encoded = URLEncoder.encode("https://on-eta.com/auth/callback", StandardCharsets.UTF_8);
        HttpResponse<Void> res = httpClient.send(
                HttpRequest.newBuilder(uri("/oauth2/authorization/google?redirect_uri=" + encoded))
                        .header("X-Forwarded-Proto", "https")
                        .header("X-Forwarded-Host", "api.on-eta.com")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.discarding());

        assertThat(res.statusCode()).isEqualTo(302);
        String location = res.headers().firstValue("Location").orElse("");
        assertThat(location).startsWith("https://accounts.google.com/o/oauth2/v2/auth");
        var queryParams = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
        assertThat(queryParams.getFirst("redirect_uri"))
                .isEqualTo("https://api.on-eta.com/login/oauth2/code/google");
        assertThat(queryParams.getFirst("prompt")).isEqualTo("select_account");
        assertThat(res.headers().allValues("Set-Cookie"))
                .anyMatch(c -> c.startsWith("redirect_uri=https://on-eta.com/auth/callback;"));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.JndiDataSourceAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.XADataSourceAutoConfiguration",
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
            "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
            "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
            "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
            "org.springframework.boot.data.redis.autoconfigure.DataRedisReactiveAutoConfiguration",
            "org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration",
            "org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration",
            "org.springframework.boot.mail.autoconfigure.MailSenderValidatorAutoConfiguration"
    })
    @Import({
            SecurityConfig.class,
            SwaggerConfig.class,
            RootController.class,
            GlobalExceptionHandler.class,
            CustomAuthenticationEntryPoint.class,
            CustomAccessDeniedHandler.class,
            JwtProvider.class,
            OAuth2RedirectUriValidator.class,
            CookieAuthorizationRequestRepository.class,
            OAuth2SuccessHandler.class,
            OAuth2FailureHandler.class
    })
    static class SmokeApp {

        @Bean
        CustomOAuth2UserService customOAuth2UserService() {
            return mock(CustomOAuth2UserService.class);
        }

        @Bean
        AuthService authService() {
            return mock(AuthService.class);
        }

        @Bean
        UserRepository userRepository() {
            return mock(UserRepository.class);
        }

        @Bean
        OAuth2CodeStore oAuth2CodeStore() {
            return mock(OAuth2CodeStore.class);
        }
    }
}
