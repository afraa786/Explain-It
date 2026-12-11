package io.explainit.inference;

import java.io.ByteArrayOutputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

final class CloudTransport {
    private static final int MAX_REQUEST = 16384;
    private static final int MAX_RESPONSE = 262144;
    private static final Pattern SECRET = Pattern.compile(
        "(?i)-----BEGIN [A-Z ]*PRIVATE KEY-----|\\b(?:sk-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9_]{20,}"
            + "|AKIA[A-Z0-9]{16})\\b|\\b(?:api[_-]?key|password|passwd|secret|access[_-]?token)"
            + "\\s*[:=]\\s*[\"'][^\"'\\r\\n]{4,}[\"']");
    private final CloudConfiguration config;
    private final CloudConsent consent;
    private final HttpClient client;
    private final Duration timeout;
    private final ObjectMapper mapper = JsonMapper.builder(
        JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    CloudTransport(CloudConfiguration config, CloudConsent consent, Duration connect, Duration timeout) {
        this.config = Objects.requireNonNull(config);
        this.consent = Objects.requireNonNull(consent);
        if (connect == null || connect.isZero() || connect.isNegative()
            || timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Cloud timeouts must be positive.");
        }
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().connectTimeout(connect).proxy(ProxySelector.of(null))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    JsonNode post(String path, Object request, String reviewText) throws InferenceException, InterruptedException {
        String body = mapper.writeValueAsString(request);
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST) {
            throw new InferenceException(InferenceException.Reason.CONTEXT_LIMIT, "Cloud request exceeds its size limit.");
        }
        if ((config.key() != null && (reviewText.contains(config.key()) || body.contains(config.key())))
            || SECRET.matcher(reviewText.replace("\\\"", "\"").replace("\\n", "\n")).find()) {
            throw new InferenceException(InferenceException.Reason.CONSENT_REQUIRED,
                "Cloud request blocked because it may contain a credential. Remove it and retry.");
        }
        URI endpoint = config.base().resolve(path);
        if (!consent.approve(endpoint, body)) {
            throw new InferenceException(InferenceException.Reason.CONSENT_REQUIRED,
                "Cloud request was not approved. Review and approve each request in an interactive terminal.");
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint).timeout(timeout)
            .header("Content-Type", "application/json");
        if (config.key() != null) builder.header("Authorization", "Bearer " + config.key());
        HttpRequest http = builder.POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(http, ignored -> new BoundedBody());
            HttpResponse<byte[]> response;
            try {
                response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                pending.cancel(true);
                throw new InferenceException(InferenceException.Reason.TIMEOUT, "Cloud provider request timed out.");
            } catch (InterruptedException e) {
                pending.cancel(true);
                throw e;
            } catch (ExecutionException e) {
                if (e.getCause() instanceof HttpTimeoutException) {
                    throw new InferenceException(InferenceException.Reason.TIMEOUT, "Cloud provider request timed out.");
                }
                throw new InferenceException(InferenceException.Reason.UNAVAILABLE, "Cloud provider could not be reached.");
            }
            int status = response.statusCode();
            if (status != 200) {
                InferenceException.Reason reason = status == 429 ? InferenceException.Reason.RATE_LIMIT
                    : status >= 500 && status <= 599 ? InferenceException.Reason.SERVER_ERROR
                    : InferenceException.Reason.HTTP_ERROR;
                throw new InferenceException(reason, "Cloud provider returned HTTP " + status + ".");
            }
            byte[] bytes = response.body();
            if (bytes.length > MAX_RESPONSE) throw malformed();
            String json = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode root = mapper.readTree(json);
            if (root == null || !root.isObject()) throw malformed();
            return root;
        } catch (CharacterCodingException e) {
            throw malformed();
        } catch (tools.jackson.core.JacksonException e) {
            throw malformed();
        }
    }

    static InferenceException malformed() {
        return new InferenceException(InferenceException.Reason.MALFORMED_RESPONSE,
            "Cloud provider returned an invalid response.");
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override public CompletionStage<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            value.request(1);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_RESPONSE - bytes.size()) {
                    subscription.cancel();
                    result.complete(new byte[MAX_RESPONSE + 1]);
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { result.completeExceptionally(error); }
        @Override public void onComplete() { result.complete(bytes.toByteArray()); }
    }
}
