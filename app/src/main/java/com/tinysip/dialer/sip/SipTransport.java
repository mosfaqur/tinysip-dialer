package com.tinysip.dialer.sip;

import com.tinysip.dialer.model.SipAccount;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Low-resource SIP transport over UDP, TCP, or TLS with Content-Length stream framing.
 */
public final class SipTransport {
    public interface Listener {
        void onMessageReceived(SipMessage message, String remoteIp, int remotePort);
        void onTransportError(String reason);
    }

    private static final Pattern CONTENT_LEN_PATTERN =
            Pattern.compile("(?im)^(?:Content-Length|l)\\s*:\\s*(\\d+)");

    private final String mode;
    private final String serverHost;
    private final int serverPort;
    private final Listener listener;

    private InetAddress serverAddr;
    private String localIp = "127.0.0.1";
    private int localPort = 5060;
    private String publicIp;
    private int publicPort = -1;

    private DatagramSocket udpSocket;
    private Socket tcpSocket;
    private OutputStream tcpOut;
    private Thread readerThread;
    private volatile boolean running;

    public SipTransport(String mode, String serverHost, int serverPort, Listener listener) {
        this.mode = mode != null ? mode.toUpperCase(Locale.US) : SipAccount.TRANSPORT_UDP;
        this.serverHost = serverHost;
        this.serverPort = serverPort > 0 ? serverPort : (SipAccount.TRANSPORT_TLS.equals(this.mode) ? 5061 : 5060);
        this.listener = listener;
    }

    public void open(String stunServer, int stunPort) throws IOException {
        close();
        serverAddr = InetAddress.getByName(serverHost);
        localIp = resolveLocalIpv4(serverAddr);

        if (SipAccount.TRANSPORT_UDP.equals(mode)) {
            udpSocket = new DatagramSocket(0);
            localPort = udpSocket.getLocalPort();
            if (stunServer != null && !stunServer.isEmpty()) {
                StunClient.MappedAddress mapped = StunClient.query(udpSocket, stunServer, stunPort);
                if (mapped != null) {
                    publicIp = mapped.ip;
                    publicPort = mapped.port;
                }
            }
            running = true;
            readerThread = new Thread(this::udpReadLoop, "TinySip-UDP");
            readerThread.setDaemon(true);
            readerThread.start();
        } else {
            InetSocketAddress target = new InetSocketAddress(serverAddr, serverPort);
            if (SipAccount.TRANSPORT_TLS.equals(mode)) {
                SSLSocket ssl = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
                ssl.connect(target, 8000);
                ssl.startHandshake();
                tcpSocket = ssl;
            } else {
                Socket sock = new Socket();
                sock.connect(target, 8000);
                tcpSocket = sock;
            }
            tcpSocket.setKeepAlive(true);
            tcpSocket.setTcpNoDelay(true);
            localIp = tcpSocket.getLocalAddress().getHostAddress();
            localPort = tcpSocket.getLocalPort();
            tcpOut = tcpSocket.getOutputStream();

            running = true;
            readerThread = new Thread(this::tcpReadLoop, "TinySip-" + mode);
            readerThread.setDaemon(true);
            readerThread.start();
        }
    }

    public String getMode() {
        return mode;
    }

    public String getLocalIp() {
        return localIp;
    }

    public int getLocalPort() {
        return localPort;
    }

    public String getAdvertisedIp() {
        return (publicIp != null && !publicIp.isEmpty()) ? publicIp : localIp;
    }

    public int getAdvertisedPort() {
        return publicPort > 0 ? publicPort : localPort;
    }

    public void updateMappedAddress(String ip, int port) {
        if (ip != null && !ip.isEmpty()) {
            this.publicIp = ip;
        }
        if (port > 0) {
            this.publicPort = port;
        }
    }

    public boolean isOpen() {
        return running;
    }

    public synchronized void send(byte[] data) throws IOException {
        if (!running) throw new IOException("Transport closed");
        if (SipAccount.TRANSPORT_UDP.equals(mode)) {
            DatagramPacket pkt = new DatagramPacket(data, data.length, serverAddr, serverPort);
            udpSocket.send(pkt);
        } else {
            tcpOut.write(data);
            tcpOut.flush();
        }
    }

    public synchronized void sendTo(byte[] data, String host, int port) throws IOException {
        if (!running) throw new IOException("Transport closed");
        if (SipAccount.TRANSPORT_UDP.equals(mode)) {
            InetAddress addr = InetAddress.getByName(host);
            DatagramPacket pkt = new DatagramPacket(data, data.length, addr, port);
            udpSocket.send(pkt);
        } else {
            tcpOut.write(data);
            tcpOut.flush();
        }
    }

