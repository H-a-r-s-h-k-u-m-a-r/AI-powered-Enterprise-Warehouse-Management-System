package com.warehouseos.copilot;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("local")
class CopilotTransport {
    private static final int LIMIT=96*1024;
    private static final Set<String> ENGINE_ERRORS=Set.of("PROVIDER_TIMEOUT","PROVIDER_RATE_LIMIT","PROVIDER_UNAVAILABLE",
            "PROVIDER_UNCONFIGURED","PROVIDER_INVALID_OUTPUT","PROVIDER_UNAPPROVED_SELECTION","PROVIDER_OUTPUT_LIMIT",
            "PROVIDER_REQUEST_REJECTED","PROVIDER_AUTH_REJECTED","PROVIDER_MODEL_UNAVAILABLE");
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).proxy(ProxySelector.of(null)).build();
    private final ObjectMapper json;
    private final ServletWebServerApplicationContext app;
    private final int enginePort;
    private final String internalToken;

    record Response(int status,JsonNode body) {}
    static final class Failure extends RuntimeException {
        final String code;
        Failure(String code) {super(code);this.code=code;}
    }

    CopilotTransport(ObjectMapper json,ServletWebServerApplicationContext app,Environment environment) {
        this.enginePort=environment.getProperty("warehouse.copilot.engine-port",Integer.class,8093);
        if (enginePort<1024 || enginePort>65535) throw new IllegalArgumentException("Invalid local Copilot engine port");
        this.json=json;this.app=app;this.internalToken=environment.getProperty("warehouse.copilot.internal-token","");
    }

    CopilotContract.Plan plan(Map<String,Object> input) {
        if (!internalToken.matches("[A-Za-z0-9_.~-]{32,180}") || app.getWebServer().getPort()==enginePort) {
            throw new Failure("ENGINE_UNCONFIGURED");
        }
        long engineDeadline="GEMINI".equals(input.get("provider"))?12800:8800;
        var request=HttpRequest.newBuilder(local(enginePort,"/internal/plan")).timeout(Duration.ofMillis(engineDeadline))
                .header("Authorization","Bearer "+internalToken).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(input))).build();
        var response=send(request,"ENGINE");
        if (response.status()!=200) {
            String error=response.body().path("code").asString("");
            throw new Failure(ENGINE_ERRORS.contains(error)?error:"ENGINE_UNAVAILABLE");
        }
        try {return CopilotContract.parse(response.body());}
        catch (org.springframework.web.server.ResponseStatusException invalid) {throw new Failure("INVALID_ENGINE_PLAN");}
    }

    JsonNode sql(Map<String,Object> input,boolean proposal) {
        return sqlEngine(input,proposal?"/internal/sql/propose":"/internal/sql/validate",proposal?12800:2500);
    }

    JsonNode explainSql(Map<String,Object> input) {
        return sqlEngine(input,"/internal/sql/explain",12800);
    }

    JsonNode assessIncident(Map<String,Object> input) {
        return sqlEngine(input,"/internal/support/assess",12800);
    }

    JsonNode suggestRecovery(Map<String,Object> input) {
        return sqlEngine(input,"/internal/recovery/suggest",12800);
    }

    JsonNode predict(Map<String,Object> input,String operation) {
        return sqlEngine(input,"/internal/prediction/"+operation,"explain".equals(operation)?12800:3500);
    }

    private JsonNode sqlEngine(Map<String,Object> input,String path,long deadline) {
        if (!internalToken.matches("[A-Za-z0-9_.~-]{32,180}") || app.getWebServer().getPort()==enginePort) {
            throw new Failure("ENGINE_UNCONFIGURED");
        }
        var request=HttpRequest.newBuilder(local(enginePort,path)).timeout(Duration.ofMillis(deadline))
                .header("Authorization","Bearer "+internalToken).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(input))).build();
        var response=send(request,"ENGINE");
        if (response.status()!=200) {
            String code=response.body().path("code").asString("");
            throw new Failure(ENGINE_ERRORS.contains(code) || "SQL_UNSUPPORTED".equals(code)?code:"ENGINE_UNAVAILABLE");
        }
        return response.body();
    }

    Response businessRead(String path) {
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken actor)) {
            throw new AccessDeniedException("A signed operator identity is required.");
        }
        // Only the registry supplies fixed paths and validated, URI-encoded parameters.
        if (!path.startsWith("/api/v1/") || path.split("\\?",2)[0].contains("..") || path.indexOf('\\')>=0 || path.indexOf('#')>=0) {
            throw new Failure("INVALID_BUSINESS_PATH");
        }
        var request=HttpRequest.newBuilder(local(app.getWebServer().getPort(),path)).timeout(Duration.ofMillis(2500))
                .header("Authorization","Bearer "+actor.getToken().getTokenValue()).GET().build();
        return send(request,"BUSINESS");
    }

    private Response send(HttpRequest request,String origin) {
        var pending=http.sendAsync(request,ignored->new BoundedBody());
        try {
            var response=pending.get(request.timeout().orElseThrow().toMillis(),TimeUnit.MILLISECONDS);
            if (response.body().length==0) return new Response(response.statusCode(),json.createObjectNode());
            return new Response(response.statusCode(),json.readTree(response.body()));
        } catch (TimeoutException expiry) {
            pending.cancel(true);
            throw new Failure(origin+"_TIMEOUT");
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new Failure(origin+"_UNAVAILABLE");
        } catch (ExecutionException | tools.jackson.core.JacksonException unavailable) {
            pending.cancel(true);
            throw new Failure(origin+"_UNAVAILABLE");
        }
    }

    private static URI local(int port,String path) {return URI.create("http://127.0.0.1:"+port+path);}

    private static class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate=HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long bytes;
        @Override public CompletionStage<byte[]> getBody() {return delegate.getBody();}
        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription=subscription;delegate.onSubscribe(subscription);
        }
        @Override public void onNext(List<ByteBuffer> chunk) {
            bytes+=chunk.stream().mapToLong(ByteBuffer::remaining).sum();
            if (bytes<=LIMIT) delegate.onNext(chunk);
            else {
                subscription.cancel();
                delegate.onError(new IOException("Response body limit"));
            }
        }
        @Override public void onError(Throwable error) {delegate.onError(error);}
        @Override public void onComplete() {delegate.onComplete();}
    }
}
