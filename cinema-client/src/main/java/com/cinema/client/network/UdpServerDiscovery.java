package com.cinema.client.network;

import com.cinema.shared.protocol.DiscoveryProtocol;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Bộ quét tìm Cinema Server trong mạng LAN bằng gói tin UDP Broadcast / Loopback (mục 3.5).
 */
public class UdpServerDiscovery {

    private static final long DEFAULT_TIMEOUT_MS = 1_500L;

    public Optional<DiscoveryProtocol.DiscoveredServer> discoverFirst() throws IOException {
        return discoverFirst(DiscoveryProtocol.DEFAULT_DISCOVERY_PORT, DEFAULT_TIMEOUT_MS, true);
    }

    public Optional<DiscoveryProtocol.DiscoveredServer> discoverFirst(int udpPort,
                                                                      long timeoutMillis,
                                                                      boolean includeLoopback) throws IOException {
        List<DiscoveryProtocol.DiscoveredServer> found = discover(udpPort, timeoutMillis, includeLoopback, true);
        return found.isEmpty() ? Optional.empty() : Optional.of(found.get(0));
    }

    public List<DiscoveryProtocol.DiscoveredServer> discoverServers(int udpPort,
                                                                    long timeoutMillis,
                                                                    boolean includeLoopback) throws IOException {
        return discover(udpPort, timeoutMillis, includeLoopback, false);
    }

    private List<DiscoveryProtocol.DiscoveredServer> discover(int udpPort,
                                                              long timeoutMillis,
                                                              boolean includeLoopback,
                                                              boolean stopOnFirst) throws IOException {
        long effectiveTimeout = Math.max(100L, timeoutMillis);
        String nonce = UUID.randomUUID().toString().substring(0, 8);
        byte[] probeBytes = DiscoveryProtocol.buildDiscoverRequest(nonce);

        Map<String, DiscoveryProtocol.DiscoveredServer> discovered = new LinkedHashMap<>();

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            Set<InetAddress> targets = collectBroadcastTargets(includeLoopback);

            long startTime = System.currentTimeMillis();
            for (InetAddress target : targets) {
                try {
                    socket.send(new DatagramPacket(probeBytes, probeBytes.length, target, udpPort));
                } catch (IOException ignored) {
                    // Bỏ qua card mạng ảo/VPN không hỗ trợ broadcast, tiếp tục gửi qua các interface khác
                }
            }

            byte[] buf = new byte[DiscoveryProtocol.MAX_PACKET_BYTES];
            long deadline = startTime + effectiveTimeout;

            while (true) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    break;
                }
                socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remaining));
                DatagramPacket responsePacket = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(responsePacket);
                    long rtt = System.currentTimeMillis() - startTime;
                    String sourceHost = responsePacket.getAddress().getHostAddress();
                    DiscoveryProtocol.DiscoveredServer server = DiscoveryProtocol.parseOfferResponse(
                            responsePacket.getData(), responsePacket.getLength(), nonce, sourceHost, rtt);
                    if (server != null) {
                        String key = server.host() + ":" + server.tcpPort();
                        discovered.putIfAbsent(key, server);
                        if (stopOnFirst) {
                            break;
                        }
                    }
                } catch (SocketTimeoutException timeout) {
                    break;
                }
            }
        }

        List<DiscoveryProtocol.DiscoveredServer> results = new ArrayList<>(discovered.values());
        results.sort(Comparator.comparingLong(DiscoveryProtocol.DiscoveredServer::rttMillis));
        return results;
    }

    static Set<InetAddress> collectBroadcastTargets(boolean includeLoopback) {
        Set<InetAddress> targets = new LinkedHashSet<>();
        if (includeLoopback) {
            targets.add(InetAddress.getLoopbackAddress());
        }
        try {
            targets.add(InetAddress.getByName("255.255.255.255"));
        } catch (IOException ignored) {
        }
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                try {
                    if (!nif.isUp() || nif.isLoopback()) {
                        continue;
                    }
                    for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                        InetAddress broadcast = ia.getBroadcast();
                        if (broadcast != null) {
                            targets.add(broadcast);
                        }
                    }
                } catch (SocketException ignored) {
                }
            }
        } catch (SocketException ignored) {
        }
        return targets;
    }
}
