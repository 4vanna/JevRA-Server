package com.jevra.server.chat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/** 정해 둔 응답을 돌려주는 가짜 AI 서버. */
class FakeAiServer implements AutoCloseable {
    private final HttpServer server;

    volatile int status = 200;
    volatile String body = "{}";
    volatile long delayMillis;
    volatile String lastPath;
    volatile String lastBody;
    volatile String lastUpgrade;
    volatile String lastAuthorization;
    volatile int calls;
    /** true면 랭킹 요청에는 rankBody로 답한다. */
    volatile boolean rankPathSeparated;
    /** 후보 랭킹 응답. null이면 500 */
    volatile String rankBody;
    volatile String lastRankBody;

    FakeAiServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/", exchange -> {
            calls++;
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/api/v1/chat/rank") && rankPathSeparated) {
                lastRankBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                respond(exchange, rankBody == null ? 500 : 200, rankBody == null ? "{}" : rankBody);
                return;
            }
            lastPath = path;
            lastUpgrade = exchange.getRequestHeaders().getFirst("Upgrade");
            lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            lastBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, status, body);
        });
        server.start();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    void reset() {
        status = 200;
        body = "{}";
        delayMillis = 0;
        lastPath = null;
        lastBody = null;
        lastAuthorization = null;
        calls = 0;
        rankBody = null;
        lastRankBody = null;
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
