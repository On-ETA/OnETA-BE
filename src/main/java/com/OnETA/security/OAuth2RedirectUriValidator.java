package com.OnETA.security;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class OAuth2RedirectUriValidator {

    private static final String MOBILE_SCHEME = "oneta";
    private static final String MOBILE_HOST = "oauth";
    private static final String MOBILE_CALLBACK_PATH = "/callback";

    private static final Set<String> ALLOWED_HTTPS_HOSTS = Set.of(
            "on-eta.com",
            "www.on-eta.com",
            "api.on-eta.com"
    );

    private static final String LOCAL_HOST = "localhost";

    public boolean isValid(String rawUri) {
        return validateAndParse(rawUri).isPresent();
    }

    public Optional<URI> validateAndParse(String rawUri) {
        if (rawUri == null || rawUri.isEmpty() || containsDisallowedRawCharacters(rawUri)) {
            return Optional.empty();
        }

        URI uri;
        try {
            uri = URI.create(rawUri);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }

        if (!uri.isAbsolute() || uri.isOpaque()) {
            return Optional.empty();
        }

        if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            return Optional.empty();
        }

        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null || host.isEmpty()) {
            return Optional.empty();
        }

        if (!rawUri.regionMatches(true, 0, scheme + "://", 0, scheme.length() + 3)) {
            return Optional.empty();
        }

        int port = uri.getPort();
        String rawAuthority = uri.getRawAuthority();
        String expectedAuthority = (port == -1) ? host : host + ":" + port;
        if (!expectedAuthority.equalsIgnoreCase(rawAuthority)) {
            return Optional.empty();
        }

        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        String rawPath = uri.getRawPath();
        String rawQuery = uri.getRawQuery();

        if (hasMalformedOrControlPercentEncoding(rawPath)
                || hasMalformedOrControlPercentEncoding(rawQuery)) {
            return Optional.empty();
        }

        if (MOBILE_SCHEME.equals(normalizedScheme)) {
            if (MOBILE_HOST.equals(normalizedHost)
                    && port == -1
                    && MOBILE_CALLBACK_PATH.equals(rawPath)) {
                return Optional.of(uri);
            }
            return Optional.empty();
        }

        if ("https".equals(normalizedScheme)) {
            if (ALLOWED_HTTPS_HOSTS.contains(normalizedHost)
                    && (port == -1 || port == 443)
                    && isSafeWebPath(rawPath)) {
                return Optional.of(uri);
            }
            return Optional.empty();
        }

        if ("http".equals(normalizedScheme)) {
            if (LOCAL_HOST.equals(normalizedHost)
                    && (port == -1 || (port >= 1 && port <= 65535))
                    && isSafeWebPath(rawPath)) {
                return Optional.of(uri);
            }
            return Optional.empty();
        }

        return Optional.empty();
    }

    private boolean containsDisallowedRawCharacters(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c >= 0x7F) {
                return true;
            }
            switch (c) {
                case '\\', '#', '"', '\'', ';', ',', '<', '>', '{', '}' -> {
                    return true;
                }
                default -> {
                }
            }
        }
        return false;
    }

    private boolean isSafeWebPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return true;
        }
        if (!rawPath.startsWith("/") || rawPath.contains("//")) {
            return false;
        }

        String lower = rawPath.toLowerCase(Locale.ROOT);
        if (lower.contains("%2f") || lower.contains("%5c") || lower.contains("%2e")) {
            return false;
        }

        for (String segment : rawPath.split("/")) {
            if (".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasMalformedOrControlPercentEncoding(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '%') {
                if (i + 2 >= value.length()) {
                    return true;
                }
                int hi = Character.digit(value.charAt(i + 1), 16);
                int lo = Character.digit(value.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    return true;
                }
                int decodedByte = (hi << 4) | lo;
                if (decodedByte <= 0x1F || decodedByte == 0x7F) {
                    return true;
                }
                i += 2;
            }
        }
        return false;
    }
}
