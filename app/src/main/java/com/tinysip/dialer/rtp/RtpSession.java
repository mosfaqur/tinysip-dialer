package com.tinysip.dialer.rtp;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Process;

import com.tinysip.dialer.sip.StunClient;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.security.SecureRandom;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Low-resource full-duplex RTP/G.711 audio engine with hardware AEC/NS and RFC 4733 DTMF.
 */
public final class RtpSession {
    public static final int SAMPLE_RATE = 8000;
    public static final int FRAME_SAMPLES = 160; // 20ms @ 8kHz

    private final DatagramSocket socket;
    private final int localPort;
    private String advertisedIp;
    private int advertisedPort;

    private volatile InetAddress remoteAddr;
    private volatile int remotePort;
    private volatile int payloadType = 0; // 0=PCMU, 8=PCMA
    private volatile int telEventPt = 101;
    private volatile boolean txEnabled = true;
    private volatile boolean rxEnabled = true;
    private volatile boolean muted = false;
    private volatile boolean running = false;

    private final int ssrc;
    private int seqNum;
    private long timestamp;
    private final ConcurrentLinkedQueue<Integer> dtmfQueue = new ConcurrentLinkedQueue<>();

    private Thread txThread;
    private Thread rxThread;
    private AudioRecord audioRecord;
    private AudioTrack audioTrack;
    private AcousticEchoCanceler aec;
    private NoiseSuppressor ns;

    public RtpSession(String localIp, String stunServer, int stunPort) throws SocketException {
        this.socket = new DatagramSocket(0);
        this.localPort = socket.getLocalPort();
        this.advertisedIp = localIp;
        this.advertisedPort = localPort;

        if (stunServer != null && !stunServer.isEmpty()) {
            StunClient.MappedAddress mapped = StunClient.query(socket, stunServer, stunPort);
            if (mapped != null) {
                this.advertisedIp = mapped.ip;
                this.advertisedPort = mapped.port;
            }
        }

        SecureRandom rnd = new SecureRandom();
        this.ssrc = rnd.nextInt();
        this.seqNum = rnd.nextInt(0xFFFF);
        this.timestamp = rnd.nextInt(0x7FFFFFFF);
    }

    public int getLocalPort() {
        return localPort;
    }

    public String getAdvertisedIp() {
        return advertisedIp;
    }

    public int getAdvertisedPort() {
        return advertisedPort;
    }

    public void setMuted(boolean muted) {
        this.muted = muted;
    }

    public boolean isMuted() {
        return muted;
    }

    public void setDirection(boolean tx, boolean rx) {
        this.txEnabled = tx;
        this.rxEnabled = rx;
    }

    public void queueDtmf(char digit) {
        int code = dtmfCharToCode(digit);
        if (code >= 0) {
            dtmfQueue.offer(code);
        }
    }

    public synchronized void startOrUpdate(
            String remoteIp,
            int remotePort,
            int payloadType,
            int telEventPt,
            boolean tx,
            boolean rx) {
        try {
            this.remoteAddr = InetAddress.getByName(remoteIp);
            this.remotePort = remotePort;
            this.payloadType = (payloadType == 8) ? 8 : 0;
            this.telEventPt = telEventPt > 0 ? telEventPt : 101;
            this.txEnabled = tx;
            this.rxEnabled = rx;

            if (!running) {
                running = true;
                txThread = new Thread(this::txLoop, "TinySip-RTP-TX");
                rxThread = new Thread(this::rxLoop, "TinySip-RTP-RX");
                txThread.start();
                rxThread.start();
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized void stop() {
        running = false;
        try {
            socket.close();
        } catch (Exception ignored) {
        }
        if (txThread != null) {
            txThread.interrupt();
            txThread = null;
        }
        if (rxThread != null) {
            rxThread.interrupt();
            rxThread = null;
        }
        releaseAudio();
    }

    private void releaseAudio() {
        if (aec != null) {
            try { aec.release(); } catch (Exception ignored) {}
            aec = null;
        }
        if (ns != null) {
            try { ns.release(); } catch (Exception ignored) {}
            ns = null;
        }
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (Exception ignored) {}
            try { audioRecord.release(); } catch (Exception ignored) {}
            audioRecord = null;
        }
        if (audioTrack != null) {
            try { audioTrack.stop(); } catch (Exception ignored) {}
            try { audioTrack.release(); } catch (Exception ignored) {}
            audioTrack = null;
        }
    }

    private void txLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            int minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int recBufSize = Math.max(minBuf, FRAME_SAMPLES * 2 * 4);
            audioRecord = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recBufSize);

            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                return;
            }

