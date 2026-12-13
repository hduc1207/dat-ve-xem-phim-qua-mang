package com.cinema.server.network;

import com.cinema.shared.protocol.DiscoveryProtocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;

/**
 * Dịch vụ lắng nghe gói tin UDP Broadcast từ các Client trong cùng mạng LAN
 * và phản hồi địa chỉ/cổng TCP + trạng thái TLS của Cinema Server (mục 3.5).
 */
public class UdpDiscoveryServer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(UdpDiscoveryServer.class);

    private final String bindHost;
    private final int udpPort;
    private final int advertisedTcpPort;
    private final boolean tlsEnabled;
    private final String serverName;

    private DatagramSocket socket;
    private Thread listenerThread;
    private volatile boolean running = false;

    public UdpDiscoveryServer(int udpPort, int advertisedTcpPort, boolean tlsEnabled, String serverName) {
        this("0.0.0.0", udpPort, advertisedTcpPort, tlsEnabled, serverName);
    }

    public UdpDiscoveryServer(String bindHost,
                              int udpPort,
                              int advertisedTcpPort,
                              boolean tlsEnabled,
                              String serverName) {
        this.bindHost = (bindHost == null || bindHost.isBlank()) ? "0.0.0.0" : bindHost.trim();
        this.udpPort = udpPort;
        this.advertisedTcpPort = advertisedTcpPort;
        this.tlsEnabled = tlsEnabled;
        this.serverName = (serverName == null || serverName.isBlank()) ? "Cinema Booking Server" : serverName.trim();
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        DatagramSocket datagramSocket = new DatagramSocket(null);
        datagramSocket.setReuseAddress(true);
        datagramSocket.setBroadcast(true);
        datagramSocket.bind(new InetSocketAddress(InetAddress.getByName(bindHost), udpPort));

        this.socket = datagramSocket;
        this.running = true;
        this.listenerThread = Thread.ofVirtual()
                .name("cinema-udp-discovery")
                .start(this::listenLoop);

        log.info("Đang lắng nghe UDP LAN Discovery tại {}:{} -> quảng bá TCP port {} (TLS={})",
                bindHost, getActualPort(), advertisedTcpPort, tlsEnabled ? "ON" : "OFF");
    }

    private void listenLoop() {
        byte[] buffer = new byte[DiscoveryProtocol.MAX_PACKET_BYTES];
        while (running && socket != null && !socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);

                DiscoveryProtocol.DiscoverRequest request =
                        DiscoveryProtocol.parseDiscoverRequest(packet.getData(), packet.getLength());
                if (request == null) {
                    continue;
                }

                byte[] replyBytes = DiscoveryProtocol.buildOfferResponse(
                        request.nonce(), advertisedTcpPort, tlsEnabled, serverName);
                DatagramPacket reply = new DatagramPacket(
                        replyBytes, replyBytes.length, packet.getSocketAddress());
                socket.send(reply);
                log.debug("Đã phản hồi UDP Discovery tới {} (nonce={})", packet.getSocketAddress(), request.nonce());
            } catch (SocketException e) {
                if (running) {
                    log.warn("Socket UDP Discovery đã đóng: {}", e.getMessage());
                }
                break;
            } catch (IOException e) {
                if (running) {
                    log.warn("Lỗi xử lý gói UDP Discovery: {}", e.getMessage());
                }
            }
        }
    }

    public int getActualPort() {
        return socket != null ? socket.getLocalPort() : udpPort;
    }

    public boolean isRunning() {
        return running;
    }

    @Override
    public synchronized void close() {
        running = false;
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        if (listenerThread != null) {
            listenerThread.interrupt();
        }
    }
}
