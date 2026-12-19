package com.example.chatapp.core.utils;

import java.net.URI;

public final class Constants {
    // ChatData appends the API path. Never take the origin from launcher extras.
    public static final URI BACKEND_ORIGIN = URI.create("https://api.hackerlo.online");

    private Constants() {}
}