            int sessionId = audioRecord.getAudioSessionId();
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId);
                if (aec != null) aec.setEnabled(true);
            }
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId);
                if (ns != null) ns.setEnabled(true);
            }

            audioRecord.startRecording();

            short[] pcm = new short[FRAME_SAMPLES];
            byte[] rtpPkt = new byte[12 + FRAME_SAMPLES];
            DatagramPacket outPkt = new DatagramPacket(rtpPkt, rtpPkt.length);
            boolean firstVoice = true;

            while (running) {
                int read = 0;
                while (read < FRAME_SAMPLES && running) {
                    int r = audioRecord.read(pcm, read, FRAME_SAMPLES - read);
                    if (r <= 0) break;
                    read += r;
                }
                if (!running || read < FRAME_SAMPLES) continue;

                InetAddress dst = remoteAddr;
                int dstPort = remotePort;
                if (dst == null || dstPort <= 0) continue;

                Integer dtmfCode = dtmfQueue.poll();
                if (dtmfCode != null) {
                    sendDtmfEvent(dtmfCode, dst, dstPort);
                    firstVoice = true;
                    continue;
                }

                if (!txEnabled) {
                    timestamp += FRAME_SAMPLES;
                    continue;
                }

                int pt = payloadType;
                writeRtpHeader(rtpPkt, pt, firstVoice, seqNum++, timestamp, ssrc);
                firstVoice = false;
                timestamp += FRAME_SAMPLES;

                if (muted) {
                    byte silence = (byte) (pt == 8 ? 0xD5 : 0xFF);
                    for (int i = 0; i < FRAME_SAMPLES; i++) {
                        rtpPkt[12 + i] = silence;
                    }
                } else if (pt == 8) {
                    for (int i = 0; i < FRAME_SAMPLES; i++) {
                        rtpPkt[12 + i] = G711.linearToAlaw(pcm[i]);
                    }
                } else {
                    for (int i = 0; i < FRAME_SAMPLES; i++) {
                        rtpPkt[12 + i] = G711.linearToUlaw(pcm[i]);
                    }
                }

                outPkt.setAddress(dst);
                outPkt.setPort(dstPort);
                outPkt.setLength(12 + FRAME_SAMPLES);
                socket.send(outPkt);
            }
        } catch (Exception ignored) {
        } finally {
            if (audioRecord != null) {
                try { audioRecord.stop(); } catch (Exception ignored) {}
                try { audioRecord.release(); } catch (Exception ignored) {}
                audioRecord = null;
            }
        }
    }

    private void sendDtmfEvent(int code, InetAddress dst, int dstPort) {
        byte[] pkt = new byte[16];
        long eventTs = timestamp;
        int pt = telEventPt;
        try {
            // 3 packets during tone (160, 320, 480 samples) + 3 end packets (640 samples)
            for (int i = 0; i < 6 && running; i++) {
                boolean marker = (i == 0);
                boolean end = (i >= 3);
                int dur = (i < 3) ? (i + 1) * FRAME_SAMPLES : 4 * FRAME_SAMPLES;
                writeRtpHeader(pkt, pt, marker, seqNum++, eventTs, ssrc);
                pkt[12] = (byte) (code & 0xFF);
                pkt[13] = (byte) ((end ? 0x80 : 0x00) | 10); // E-bit + volume=10
                pkt[14] = (byte) ((dur >> 8) & 0xFF);
                pkt[15] = (byte) (dur & 0xFF);
                socket.send(new DatagramPacket(pkt, 16, dst, dstPort));
                if (i < 3) Thread.sleep(20);
            }
            timestamp += 4 * FRAME_SAMPLES;
        } catch (Exception ignored) {
        }
    }

    private void rxLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            int minBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int trackBufSize = Math.max(minBuf, FRAME_SAMPLES * 2 * 4);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                AudioFormat fmt = new AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build();
                audioTrack = new AudioTrack(attrs, fmt, trackBufSize, AudioTrack.MODE_STREAM,
                        AudioManager.AUDIO_SESSION_ID_GENERATE);
            } else {
                audioTrack = new AudioTrack(
                        AudioManager.STREAM_VOICE_CALL,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        trackBufSize,
                        AudioTrack.MODE_STREAM);
            }

            if (audioTrack.getState() != AudioTrack.STATE_INITIALIZED) {
                return;
            }
            audioTrack.play();

            byte[] buf = new byte[1500];
            short[] pcm = new short[480]; // Up to 60ms ptime without reallocation
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);

            while (running) {
                socket.receive(pkt);
                if (!rxEnabled) continue;
                int len = pkt.getLength();
                if (len < 12) continue;

                int b0 = buf[0] & 0xFF;
                if ((b0 & 0xC0) != 0x80) continue; // Not RTP v2

                int cc = b0 & 0x0F;
                boolean hasExt = (b0 & 0x10) != 0;
                boolean hasPad = (b0 & 0x20) != 0;
                int headerLen = 12 + cc * 4;
                if (headerLen > len) continue;

                if (hasExt) {
                    if (headerLen + 4 > len) continue;
                    int extWords = ((buf[headerLen + 2] & 0xFF) << 8) | (buf[headerLen + 3] & 0xFF);
                    headerLen += 4 + extWords * 4;
                    if (headerLen > len) continue;
                }

                int payloadEnd = len;
                if (hasPad) {
                    int padLen = buf[len - 1] & 0xFF;
                    payloadEnd = len - padLen;
                    if (payloadEnd <= headerLen) continue;
                }

                int pt = buf[1] & 0x7F;
                if (pt != 0 && pt != 8) continue; // Ignore DTMF/CN/RTCP muxed packets

                int samples = payloadEnd - headerLen;
                if (samples <= 0) continue;
                if (samples > pcm.length) {
                    pcm = new short[samples];
                }

                if (pt == 8) {
                    for (int i = 0; i < samples; i++) {
                        pcm[i] = G711.alawToLinear(buf[headerLen + i]);
                    }
                } else {
                    for (int i = 0; i < samples; i++) {
                        pcm[i] = G711.ulawToLinear(buf[headerLen + i]);
                    }
                }
                audioTrack.write(pcm, 0, samples);
            }
        } catch (Exception ignored) {
        } finally {
            if (audioTrack != null) {
                try { audioTrack.stop(); } catch (Exception ignored) {}
                try { audioTrack.release(); } catch (Exception ignored) {}
                audioTrack = null;
            }
        }
    }

    private static void writeRtpHeader(byte[] buf, int pt, boolean marker, int seq, long ts, int ssrc) {
        buf[0] = (byte) 0x80;
        buf[1] = (byte) ((marker ? 0x80 : 0x00) | (pt & 0x7F));
        buf[2] = (byte) ((seq >> 8) & 0xFF);
        buf[3] = (byte) (seq & 0xFF);
        buf[4] = (byte) ((ts >> 24) & 0xFF);
        buf[5] = (byte) ((ts >> 16) & 0xFF);
        buf[6] = (byte) ((ts >> 8) & 0xFF);
        buf[7] = (byte) (ts & 0xFF);
        buf[8] = (byte) ((ssrc >> 24) & 0xFF);
        buf[9] = (byte) ((ssrc >> 16) & 0xFF);
        buf[10] = (byte) ((ssrc >> 8) & 0xFF);
        buf[11] = (byte) (ssrc & 0xFF);
    }

    private static int dtmfCharToCode(char ch) {
        if (ch >= '0' && ch <= '9') return ch - '0';
        if (ch == '*') return 10;
        if (ch == '#') return 11;
        if (ch >= 'A' && ch <= 'D') return 12 + (ch - 'A');
        if (ch >= 'a' && ch <= 'd') return 12 + (ch - 'a');
        return -1;
    }
}
