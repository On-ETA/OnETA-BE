package com.OnETA.security;

import com.OnETA.dto.auth.SignupResponseDto;
import com.OnETA.dto.auth.TokenResponseDto;
import com.OnETA.entity.Role;
import com.OnETA.repository.UserRepository;
import com.OnETA.service.AuthService;
import com.OnETA.service.CustomOAuth2UserService;
import com.OnETA.service.OAuth2CodeStore;
import com.OnETA.util.CookieUtils;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2SuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private static final URI LOCAL_DEFAULT_TARGET_URI = URI.create("http://localhost:8080/swagger-ui/index.html");
    private static final URI PROD_DEFAULT_TARGET_URI = URI.create("https://on-eta.com/auth/callback");

    private final AuthService authService;
    private final UserRepository userRepository;
    private final OAuth2CodeStore oAuth2CodeStore;
    private final CookieAuthorizationRequestRepository cookieAuthorizationRequestRepository;
    private final OAuth2RedirectUriValidator redirectUriValidator;

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication
    ) throws IOException {

        String email = CustomOAuth2UserService.requireVerifiedEmail(
                (OAuth2User) authentication.getPrincipal()
        );

        boolean registered = userRepository.findByEmail(email)
                .filter(user -> user.getRole() == Role.USER)
                .isPresent();

        Map<String, Object> data = new HashMap<>();

        if (registered) {
            TokenResponseDto tokens = authService.loginSocialUser(email);
            data.put("accessToken", tokens.getAccessToken());
            data.put("refreshToken", tokens.getRefreshToken());
        } else {
            SignupResponseDto signup = authService.startSocialSignup(email);
            data.put("tempId", signup.tempId());
            // 프론트 요청 구조 (필요시 expiresInSeconds 포함 가능)
        }

        String code = oAuth2CodeStore.generateCode(data);
        String targetUrl = determineTargetUrl(request, response, code);

        // 쿠키 클리어
        cookieAuthorizationRequestRepository.removeAuthorizationRequestCookies(request, response);

        getRedirectStrategy().sendRedirect(request, response, targetUrl);
    }

    protected String determineTargetUrl(HttpServletRequest request, HttpServletResponse response, String code) {
        URI targetUri = resolveTargetUri(request);
        String encodedCode = code == null ? "" : UriUtils.encodeQueryParam(code, StandardCharsets.UTF_8);

        return UriComponentsBuilder.fromUri(targetUri)
                .replaceQueryParam("code", encodedCode)
                .build(true)
                .toUriString();
    }

    private URI resolveTargetUri(HttpServletRequest request) {
        Optional<String> redirectUri = CookieUtils.getCookie(request, CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME)
                .map(Cookie::getValue);

        if (redirectUri.isPresent()) {
            Optional<URI> validated = redirectUriValidator.validateAndParse(redirectUri.get());
            if (validated.isPresent()) {
                return validated.get();
            }
            log.warn("Rejected disallowed OAuth2 redirect_uri cookie; falling back to default callback");
        }

        if ("localhost".equalsIgnoreCase(request.getServerName())) {
            return LOCAL_DEFAULT_TARGET_URI;
        }
        return PROD_DEFAULT_TARGET_URI;
    }
}
