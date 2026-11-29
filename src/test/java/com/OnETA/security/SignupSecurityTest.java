package com.OnETA.security;

import com.OnETA.dto.auth.SignupResponseDto;
import com.OnETA.dto.auth.TokenResponseDto;
import com.OnETA.entity.Role;
import com.OnETA.entity.User;
import com.OnETA.repository.UserRepository;
import com.OnETA.service.AuthService;
import com.OnETA.service.CustomOAuth2UserService;
import com.OnETA.service.OAuth2CodeStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.Map;
import java.util.Optional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SignupSecurityTest {
    @AfterEach
    void clearContext() { SecurityContextHolder.clearContext(); }

    @Test
    void onlyUserAccessTokenAuthenticatesProtectedRequests() throws Exception {
        JwtProvider jwt = new JwtProvider();
        ReflectionTestUtils.setField(jwt, "secretKeyString", "a-long-test-secret-with-at-least-32-bytes-1234567890");
        ReflectionTestUtils.setField(jwt, "accessTokenValidTime", 60000L);
        ReflectionTestUtils.setField(jwt, "refreshTokenValidTime", 60000L);
        jwt.init();
        String guest = jwt.createAccessToken("test@example.com", Role.GUEST.getKey());
        String refresh = jwt.createRefreshToken("test@example.com");
        for (String token : new String[]{guest, refresh}) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("Authorization", "Bearer " + token);
            new JwtFilter(jwt).doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + jwt.createAccessToken("test@example.com", Role.USER.getKey()));
        new JwtFilter(jwt).doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("test@example.com");
    }

    @Test
    @SuppressWarnings("unchecked")
    void newSocialUserReceivesOnlyTemporaryId() throws Exception {
        AuthService auth = mock(AuthService.class);
        UserRepository users = mock(UserRepository.class);
        OAuth2CodeStore codeStore = mock(OAuth2CodeStore.class);
        CookieAuthorizationRequestRepository cookieRepo = mock(CookieAuthorizationRequestRepository.class);
        OAuth2User principal = mock(OAuth2User.class);
        when(principal.getAttribute("email")).thenReturn("test@example.com");
        when(principal.getAttribute("email_verified")).thenReturn(true);
        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(principal);
        when(auth.startSocialSignup("test@example.com")).thenReturn(new SignupResponseDto("temporary", 900));
        when(codeStore.generateCode(anyMap())).thenReturn("signup-code");

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setServerName("api.on-eta.com");
        MockHttpServletResponse response = new MockHttpServletResponse();
        new OAuth2SuccessHandler(auth, users, codeStore, cookieRepo, new OAuth2RedirectUriValidator())
                .onAuthenticationSuccess(request, response, authentication);

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(codeStore).generateCode(payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .containsEntry("tempId", "temporary")
                .doesNotContainKeys("accessToken", "refreshToken");
        assertThat(response.getRedirectedUrl()).isEqualTo("https://on-eta.com/auth/callback?code=signup-code");
        verify(auth, never()).loginSocialUser(anyString());
        verify(users, never()).save(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void registeredSocialUserReceivesTokensThroughAuthService() throws Exception {
        AuthService auth = mock(AuthService.class);
        UserRepository users = mock(UserRepository.class);
        OAuth2CodeStore codeStore = mock(OAuth2CodeStore.class);
        CookieAuthorizationRequestRepository cookieRepo = mock(CookieAuthorizationRequestRepository.class);
        OAuth2User principal = mock(OAuth2User.class);
        when(principal.getAttribute("email")).thenReturn("test@example.com");
        when(principal.getAttribute("email_verified")).thenReturn(true);
        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(principal);
        when(users.findByEmail("test@example.com")).thenReturn(Optional.of(User.builder().role(Role.USER).build()));
        when(auth.loginSocialUser("test@example.com")).thenReturn(new TokenResponseDto("access", "refresh"));
        when(codeStore.generateCode(anyMap())).thenReturn("login-code");

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setServerName("api.on-eta.com");
        MockHttpServletResponse response = new MockHttpServletResponse();
        new OAuth2SuccessHandler(auth, users, codeStore, cookieRepo, new OAuth2RedirectUriValidator())
                .onAuthenticationSuccess(request, response, authentication);

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(codeStore).generateCode(payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .containsEntry("accessToken", "access")
                .containsEntry("refreshToken", "refresh")
                .doesNotContainKey("tempId");
        assertThat(response.getRedirectedUrl()).isEqualTo("https://on-eta.com/auth/callback?code=login-code");
        verify(auth, never()).startSocialSignup(anyString());
    }

    @Test
    void unverifiedSocialEmailIsRejected() {
        OAuth2User principal = mock(OAuth2User.class);
        when(principal.getAttribute("email")).thenReturn("test@example.com");
        assertThatThrownBy(() -> CustomOAuth2UserService.requireVerifiedEmail(principal))
                .isInstanceOf(OAuth2AuthenticationException.class);
    }
}
