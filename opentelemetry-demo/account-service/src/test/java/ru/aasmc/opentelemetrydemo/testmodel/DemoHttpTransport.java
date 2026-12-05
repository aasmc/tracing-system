package ru.aasmc.opentelemetrydemo.testmodel;

import java.net.URI;

public interface DemoHttpTransport {

    HttpResponse post(URI uri, Object request);

    record HttpResponse(int statusCode, Object body) {}
}
