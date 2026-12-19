package com.example.chatapp.core.network;

import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;

public final class ApiClient {
    // Authentication requests must never follow redirects or replay credentials automatically.
    public static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS)
            .build();

    private ApiClient() {}
}
