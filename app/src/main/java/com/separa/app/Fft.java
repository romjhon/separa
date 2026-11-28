package com.separa.app;

/**
 * FFT compleja para tamaños 2^m o 3·2^m (p. ej. 4096 o 6144).
 * Una instancia por hilo: reutiliza sus búferes internos.
 */
public final class Fft {
    private final int n;
    private final int m;          // tamaño del bloque potencia de 2
    private final boolean radix3;
    private final int[] rev;
    private final float[] cosM, sinM;   // twiddles de tamaño m
    private final float[] cosN, sinN;   // twiddles de tamaño n (para el paso radix-3)
    private final float[][] subRe, subIm;

    public Fft(int n) {
        this.n = n;
        if (Integer.bitCount(n) == 1) {
            radix3 = false;
            m = n;
        } else if (n % 3 == 0 && Integer.bitCount(n / 3) == 1) {
            radix3 = true;
            m = n / 3;
        } else {
            throw new IllegalArgumentException("Tamaño de FFT no soportado: " + n);
        }
        int bits = Integer.numberOfTrailingZeros(m);
        rev = new int[m];
        for (int i = 0; i < m; i++) rev[i] = Integer.reverse(i) >>> (32 - bits);
        if (m == 1) rev[0] = 0;
        cosM = new float[m / 2 + 1];
        sinM = new float[m / 2 + 1];
        for (int i = 0; i <= m / 2; i++) {
            double a = -2.0 * Math.PI * i / m;
            cosM[i] = (float) Math.cos(a);
            sinM[i] = (float) Math.sin(a);
        }
        cosN = new float[n];
        sinN = new float[n];
        for (int i = 0; i < n; i++) {
            double a = -2.0 * Math.PI * i / n;
            cosN[i] = (float) Math.cos(a);
            sinN[i] = (float) Math.sin(a);
        }
        subRe = new float[3][m];
        subIm = new float[3][m];
    }

    public int size() { return n; }

    /** FFT directa, en el lugar. */
    public void forward(float[] re, float[] im) {
        if (!radix3) {
            pow2(re, im, 0, 1, re, im);
            return;
        }
        for (int r = 0; r < 3; r++) pow2(re, im, r, 3, subRe[r], subIm[r]);
        final float c3 = -0.5f, s3 = (float) (-Math.sqrt(3.0) / 2.0); // e^{-2πi/3}
        for (int k = 0; k < m; k++) {
            float a0r = subRe[0][k], a0i = subIm[0][k];
            float w1r = cosN[k], w1i = sinN[k];
            float w2r = cosN[(2 * k) % n], w2i = sinN[(2 * k) % n];
            float b1r = subRe[1][k] * w1r - subIm[1][k] * w1i;
            float b1i = subRe[1][k] * w1i + subIm[1][k] * w1r;
            float b2r = subRe[2][k] * w2r - subIm[2][k] * w2i;
            float b2i = subRe[2][k] * w2i + subIm[2][k] * w2r;
            float sr = b1r + b2r, si = b1i + b2i;
            float dr = b1r - b2r, di = b1i - b2i;
            re[k] = a0r + sr;
            im[k] = a0i + si;
            // ω·b1 + ω²·b2 = c3·(b1+b2) + i·s3·(b1−b2)
            float tr = a0r + c3 * sr, ti = a0i + c3 * si;
            float ur = -s3 * di, ui = s3 * dr;
            re[k + m] = tr + ur;
            im[k + m] = ti + ui;
            re[k + 2 * m] = tr - ur;
            im[k + 2 * m] = ti - ui;
        }
    }

    /** FFT inversa normalizada (divide entre n), en el lugar. */
    public void inverse(float[] re, float[] im) {
        for (int i = 0; i < n; i++) im[i] = -im[i];
        forward(re, im);
        float inv = 1f / n;
        for (int i = 0; i < n; i++) {
            re[i] *= inv;
            im[i] = -im[i] * inv;
        }
    }

    /** FFT radix-2 de los elementos x[offset + k·stride], k < m, escrita en outRe/outIm[0..m). */
    private void pow2(float[] inRe, float[] inIm, int offset, int stride, float[] outRe, float[] outIm) {
        if (outRe == inRe) {
            // en el lugar (stride 1, offset 0): permutación por inversión de bits
            for (int i = 0; i < m; i++) {
                int j = rev[i];
                if (j > i) {
                    float t = outRe[i]; outRe[i] = outRe[j]; outRe[j] = t;
                    t = outIm[i]; outIm[i] = outIm[j]; outIm[j] = t;
                }
            }
        } else {
            for (int i = 0; i < m; i++) {
                int src = offset + rev[i] * stride;
                outRe[i] = inRe[src];
                outIm[i] = inIm[src];
            }
        }
        for (int len = 2; len <= m; len <<= 1) {
            int half = len >> 1, paso = m / len;
            for (int i = 0; i < m; i += len) {
                for (int j = 0; j < half; j++) {
                    float wr = cosM[j * paso], wi = sinM[j * paso];
                    int a = i + j, b = a + half;
                    float xr = outRe[b] * wr - outIm[b] * wi;
                    float xi = outRe[b] * wi + outIm[b] * wr;
                    outRe[b] = outRe[a] - xr;
                    outIm[b] = outIm[a] - xi;
                    outRe[a] += xr;
                    outIm[a] += xi;
                }
            }
        }
    }
}