    public void sendKeepAlive() {
        if (!running) return;
        try {
            send("\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        } catch (IOException ignored) {
        }
    }

    public void close() {
        running = false;
        if (udpSocket != null) {
            try { udpSocket.close(); } catch (Exception ignored) {}
            udpSocket = null;
        }
        if (tcpSocket != null) {
            try { tcpSocket.close(); } catch (Exception ignored) {}
            tcpSocket = null;
        }
        tcpOut = null;
        if (readerThread != null && readerThread != Thread.currentThread()) {
            readerThread.interrupt();
            readerThread = null;
        }
    }

    private void udpReadLoop() {
        byte[] buf = new byte[8192];
        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
        while (running) {
            try {
                udpSocket.receive(pkt);
                int len = pkt.getLength();
                if (len <= 4) continue; // Ignore CRLF keepalive
                String raw = new String(buf, 0, len, StandardCharsets.UTF_8);
                SipMessage msg = SipMessage.parse(raw);
                if (msg != null) {
                    listener.onMessageReceived(msg, pkt.getAddress().getHostAddress(), pkt.getPort());
                }
            } catch (IOException e) {
                if (running) {
                    listener.onTransportError("UDP receive error: " + e.getMessage());
                }
                break;
            }
        }
    }

    private void tcpReadLoop() {
        try {
            InputStream in = tcpSocket.getInputStream();
            ByteArrayOutputStream headerBuf = new ByteArrayOutputStream(1024);
            while (running) {
                headerBuf.reset();
                int matchState = 0; // Matches \r\n\r\n
                while (running) {
                    int b = in.read();
                    if (b == -1) {
                        if (running) listener.onTransportError("Connection closed by server");
                        return;
                    }
                    // Skip leading keepalive CRLFs before start line
                    if (headerBuf.size() == 0 && (b == '\r' || b == '\n')) {
                        continue;
                    }
                    headerBuf.write(b);
                    if (b == '\r' && (matchState == 0 || matchState == 2)) matchState++;
                    else if (b == '\n' && (matchState == 1 || matchState == 3)) matchState++;
                    else if (b == '\r') matchState = 1;
                    else matchState = 0;

                    if (matchState == 4) break;
                    if (headerBuf.size() > 32768) {
                        listener.onTransportError("SIP header too large");
                        return;
                    }
                }
                if (!running) return;

                String headStr = new String(headerBuf.toByteArray(), StandardCharsets.UTF_8);
                int contentLen = 0;
                Matcher m = CONTENT_LEN_PATTERN.matcher(headStr);
                if (m.find()) {
                    try {
                        contentLen = Integer.parseInt(m.group(1));
                    } catch (NumberFormatException ignored) {
                    }
                }
                String bodyStr = "";
                if (contentLen > 0 && contentLen <= 65536) {
                    byte[] bodyBytes = new byte[contentLen];
                    int off = 0;
                    while (off < contentLen) {
                        int r = in.read(bodyBytes, off, contentLen - off);
                        if (r == -1) {
                            if (running) listener.onTransportError("Unexpected EOF in SIP body");
                            return;
                        }
                        off += r;
                    }
                    bodyStr = new String(bodyBytes, StandardCharsets.UTF_8);
                }
                SipMessage msg = SipMessage.parse(headStr + bodyStr);
                if (msg != null) {
                    listener.onMessageReceived(msg, serverAddr.getHostAddress(), serverPort);
                }
            }
        } catch (IOException e) {
            if (running) {
                listener.onTransportError(mode + " error: " + e.getMessage());
            }
        }
    }

    public static String resolveLocalIpv4(InetAddress remoteHint) {
        // Preferred: ask kernel routing table via unconnected UDP connect()
        try (DatagramSocket probe = new DatagramSocket()) {
            InetAddress dst = remoteHint != null ? remoteHint : InetAddress.getByName("8.8.8.8");
            probe.connect(dst, 5060);
            InetAddress local = probe.getLocalAddress();
            if (local instanceof Inet4Address && !local.isLoopbackAddress() && !local.isAnyLocalAddress()) {
                return local.getHostAddress();
            }
        } catch (Exception ignored) {
        }
        // Fallback: enumerate non-loopback IPv4 interfaces
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }
}
