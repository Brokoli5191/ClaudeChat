package brokoli5191.claudechat.api;

import java.util.concurrent.CompletableFuture;

/** Sends one request to the model. {@link AnthropicClient} is the real one, tests use fakes. */
@FunctionalInterface
public interface ApiClient {
    CompletableFuture<ApiResult> send(AnthropicClient.Request request);
}
