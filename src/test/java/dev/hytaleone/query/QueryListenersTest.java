package dev.hytaleone.query;

import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.protocol.io.ServerListener;
import com.hypixel.hytale.server.core.io.netty.NettyUtil;
import dev.hytaleone.query.auth.ChallengeTokenGenerator;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.concurrent.CompletableFuture;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class QueryListenersTest {
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final byte[] CHALLENGE = "ONEQUERY\0".getBytes(US_ASCII);

    private record Listener(InetSocketAddress localAddress) implements ServerListener {
        public CompletableFuture<Void> close() {
            throw new AssertionError("The game listener must remain open");
        }
    }

    private QueryListeners listeners() {
        return new QueryListeners(new QueryHandler(HytaleLogger.get("OneQueryTest"),
                new ChallengeTokenGenerator(ChallengeTokenGenerator.generateSecret()), null, true));
    }

    @Test
    void choosesSeparatePort() {
        assertEquals(0, QueryListeners.queryPort(5520, 0));
        assertEquals(6000, QueryListeners.queryPort(65535, 6000));
        assertThrows(IllegalArgumentException.class, () -> QueryListeners.queryPort(65535, 65536));
        assertThrows(IllegalArgumentException.class, () -> QueryListeners.queryPort(5520, 5520));
        assertThrows(IllegalArgumentException.class, () -> QueryListeners.queryPort(5520, -1));
    }

    @Test
    void answersQuicheQueriesAndReleasesOnlyItsOwnSocket() throws Exception {
        try (var game = new DatagramSocket(0, LOOPBACK); var client = new DatagramSocket(0, LOOPBACK)) {
            var listener = new Listener((InetSocketAddress) game.getLocalSocketAddress());
            int port;
            try (var available = new DatagramSocket(0, LOOPBACK)) {
                port = available.getLocalPort();
            }
            try (var queries = listeners(); var other = listeners()) {
                assertFalse(queries.attach(listener, 0));
                assertTrue(queries.attach(listener, port));
                assertThrows(IllegalStateException.class, () -> other.attach(listener, port));
                client.setSoTimeout(2000);
                client.send(new DatagramPacket(CHALLENGE, CHALLENGE.length, LOOPBACK, port));
                DatagramPacket reply = new DatagramPacket(new byte[100], 100);
                client.receive(reply);
                assertEquals(port, reply.getPort());
                assertEquals(48, reply.getLength());
                assertEquals("ONEREPLY", new String(reply.getData(), 0, 8, US_ASCII));
                client.send(new DatagramPacket(new byte[12], 12, LOOPBACK, port));
                client.setSoTimeout(150);
                assertThrows(SocketTimeoutException.class, () -> client.receive(reply));
            }
            assertFalse(game.isClosed());
            try (var rebound = new DatagramSocket(port, LOOPBACK)) {
                assertTrue(rebound.isBound());
            }
        }
    }

    @Test
    void nettyRetainsGamePortAndPassesUnrelatedTraffic() {
        var game = new EmbeddedChannel();
        try {
            try (var queries = listeners()) {
                assertTrue(queries.attach(new NettyUtil.NettyChannelServerListener(game), 0));
                assertNotNull(game.pipeline().get(QueryHandler.class));
                var message = Unpooled.wrappedBuffer(new byte[16]);
                assertTrue(game.writeInbound(message));
                assertSame(message, game.readInbound());
                message.release();
            }
            assertNull(game.pipeline().get(QueryHandler.class));
            assertTrue(game.isOpen());
        } finally {
            game.finishAndReleaseAll();
        }
    }
}
