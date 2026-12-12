package dev.hytaleone.query;

import com.hypixel.hytale.protocol.io.ServerListener;
import com.hypixel.hytale.server.core.io.netty.NettyUtil;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOption;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioDatagramChannel;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class QueryListeners implements AutoCloseable {
    private static final String HANDLER_NAME = "hytaleone-query";
    private final QueryHandler handler;
    private final List<Channel> shared = new ArrayList<>();
    private MultiThreadIoEventLoopGroup group;

    QueryListeners(QueryHandler handler) {
        this.handler = handler;
    }

    static boolean isShared(ServerListener listener) {
        return listener instanceof NettyUtil.NettyChannelServerListener;
    }

    static int queryPort(int gamePort, int port) {
        if (port < 0 || port > 65535 || port == gamePort) {
            throw new IllegalArgumentException("Set QueryPort to an available UDP port from 1 to 65535 distinct from the game port");
        }
        return port;
    }

    boolean attach(ServerListener listener, int configured) {
        if (listener instanceof NettyUtil.NettyChannelServerListener netty) {
            Channel channel = netty.channel();
            channel.pipeline().addFirst(HANDLER_NAME, handler);
            shared.add(channel);
            return true;
        }
        if (!(listener.localAddress() instanceof InetSocketAddress game) || game.isUnresolved()) {
            throw new IllegalArgumentException("Expected a bound UDP listener");
        }
        int port = queryPort(game.getPort(), configured);
        if (port == 0) {
            return false;
        }
        if (group == null) {
            group = new MultiThreadIoEventLoopGroup(1, Thread.ofPlatform().daemon().name("onequery-udp-", 0).factory(),
                    NioIoHandler.newFactory());
        }
        var bind = new Bootstrap()
                .group(group)
                .channel(NioDatagramChannel.class)
                .option(ChannelOption.SO_REUSEADDR, false)
                .handler(handler)
                .bind(new InetSocketAddress(game.getAddress(), port))
                .awaitUninterruptibly();
        if (!bind.isSuccess()) {
            throw new IllegalStateException("Cannot bind OneQuery UDP port " + port + ". Set QueryPort to a free port.", bind.cause());
        }
        return true;
    }

    @Override
    public void close() {
        if (group != null) {
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly();
            group = null;
        }
        for (Channel channel : shared) {
            if (channel.pipeline().get(HANDLER_NAME) == handler) {
                channel.pipeline().remove(handler);
            }
        }
        shared.clear();
    }
}
