package com.example.chatapp.core.utils;

import java.net.URI;

public final class Constants {
    // ChatData appends the API path. Never take the origin from launcher extras.
    public static final URI BACKEND_ORIGIN = URI.create("https://api.hackerlo.online");

    static {
        if (!"https".equals(BACKEND_ORIGIN.getScheme()) || BACKEND_ORIGIN.getHost() == null
                || BACKEND_ORIGIN.getUserInfo() != null || !BACKEND_ORIGIN.getPath().isEmpty()
                || BACKEND_ORIGIN.getQuery() != null || BACKEND_ORIGIN.getFragment() != null)
            throw new IllegalArgumentException("Invalid HTTPS backend origin");
    }

    private Constants() {}
}
