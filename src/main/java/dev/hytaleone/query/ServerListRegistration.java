package dev.hytaleone.query;

import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.protocol.ProtocolSettings;
import com.hypixel.hytale.server.core.io.ServerManager;
import dev.hytaleone.query.config.ServerListConfig;
import dev.hytaleone.query.network.NetworkModule;
import dev.hytaleone.query.protocol.ServerDataProvider;
import org.bson.Document;

import javax.annotation.Nonnull;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Registers the server with a central server list service on startup.
 */
public final class ServerListRegistration implements AutoCloseable {

    private static final URI API = URI.create("https://hytale.one/api/plugin/query/");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("onequery-registration").daemon().factory());
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT)
            .version(HttpClient.Version.HTTP_1_1).build();
    private final HytaleLogger logger;
    private final URI api;
    private final Supplier<Document> payload;
    private boolean registered;

    ServerListRegistration(HytaleLogger logger, URI api, Supplier<Document> payload) {
        this.logger = logger;
        this.api = api;
        this.payload = payload;
    }

    static ServerListRegistration start(HytaleLogger logger, ServerListConfig config, Runnable saveConfig,
                                        boolean report, NetworkModule network) {
        if (config.getServerId() == null || config.getServerId().isBlank()) {
            config.setServerId("hytaleone_" + generateRandomHex(32));
            saveConfig.run();
        }
        var registration = new ServerListRegistration(logger, API, () -> buildPayload(config.getServerId(), report, network));
        if (report) {
            logger.at(Level.INFO).log("Quiche detected. Reporting player counts to hytale.one over HTTPS every 3 minutes.");
            registration.executor.scheduleWithFixedDelay(registration::send, 0, 3, TimeUnit.MINUTES);
        } else {
            registration.executor.execute(registration::send);
        }
        return registration;
    }

    void send() {
        try {
            Document data = payload.get();
            if (registered) {
                data.keySet().retainAll(Set.of("serverId", "port", "currentPlayers", "maxPlayers", "version"));
            }
            HttpRequest request = HttpRequest.newBuilder(api.resolve(registered ? "report" : "register"))
                    .header("Content-Type", "application/json")
                    .timeout(TIMEOUT)
                    .POST(HttpRequest.BodyPublishers.ofString(data.toJson()))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                if (!registered) {
                    registered = true;
                    handleSuccessResponse(logger, response.body());
                }
            } else {
                if (response.statusCode() == 404) {
                    registered = false;
                }
                logger.at(Level.WARNING).log("Server list request failed (status: %d)", response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            logger.at(Level.WARNING).log("Server list request failed: %s", e.getMessage());
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
        client.shutdownNow();
    }

    /**
     * Handle successful registration response.
     */
    private static void handleSuccessResponse(@Nonnull HytaleLogger logger, @Nonnull String body) {
        String url = null;
        boolean claimed = false;

        try {
            Document doc = Document.parse(body);
            url = doc.getString("url");
            claimed = doc.getBoolean("claimed", false);
        } catch (Exception e) {
            // Response parsing failed, just log simple message
        }

        if (claimed) {
            printClaimedMessage(logger, url);
        } else if (url != null && !url.isBlank()) {
            printPromotion(logger, url);
        } else {
            logger.at(Level.INFO).log("Server registered with hytale.one");
        }
    }

    /**
     * Print message for claimed servers.
     */
    private static void printClaimedMessage(@Nonnull HytaleLogger logger, String url) {
        logger.at(Level.INFO).log("");
        logger.at(Level.INFO).log("Your server is listed on hytale.one server list!");
        if (url != null && !url.isBlank()) {
            logger.at(Level.INFO).log("Manage your server: %s", url);
        }
        logger.at(Level.INFO).log("");
    }

    /**
     * Print promotional message to encourage claiming.
     */
    private static void printPromotion(@Nonnull HytaleLogger logger, @Nonnull String url) {
        logger.at(Level.INFO).log("");
        logger.at(Level.INFO).log("╔═══════════════════════════════════════════════════════════════════════════╗");
        logger.at(Level.INFO).log("║  Get more players! Your server is waiting to be discovered.              ║");
        logger.at(Level.INFO).log("║                                                                           ║");
        logger.at(Level.INFO).log("║  Claim your server on hytale.one to:                                      ║");
        logger.at(Level.INFO).log("║    - Appear in the server list and attract new players                    ║");
        logger.at(Level.INFO).log("║    - Add banners, descriptions, and showcase your community               ║");
        logger.at(Level.INFO).log("║                                                                           ║");
        logger.at(Level.INFO).log("║  Claim now: %-63s ║", url);
        logger.at(Level.INFO).log("╚═══════════════════════════════════════════════════════════════════════════╝");
        logger.at(Level.INFO).log("");
    }

    /**
     * Generate random hex string for server ID.
     */
    private static String generateRandomHex(int length) {
        SecureRandom random = new SecureRandom();
        byte[] bytes = new byte[length / 2];
        random.nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Build the JSON payload with server information.
     */
    private static Document buildPayload(String serverId, boolean report, NetworkModule network) {
        var snapshot = network != null && network.isEnabled() && network.shouldAggregate()
                ? network.getNetworkSnapshotSync() : null;
        return new Document()
                .append("serverId", serverId)
                .append("pluginVersion", report ? "v2-https" : "v2")
                .append("serverName", ServerDataProvider.getServerName())
                .append("motd", ServerDataProvider.getMotd())
                .append("host", getHostAddress())
                .append("port", ServerDataProvider.getHostPort())
                .append("maxPlayers", snapshot == null ? ServerDataProvider.getMaxPlayers() : snapshot.getTotalMaxPlayers())
                .append("currentPlayers", snapshot == null ? ServerDataProvider.getPlayerCount() : snapshot.getTotalPlayerCount())
                .append("version", ServerDataProvider.getVersion())
                .append("protocolVersion", ProtocolSettings.PROTOCOL_VERSION);
    }

    private static String getHostAddress() {
        try {
            InetSocketAddress address = ServerManager.get().getNonLoopbackAddress();
            if (address != null && address.getAddress() != null) {
                return address.getAddress().getHostAddress();
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
