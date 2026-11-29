package com.OnETA.security;

import com.OnETA.dto.auth.TokenResponseDto;
import com.OnETA.entity.Role;
import com.OnETA.entity.User;
import com.OnETA.repository.UserRepository;
import com.OnETA.service.AuthService;
import com.OnETA.service.OAuth2CodeStore;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.user.OAuth2User;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OAuth2RedirectUriValidationTest {

    private final OAuth2RedirectUriValidator validator = new OAuth2RedirectUriValidator();

    @ParameterizedTest
    @ValueSource(strings = {
            "oneta://oauth/callback",
            "https://on-eta.com",
            "https://on-eta.com/",
            "https://on-eta.com/auth/callback",
            "https://on-eta.com/auth/callback?next=%2Fmypage",
            "https://on-eta.com:443/auth/callback",
            "https://www.on-eta.com/auth/callback",
            "https://api.on-eta.com/swagger-ui/index.html",
            "http://localhost",
            "http://localhost:8080/swagger-ui/index.html",
            "http://localhost:8081/auth/callback",
            "http://localhost:3000/auth/callback"
    })
    void allowsLegitimateOnEtaCallbacks(String uri) {
        assertThat(validator.isValid(uri)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ",
            "https://on-eta.com.evil.com/auth/callback",
            "https://on-eta.com-evil.com/auth/callback",
            "https://on-eta.com@evil.com/auth/callback",
            "https://on-eta.com:443@evil.com/auth/callback",
            "https://on-eta.com:8443/auth/callback",
            "https://on-eta.com\\@evil.com/auth/callback",
            "https://on-eta.com%40evil.com/auth/callback",
            "https://api.on-eta.com.evil.com/callback",
            "https://api.on-eta.com@evil.com/callback",
            "https://evil.on-eta.com/auth/callback",
            "https://on-eta.com./auth/callback",
            "http://on-eta.com/auth/callback",
            "http://www.on-eta.com/auth/callback",
            "http://api.on-eta.com/swagger-ui/index.html",
            "http://localhost.evil.com/auth/callback",
            "http://localhost-evil.com/auth/callback",
            "http://localhost@evil.com/auth/callback",
            "http://localhost:8080@evil.com/auth/callback",
            "http://localhost:0/auth/callback",
            "http://localhost:08080/auth/callback",
            "https://localhost:8080/auth/callback",
            "oneta://oauth/callback.evil",
            "oneta://oauth/callback-evil",
            "oneta://oauth/callback/extra",
            "oneta://oauth/callback/",
            "oneta://oauth",
            "oneta://evil/callback",
            "oneta://oauth.evil/callback",
            "oneta://oauth:8080/callback",
            "oneta://oauth@evil.com/callback",
            "oneta://anything",
            "oneta:oauth/callback",
            "https://on-eta.com//evil.com",
            "https://on-eta.com/auth/../evil",
            "https://on-eta.com/auth/./callback",
            "https://on-eta.com/auth/%2e%2e/evil",
            "https://on-eta.com/auth%2f..%2fevil",
            "https://on-eta.com/auth/callback#fragment",
            "https://on-eta.com/auth/callback%0d%0aSet-Cookie:a=b",
            "https://on-eta.com/auth/callback%ZZ",
            "https://on-eta.com/auth/callback?a=1;b=2",
            "https://on-eta.com/auth/{template}",
            "javascript:alert(1)",
            "//evil.com/auth/callback",
            "/auth/callback",
            "https://evil.com/auth/callback"
    })
    void rejectsPrefixBypassAndOutOfScopeCallbacks(String uri) {
        assertThat(validator.isValid(uri)).isFalse();
    }

    @Test
    void repositoryStoresOnlyValidRedirectUriAndClearsStaleCookieWhenInvalid() {
        CookieAuthorizationRequestRepository repository = new CookieAuthorizationRequestRepository(validator);
        OAuth2AuthorizationRequest authRequest = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                .clientId("client-id")
                .redirectUri("https://api.on-eta.com/login/oauth2/code/google")
                .state("state-1")
                .build();

        MockHttpServletRequest validRequest = new MockHttpServletRequest();
        validRequest.setParameter("redirect_uri", "oneta://oauth/callback");
        MockHttpServletResponse validResponse = new MockHttpServletResponse();
        repository.saveAuthorizationRequest(authRequest, validRequest, validResponse);

        Cookie savedCookie = validResponse.getCookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME);
        assertThat(savedCookie).isNotNull();
        assertThat(savedCookie.getValue()).isEqualTo("oneta://oauth/callback");
        assertThat(savedCookie.getMaxAge()).isGreaterThan(0);

        MockHttpServletRequest maliciousRequest = new MockHttpServletRequest();
        maliciousRequest.setCookies(new Cookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME, "oneta://oauth/callback"));
        maliciousRequest.setParameter("redirect_uri", "https://on-eta.com.evil.com/steal");
        MockHttpServletResponse maliciousResponse = new MockHttpServletResponse();
        repository.saveAuthorizationRequest(authRequest, maliciousRequest, maliciousResponse);

        Cookie clearedCookie = maliciousResponse.getCookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME);
        assertThat(clearedCookie).isNotNull();
        assertThat(clearedCookie.getMaxAge()).isZero();
        assertThat(clearedCookie.getValue()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://on-eta.com.evil.com/steal",
            "https://on-eta.com@evil.com/steal",
            "http://localhost.evil.com/steal",
            "oneta://oauth/callback-evil",
            "oneta://evil/callback"
    })
    void successHandlerRejectsTamperedRedirectCookieAndFallsBackSafely(String maliciousUri) throws Exception {
        AuthService auth = mock(AuthService.class);
        UserRepository users = mock(UserRepository.class);
        OAuth2CodeStore codeStore = mock(OAuth2CodeStore.class);
        CookieAuthorizationRequestRepository cookieRepo = mock(CookieAuthorizationRequestRepository.class);
        OAuth2SuccessHandler handler = new OAuth2SuccessHandler(auth, users, codeStore, cookieRepo, validator);

        OAuth2User principal = mock(OAuth2User.class);
        when(principal.getAttribute("email")).thenReturn("user@example.com");
        when(principal.getAttribute("email_verified")).thenReturn(true);
        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(principal);
        when(users.findByEmail("user@example.com")).thenReturn(Optional.of(User.builder().role(Role.USER).build()));
        when(auth.loginSocialUser("user@example.com")).thenReturn(new TokenResponseDto("access", "refresh"));
        when(codeStore.generateCode(anyMap())).thenReturn("one-time-code");

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setServerName("api.on-eta.com");
        request.setCookies(new Cookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME, maliciousUri));
        MockHttpServletResponse response = new MockHttpServletResponse();

        handler.onAuthenticationSuccess(request, response, authentication);

        assertThat(response.getRedirectedUrl()).isEqualTo("https://on-eta.com/auth/callback?code=one-time-code");
        verify(cookieRepo).removeAuthorizationRequestCookies(request, response);
    }

    @Test
    void successHandlerAllowsValidMobileAndWebCallbacksAndReplacesCodeParam() throws Exception {
        AuthService auth = mock(AuthService.class);
        UserRepository users = mock(UserRepository.class);
        OAuth2CodeStore codeStore = mock(OAuth2CodeStore.class);
        CookieAuthorizationRequestRepository cookieRepo = mock(CookieAuthorizationRequestRepository.class);
        OAuth2SuccessHandler handler = new OAuth2SuccessHandler(auth, users, codeStore, cookieRepo, validator);

        OAuth2User principal = mock(OAuth2User.class);
        when(principal.getAttribute("email")).thenReturn("user@example.com");
        when(principal.getAttribute("email_verified")).thenReturn(true);
        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(principal);
        when(users.findByEmail("user@example.com")).thenReturn(Optional.of(User.builder().role(Role.USER).build()));
        when(auth.loginSocialUser("user@example.com")).thenReturn(new TokenResponseDto("access", "refresh"));
        when(codeStore.generateCode(anyMap())).thenReturn("fresh-code");

        MockHttpServletRequest mobileRequest = new MockHttpServletRequest();
        mobileRequest.setServerName("api.on-eta.com");
        mobileRequest.setCookies(new Cookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME, "oneta://oauth/callback"));
        MockHttpServletResponse mobileResponse = new MockHttpServletResponse();

        handler.onAuthenticationSuccess(mobileRequest, mobileResponse, authentication);
        assertThat(mobileResponse.getRedirectedUrl()).isEqualTo("oneta://oauth/callback?code=fresh-code");

        MockHttpServletRequest webRequest = new MockHttpServletRequest();
        webRequest.setServerName("api.on-eta.com");
        webRequest.setCookies(new Cookie(
                CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME,
                "https://on-eta.com/auth/callback?next=%2Fmypage&code=attacker-code"));
        MockHttpServletResponse webResponse = new MockHttpServletResponse();

        handler.onAuthenticationSuccess(webRequest, webResponse, authentication);
        assertThat(webResponse.getRedirectedUrl())
                .isEqualTo("https://on-eta.com/auth/callback?next=%2Fmypage&code=fresh-code");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "oneta://evil/callback",
            "oneta://oauth/callback-evil",
            "https://on-eta.com.evil.com/login",
            "https://on-eta.com@evil.com/login",
            "http://localhost.evil.com/login"
    })
    void failureHandlerRejectsDisallowedRedirectCookieAndClearsRequestCookies(String maliciousUri) throws Exception {
        CookieAuthorizationRequestRepository cookieRepo = mock(CookieAuthorizationRequestRepository.class);
        OAuth2FailureHandler handler = new OAuth2FailureHandler(cookieRepo, validator);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME, maliciousUri));
        MockHttpServletResponse response = new MockHttpServletResponse();

        OAuth2AuthenticationException exception = new OAuth2AuthenticationException(
                new OAuth2Error("invalid_provider", null, null));

        handler.onAuthenticationFailure(request, response, exception);

        assertThat(response.getRedirectedUrl()).startsWith("https://on-eta.com?error=");
        assertThat(response.getRedirectedUrl()).doesNotContain("evil");
        assertThat(response.getCookie("oauth2_auth_error")).isNotNull();
        verify(cookieRepo).removeAuthorizationRequestCookies(request, response);
    }

    @Test
    void failureHandlerRedirectsToValidMobileDeepLinkWithError() throws Exception {
        CookieAuthorizationRequestRepository cookieRepo = mock(CookieAuthorizationRequestRepository.class);
        OAuth2FailureHandler handler = new OAuth2FailureHandler(cookieRepo, validator);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME, "oneta://oauth/callback"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        OAuth2AuthenticationException exception = new OAuth2AuthenticationException(
                new OAuth2Error("invalid_provider", "이미 등록된 이메일입니다.", null),
                "이미 등록된 이메일입니다.");

        handler.onAuthenticationFailure(request, response, exception);

        assertThat(response.getRedirectedUrl()).startsWith("oneta://oauth/callback?error=");
        verify(cookieRepo).removeAuthorizationRequestCookies(request, response);
    }
}
