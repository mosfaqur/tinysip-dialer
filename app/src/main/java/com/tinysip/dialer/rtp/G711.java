package com.tinysip.dialer.rtp;

/**
 * ITU-T G.711 u-law (PCMU) and A-law (PCMA) codec with 512-byte decode LUTs
 * and zero-allocation encoding.
 */
public final class G711 {
    private static final int BIAS = 0x84;
    private static final int CLIP = 32635;

    private static final short[] ULAW_DECODE = new short[256];
    private static final short[] ALAW_DECODE = new short[256];

    static {
        for (int i = 0; i < 256; i++) {
            ULAW_DECODE[i] = decodeUlawSample((byte) i);
            ALAW_DECODE[i] = decodeAlawSample((byte) i);
        }
    }

    private G711() {}

    public static byte linearToUlaw(short pcm) {
        int sample = pcm;
        int sign = (sample < 0) ? 0x80 : 0;
        if (sign != 0) sample = -sample;
        if (sample > CLIP) sample = CLIP;
        sample += BIAS;

        int exponent = 7;
        for (int expMask = 0x4000; (sample & expMask) == 0 && exponent > 0; exponent--, expMask >>= 1) {
        }
        int mantissa = (sample >> (exponent + 3)) & 0x0F;
        return (byte) ~(sign | (exponent << 4) | mantissa);
    }

    public static byte linearToAlaw(short pcm) {
        int sample = pcm;
        int sign = 0;
        if (sample < 0) {
            sign = 0x80;
            sample = -sample - 1;
        }
        if (sample > 32767) sample = 32767;

        int exponent = 7;
        for (int expMask = 0x4000; (sample & expMask) == 0 && exponent > 0; exponent--, expMask >>= 1) {
        }
        int mantissa = (exponent == 0) ? (sample >> 4) & 0x0F : (sample >> (exponent + 3)) & 0x0F;
        int alaw = sign | (exponent << 4) | mantissa;
        return (byte) (alaw ^ 0x55);
    }

    public static short ulawToLinear(byte u) {
        return ULAW_DECODE[u & 0xFF];
    }

    public static short alawToLinear(byte a) {
        return ALAW_DECODE[a & 0xFF];
    }

    private static short decodeUlawSample(byte uVal) {
        int u = ~uVal & 0xFF;
        int sign = u & 0x80;
        int exponent = (u >> 4) & 0x07;
        int mantissa = u & 0x0F;
        int sample = ((mantissa << 3) + BIAS) << exponent;
        sample -= BIAS;
        return (short) (sign != 0 ? -sample : sample);
    }

    private static short decodeAlawSample(byte aVal) {
        int a = (aVal & 0xFF) ^ 0x55;
        int sign = a & 0x80;
        int exponent = (a >> 4) & 0x07;
        int mantissa = a & 0x0F;
        int sample = (exponent == 0)
                ? ((mantissa << 4) + 8)
                : (((mantissa << 4) + 0x108) << (exponent - 1));
        return (short) (sign != 0 ? -sample : sample);
    }
}
