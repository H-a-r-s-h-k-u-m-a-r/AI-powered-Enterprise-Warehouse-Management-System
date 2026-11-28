package com.warehouseos.operations;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.invalid;

@Component
@Profile("local")
class OperationsHttp {
    static final int LIMIT=524288;
    record Response(int status,byte[] body,String ack,UUID correlation) {
        boolean success() { return status>=200 && status<300; }
    }
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER).proxy(ProxySelector.of(null)).build();
    private final ServletWebServerApplicationContext application;
    private final ObjectMapper json;
    private final String issuer;
    private final String serviceId;
    private final String serviceSecret;
    private final Environment environment;

    OperationsHttp(ServletWebServerApplicationContext application,ObjectMapper json,Environment environment,@Value("${warehouse.oidc.issuer}") String issuer,
            @Value("${warehouse.operations.client-id:}") String serviceId,@Value("${warehouse.operations.client-secret:}") String serviceSecret) {
        this.application=application;this.json=json;this.environment=environment;
        this.issuer=issuer;this.serviceId=serviceId;this.serviceSecret=serviceSecret;
    }

    String workerToken() throws IOException,InterruptedException {
        if (serviceId.isBlank() || serviceSecret.isBlank()) throw new IOException("SERVICE_IDENTITY_UNAVAILABLE");
        var request=HttpRequest.newBuilder(URI.create(issuer+"/protocol/openid-connect/token"))
                .timeout(Duration.ofSeconds(5)).header("Content-Type","application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&client_id="+encode(serviceId)
                        +"&client_secret="+encode(serviceSecret))).build();
        var response=send(request);
        if (!response.success()) throw new IOException("SERVICE_AUTHENTICATION_FAILED");
        var token=json.readTree(response.body()).path("access_token");
        if (!token.isString() || token.asString().isBlank()) throw new IOException("SERVICE_AUTHENTICATION_FAILED");
        return token.asString();
    }

    Response business(String method,String path,String body,String token,String key,String version) throws IOException,InterruptedException {
        if (!path.startsWith("/api/v1/") || path.startsWith("//") || path.contains("..") || path.indexOf('\\')>=0) {
            throw new IllegalArgumentException("Invalid internal business path");
        }
        var target=URI.create("http://127.0.0.1:"+application.getWebServer().getPort()+path);
        var request=HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(20)).header("Authorization","Bearer "+token);
        if (key!=null) request.header("Idempotency-Key",key);
        if (version!=null) request.header("If-Match","\""+version+"\"");
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body));
        if (body!=null) request.header("Content-Type","application/json");
        return send(request.build());
    }

    URI endpoint(String reference) {
        if (reference==null || !reference.matches("[A-Z][A-Z0-9_]{0,63}")) throw invalid("Use an approved destination reference.");
        String value=environment.getProperty("WAREHOUSE_ENDPOINT_"+reference);
        if (value==null) throw invalid("The destination reference is not approved in the local environment.");
        URI address;
        try { address=URI.create(value); } catch (IllegalArgumentException malformed) { throw invalid("The approved destination is invalid."); }
        if (!"http".equals(address.getScheme()) || !"127.0.0.1".equals(address.getHost()) || address.getPort()<1024
                || address.getPort()==application.getWebServer().getPort() || address.getRawUserInfo()!=null
                || address.getRawQuery()!=null || address.getRawFragment()!=null || address.getRawPath()==null
                || !address.getRawPath().matches("/[A-Za-z0-9/_-]{1,160}")) {
            throw invalid("The local transport requires an approved literal loopback receiver.");
        }
        return address;
    }

    Response deliver(String reference,String secretRef,int timeout,String body,String eventId,UUID correlation)
            throws IOException,InterruptedException {
        var request=HttpRequest.newBuilder(endpoint(reference)).timeout(Duration.ofSeconds(timeout))
                .header("Content-Type","application/json").header("Idempotency-Key",eventId)
                .header("X-WarehouseOS-Event-ID",eventId).header("X-Correlation-ID",correlation.toString());
        if (secretRef!=null) {
            if (!secretRef.matches("[A-Z][A-Z0-9_]{0,63}")) throw new IOException("ENDPOINT_UNAVAILABLE");
            var secret=System.getenv("WAREHOUSE_ENDPOINT_SECRET_"+secretRef);
            if (secret==null || !secret.matches("[A-Za-z0-9._~+/-]{1,512}")) throw new IOException("ENDPOINT_UNAVAILABLE");
            request.header("Authorization","Bearer "+secret);
        }
        return send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private Response send(HttpRequest request) throws IOException,InterruptedException {
        var pending=client.sendAsync(request,ignored->new BoundedBody());
        try {
            var response=pending.get(request.timeout().orElse(Duration.ofSeconds(20)).toMillis(),TimeUnit.MILLISECONDS);
            UUID correlation=response.headers().firstValue("X-Correlation-ID")
                    .filter(value->value.matches("[a-fA-F0-9-]{36}")).map(OperationsHttp::uuid).orElse(null);
            return new Response(response.statusCode(),response.body(),response.headers().firstValue("X-WarehouseOS-Acknowledgement").orElse(null),correlation);
        } catch (TimeoutException | ExecutionException unavailable) {
            pending.cancel(true);
            throw new IOException("HTTP_RESPONSE_UNAVAILABLE",unavailable);
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            throw interrupted;
        }
    }

    private static UUID uuid(String value) {
        try { return UUID.fromString(value); } catch (IllegalArgumentException malformed) { return null; }
    }

    private static class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate=HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long size;
        @Override public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription=subscription;
            delegate.onSubscribe(subscription);
        }
        @Override public void onNext(List<ByteBuffer> data) {
            size+=data.stream().mapToLong(ByteBuffer::remaining).sum();
            if (size<=LIMIT) delegate.onNext(data);
            else {
                subscription.cancel();
                delegate.onError(new IOException("RESPONSE_LIMIT_EXCEEDED"));
            }
        }
        @Override public void onError(Throwable failure) { delegate.onError(failure); }
        @Override public void onComplete() { delegate.onComplete(); }
    }

    private static String encode(String input) { return URLEncoder.encode(input,StandardCharsets.UTF_8); }
}
