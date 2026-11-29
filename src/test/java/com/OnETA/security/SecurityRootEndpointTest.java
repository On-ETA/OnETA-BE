package com.OnETA.security;

import com.OnETA.common.exception.GlobalExceptionHandler;
import com.OnETA.config.SecurityConfig;
import com.OnETA.controller.RootController;
import com.OnETA.service.CustomOAuth2UserService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(classes = SecurityRootEndpointTest.TestWebSecurityConfig.class)
@TestPropertySource(properties = {
        "jwt.secret=test-secret-key-for-security-root-endpoint-tests-1234567890",
        "jwt.access-expiration=3600000",
        "jwt.refresh-expiration=1209600000"
})
class SecurityRootEndpointTest {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        this.mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    @Test
    void apiRootReturns200InsteadOf500() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.service").value("OnETA"))
                .andExpect(jsonPath("$.data.status").value("UP"));
    }

    @Test
    void missingPermittedResourceReturns404C008InsteadOf500() throws Exception {
        mvc.perform(get("/favicon.ico"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("C008"));

        mvc.perform(get("/api/auth/nonexistent"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("C008"));
    }

    @Test
    void loginCorsPreflightReturns200() throws Exception {
        mvc.perform(options("/api/auth/login")
                        .header("Origin", "https://on-eta.com")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://on-eta.com"));
    }

    @Test
    void unauthenticatedMyPageRequestReturns401() throws Exception {
        mvc.perform(get("/api/mypage"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("C007"));
    }

    @Test
    void oauthAuthorizationRejectsDisallowedRedirectUriCookieAndAllowsValidOne() throws Exception {
        MvcResult maliciousResult = mvc.perform(get("/oauth2/authorization/google")
                        .param("redirect_uri", "https://on-eta.com.evil.com/steal"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        Cookie maliciousCookie = maliciousResult.getResponse()
                .getCookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME);
        assertThat(maliciousCookie).isNull();

        MvcResult validResult = mvc.perform(get("/oauth2/authorization/google")
                        .param("redirect_uri", "oneta://oauth/callback"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        Cookie validCookie = validResult.getResponse()
                .getCookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME);
        assertThat(validCookie).isNotNull();
        assertThat(validCookie.getValue()).isEqualTo("oneta://oauth/callback");
    }

    @Configuration
    @EnableWebMvc
    @Import({
            SecurityConfig.class,
            RootController.class,
            GlobalExceptionHandler.class,
            CustomAuthenticationEntryPoint.class,
            CustomAccessDeniedHandler.class,
            OAuth2RedirectUriValidator.class,
            CookieAuthorizationRequestRepository.class
    })
    static class TestWebSecurityConfig implements WebMvcConfigurer {

        @Override
        public void addResourceHandlers(ResourceHandlerRegistry registry) {
            registry.addResourceHandler("/**").addResourceLocations("classpath:/static/");
        }

        @Bean
        CustomOAuth2UserService customOAuth2UserService() {
            return mock(CustomOAuth2UserService.class);
        }

        @Bean
        OAuth2SuccessHandler oAuth2SuccessHandler() {
            return mock(OAuth2SuccessHandler.class);
        }

        @Bean
        OAuth2FailureHandler oAuth2FailureHandler() {
            return mock(OAuth2FailureHandler.class);
        }

        @Bean
        static PropertySourcesPlaceholderConfigurer propertySourcesPlaceholderConfigurer() {
            return new PropertySourcesPlaceholderConfigurer();
        }

        @Bean
        JwtProvider jwtProvider() {
            return new JwtProvider();
        }

        @Bean
        ClientRegistrationRepository clientRegistrationRepository() {
            ClientRegistration google = ClientRegistration.withRegistrationId("google")
                    .clientId("test-client-id")
                    .clientSecret("test-client-secret")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .scope("profile", "email")
                    .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                    .tokenUri("https://oauth2.googleapis.com/token")
                    .userInfoUri("https://www.googleapis.com/oauth2/v3/userinfo")
                    .userNameAttributeName("sub")
                    .clientName("Google")
                    .build();
            return new InMemoryClientRegistrationRepository(google);
        }
    }
}
