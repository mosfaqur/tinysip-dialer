package com.tinysip.dialer.sip;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.security.SecureRandom;

/**
 * Tiny RFC 5389 STUN Binding Request client for optional NAT public IP:port discovery.
 */
public final class StunClient {
    private static final int MAGIC_COOKIE = 0x2112A442;
    private static final int ATTR_MAPPED_ADDRESS = 0x0001;
    private static final int ATTR_XOR_MAPPED_ADDRESS = 0x0020;

    public static final class MappedAddress {
        public final String ip;
        public final int port;

        public MappedAddress(String ip, int port) {
            this.ip = ip;
            this.port = port;
        }
    }

    private StunClient() {}

    /**
     * Queries a STUN server using the provided DatagramSocket so the NAT mapping
     * reflects that socket's external IP:port. Restores original SoTimeout afterward.
     */
    public static MappedAddress query(DatagramSocket socket, String stunHost, int stunPort) {
        if (socket == null || stunHost == null || stunHost.trim().isEmpty()) return null;
        int prevTimeout = 0;
        try {
            prevTimeout = socket.getSoTimeout();
            socket.setSoTimeout(700);

            InetAddress serverAddr = InetAddress.getByName(stunHost.trim());
            byte[] req = new byte[20];
            // Type: Binding Request (0x0001), Length: 0x0000
            req[0] = 0x00;
            req[1] = 0x01;
            req[2] = 0x00;
            req[3] = 0x00;
            // Magic Cookie
            req[4] = 0x21;
            req[5] = 0x12;
            req[6] = (byte) 0xA4;
            req[7] = 0x42;
            // 96-bit Transaction ID
            byte[] txId = new byte[12];
            new SecureRandom().nextBytes(txId);
            System.arraycopy(txId, 0, req, 8, 12);

            DatagramPacket out = new DatagramPacket(req, req.length, serverAddr, stunPort > 0 ? stunPort : 19302);
            socket.send(out);

            byte[] buf = new byte[512];
            DatagramPacket in = new DatagramPacket(buf, buf.length);
            for (int tries = 0; tries < 3; tries++) {
                socket.receive(in);
                int len = in.getLength();
                if (len < 20) continue;
                // Check Binding Success Response (0x0101) and Transaction ID match
                if (buf[0] != 0x01 || buf[1] != 0x01) continue;
                boolean match = true;
                for (int i = 0; i < 12; i++) {
                    if (buf[8 + i] != txId[i]) {
                        match = false;
                        break;
                    }
                }
                if (!match) continue;

                int msgLen = ((buf[2] & 0xFF) << 8) | (buf[3] & 0xFF);
                int end = Math.min(len, 20 + msgLen);
                int pos = 20;
                MappedAddress fallback = null;
                while (pos + 4 <= end) {
                    int attrType = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
                    int attrLen = ((buf[pos + 2] & 0xFF) << 8) | (buf[pos + 3] & 0xFF);
                    pos += 4;
                    if (pos + attrLen > end) break;

                    if (attrType == ATTR_XOR_MAPPED_ADDRESS && attrLen >= 8 && buf[pos + 1] == 0x01) {
                        int xPort = (((buf[pos + 2] & 0xFF) << 8) | (buf[pos + 3] & 0xFF)) ^ (MAGIC_COOKIE >>> 16);
                        byte[] ipBytes = new byte[4];
                        ipBytes[0] = (byte) (buf[pos + 4] ^ req[4]);
                        ipBytes[1] = (byte) (buf[pos + 5] ^ req[5]);
                        ipBytes[2] = (byte) (buf[pos + 6] ^ req[6]);
                        ipBytes[3] = (byte) (buf[pos + 7] ^ req[7]);
                        return new MappedAddress(InetAddress.getByAddress(ipBytes).getHostAddress(), xPort);
                    } else if (attrType == ATTR_MAPPED_ADDRESS && attrLen >= 8 && buf[pos + 1] == 0x01) {
                        int mPort = ((buf[pos + 2] & 0xFF) << 8) | (buf[pos + 3] & 0xFF);
                        byte[] ipBytes = new byte[4];
                        System.arraycopy(buf, pos + 4, ipBytes, 0, 4);
                        fallback = new MappedAddress(InetAddress.getByAddress(ipBytes).getHostAddress(), mPort);
                    }
                    // Attributes are padded to 4-byte boundaries
                    pos += (attrLen + 3) & ~3;
                }
                return fallback;
            }
        } catch (Exception ignored) {
        } finally {
            try {
                socket.setSoTimeout(prevTimeout);
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}
