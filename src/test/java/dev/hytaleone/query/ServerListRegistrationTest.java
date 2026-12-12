package dev.hytaleone.query;

import com.hypixel.hytale.logger.HytaleLogger;
import com.sun.net.httpserver.HttpServer;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerListRegistrationTest {
    @Test
    void refreshesOnlyPlayerDataAndReregistersIfMissing() throws Exception {
        var requests = new CopyOnWriteArrayList<String>();
        var bodies = new CopyOnWriteArrayList<Document>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/plugin/query/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestURI().getPath());
                bodies.add(Document.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                exchange.sendResponseHeaders(switch (requests.size()) {
                    case 1 -> 503;
                    case 4 -> 404;
                    default -> 204;
                }, -1);
            }
        });
        server.start();
        var count = new AtomicInteger(0);
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/plugin/query/");
        try (var registration = new ServerListRegistration(HytaleLogger.get("OneQueryTest"), base,
                () -> new Document("serverId", "test").append("port", 5520).append("maxPlayers", 80)
                        .append("currentPlayers", count.getAndIncrement()).append("version", "0.8.1")
                        .append("motd", "Lobby").append("serverName", "Game"))) {
            for (int i = 0; i < 5; i++) {
                registration.send();
            }
            assertEquals(List.of("register", "register", "report", "report", "register"),
                    requests.stream().map(path -> path.substring(path.lastIndexOf('/') + 1)).toList());
            assertEquals(Set.of("serverId", "port", "maxPlayers", "currentPlayers", "version"), bodies.get(2).keySet());
            assertEquals(2, bodies.get(2).getInteger("currentPlayers"));
            assertEquals(3, bodies.get(3).getInteger("currentPlayers"));
            assertEquals("Lobby", bodies.get(4).getString("motd"));
        } finally {
            server.stop(0);
        }
    }
}
