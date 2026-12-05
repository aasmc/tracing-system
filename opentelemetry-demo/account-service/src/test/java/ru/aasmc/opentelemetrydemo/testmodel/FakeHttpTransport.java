package ru.aasmc.opentelemetrydemo.testmodel;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public final class FakeHttpTransport implements DemoHttpTransport {

    private final Deque<HttpResponse> responses = new ArrayDeque<>();
    private final List<HttpExchange> exchanges = new ArrayList<>();

    public synchronized void enqueue(int statusCode, Object body) {
        responses.addLast(new HttpResponse(statusCode, body));
    }

    @Override
    public synchronized HttpResponse post(URI uri, Object request) {
        exchanges.add(new HttpExchange(uri, request));
        if (responses.isEmpty()) {
            throw new IllegalStateException("No fake HTTP response configured for " + uri.getPath());
        }
        return responses.removeFirst();
    }

    public synchronized List<HttpExchange> exchanges() {
        return List.copyOf(exchanges);
    }

    public record HttpExchange(URI uri, Object request) {}
}
