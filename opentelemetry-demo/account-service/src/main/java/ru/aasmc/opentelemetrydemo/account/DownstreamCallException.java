package ru.aasmc.opentelemetrydemo.account;

public final class DownstreamCallException extends RuntimeException {

    private final String service;
    private final boolean timeout;

    DownstreamCallException(String service, boolean timeout, Throwable cause) {
        super((timeout ? "Timeout calling " : "Unavailable downstream service ") + service, cause);
        this.service = service;
        this.timeout = timeout;
    }

    public String service() {
        return service;
    }

    public boolean timeout() {
        return timeout;
    }
}
