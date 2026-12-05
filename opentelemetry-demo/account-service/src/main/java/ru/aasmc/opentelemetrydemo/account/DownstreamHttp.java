package ru.aasmc.opentelemetrydemo.account;

import java.net.SocketTimeoutException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

final class DownstreamHttp {

    private DownstreamHttp() {}

    static RestClient restClient(RestClient.Builder builder, AccountDownstreamProperties.HttpClient properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        return builder.baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    static DownstreamCallException translate(String service, RestClientException exception) {
        Throwable cause = exception;
        boolean timeout = false;
        while (cause != null) {
            if (cause instanceof SocketTimeoutException) {
                timeout = true;
                break;
            }
            cause = cause.getCause();
        }
        return new DownstreamCallException(service, timeout, exception);
    }
}
