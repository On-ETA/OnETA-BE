package com.OnETA.security;

import com.OnETA.util.CookieUtils;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2FailureHandler implements AuthenticationFailureHandler {

    private static final String DEFAULT_ERROR_MESSAGE = "소셜 로그인에 실패했습니다.";
    private static final URI DEFAULT_FAILURE_TARGET_URI = URI.create("https://on-eta.com");

    private final CookieAuthorizationRequestRepository cookieAuthorizationRequestRepository;
    private final OAuth2RedirectUriValidator redirectUriValidator;

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception) throws IOException, ServletException {
        log.error("OAuth2 Login Failed: {}", exception.getMessage());

        String errorMessage = DEFAULT_ERROR_MESSAGE;

        // CustomOAuth2UserService에서 던진 에러 메시지 추출
        if (exception instanceof OAuth2AuthenticationException oauth2Exception
                && oauth2Exception.getError() != null
                && oauth2Exception.getError().getDescription() != null
                && !oauth2Exception.getError().getDescription().isBlank()) {
            errorMessage = oauth2Exception.getError().getDescription();
        }

        // 한글 에러 메시지 인코딩 (쿠키용)
        String encodedCookieErrorMessage = URLEncoder.encode(errorMessage, StandardCharsets.UTF_8);

        // 에러 메시지 담을 쿠키 생성 (이름: "oauth2_auth_error")
        Cookie errorCookie = new Cookie("oauth2_auth_error", encodedCookieErrorMessage);
        errorCookie.setPath("/"); // 모든 경로에서 쿠키 접근 가능
        errorCookie.setMaxAge(60); // 60초 후 자동 삭제
        errorCookie.setSecure(true);

        // Response에 쿠키 추가
        response.addCookie(errorCookie);

        // 쿠키에서 redirect_uri를 검증 후 이동 (실패 시에도 허용된 앱/웹으로만 복귀)
        URI targetUri = resolveTargetUri(request);
        cookieAuthorizationRequestRepository.removeAuthorizationRequestCookies(request, response);

        String encodedQueryErrorMessage = UriUtils.encodeQueryParam(errorMessage, StandardCharsets.UTF_8);
        String targetUrl = UriComponentsBuilder.fromUri(targetUri)
                .replaceQueryParam("error", encodedQueryErrorMessage)
                .build(true)
                .toUriString();

        response.sendRedirect(targetUrl);
    }

    private URI resolveTargetUri(HttpServletRequest request) {
        Optional<String> redirectUri = CookieUtils.getCookie(request, CookieAuthorizationRequestRepository.REDIRECT_URI_PARAM_COOKIE_NAME)
                .map(Cookie::getValue);

        if (redirectUri.isPresent()) {
            Optional<URI> validated = redirectUriValidator.validateAndParse(redirectUri.get());
            if (validated.isPresent()) {
                return validated.get();
            }
            log.warn("Rejected disallowed OAuth2 redirect_uri cookie on failure; falling back to default");
        }

        return DEFAULT_FAILURE_TARGET_URI;
    }
}
