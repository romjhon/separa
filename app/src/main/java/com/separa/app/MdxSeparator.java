package com.separa.app;

import java.io.IOException;

/**
 * Separación con un modelo MDX-Net (UVR) en formato ONNX.
 *
 * Replica el procesamiento de referencia de UVR / python-audio-separator:
 * STFT con ventana Hann periódica (center=True, relleno reflejado), 4 planos
 * [L.re, L.im, R.re, R.im] con los primeros dim_f bins, bins 0-2 en cero,
 * trozos de hop·(dim_t−1) muestras con 25 % de traslape y ventana Hanning,
 * y la segunda pista como mezcla − primaria·compensate.
 *
 * Trabaja en streaming: solo guarda en memoria un trozo a la vez y entrega
 * cada muestra terminada al {@link Sink}.
 */
public final class MdxSeparator {

    public interface Model { float[] run(float[] input) throws Exception; }

    public interface Source {
        int length();
        float sample(int channel, int index); // [-1, 1]
    }

    public interface Sink {
        /** primary = pista que predice el modelo; secondary = mezcla − primaria·compensate. */
        void write(float primaryL, float primaryR, float secondaryL, float secondaryR) throws IOException;
    }

    public interface Progress { void update(float fraction); }

    private final int nFft, hop, dimF, dimT, trim, chunk;
    private final float compensate, overlap;
    private final Fft fft;
    private final float[] window;      // Hann periódica de nFft
    private final float[] envelope;    // suma de ventana² para la iSTFT
    private final float[] fr, fi;

    public MdxSeparator(int nFft, int hop, int dimF, int dimT, float compensate, float overlap) {
        this.nFft = nFft;
        this.hop = hop;
        this.dimF = dimF;
        this.dimT = dimT;
        this.compensate = compensate;
        this.overlap = overlap;
        this.trim = nFft / 2;
        this.chunk = hop * (dimT - 1);
        if (dimF > nFft / 2) throw new IllegalArgumentException("dim_f demasiado grande");
        fft = new Fft(nFft);
        window = new float[nFft];
        for (int i = 0; i < nFft; i++) window[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / nFft));
        int padded = chunk + 2 * trim;
        envelope = new float[padded];
        for (int t = 0; t < dimT; t++) {
            for (int k = 0; k < nFft; k++) envelope[t * hop + k] += window[k] * window[k];
        }
        fr = new float[nFft];
        fi = new float[nFft];
    }

    public int inputSize() { return 4 * dimF * dimT; }

    /**
     * @param peak pico absoluto de la fuente (para normalizar la entrada a ±1, como UVR)
     */
    public void separate(Source src, float peak, Model model, Sink sink, Progress progress) throws Exception {
        final int n = src.length();
        final float norm = peak > 1e-6f ? 1f / peak : 1f;
        final float denorm = peak > 1e-6f ? peak : 1f;
        final int gen = chunk - 2 * trim;
        final int pad = gen + trim - (n % gen);
        final int total = trim + n + pad;               // largo de la "mixture" con relleno
        final int step = (int) ((1 - overlap) * chunk);

        float[] accL = new float[chunk], accR = new float[chunk], div = new float[chunk];
        float[] partL = new float[chunk], partR = new float[chunk];
        float[] outL = new float[chunk], outR = new float[chunk];
        float[] input = new float[inputSize()];
        int base = 0;                                    // índice global de acc[0]
        int chunks = (total + step - 1) / step, hecho = 0;

        for (int start = 0; start < total; start += step) {
            int end = Math.min(start + chunk, total);
            int actual = end - start;

            for (int j = 0; j < chunk; j++) {
                int o = start + j - trim;                // índice en la fuente original
                if (j < actual && o >= 0 && o < n) {
                    partL[j] = src.sample(0, o) * norm;
                    partR[j] = src.sample(1, o) * norm;
                } else {
                    partL[j] = 0f;
                    partR[j] = 0f;
                }
            }

            stft(partL, partR, input);
            float[] pred = model.run(input);
            if (pred.length != input.length) throw new IllegalStateException("Salida del modelo con tamaño inesperado");
            istft(pred, outL, outR);

            for (int j = 0; j < actual; j++) {
                float w = actual == 1 ? 1f : (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * j / (actual - 1)));
                int g = start + j - base;
                accL[g] += outL[j] * w;
                accR[g] += outR[j] * w;
                div[g] += w;
            }

            int nextStart = start + step;
            int finalUpTo = nextStart >= total ? total : nextStart;   // posiciones globales < finalUpTo ya están completas
            int count = finalUpTo - base;
            for (int g = 0; g < count; g++) {
                int o = base + g - trim;
                if (o < 0 || o >= n) continue;
                float d = div[g];
                float pl = d > 0 ? accL[g] / d * denorm : 0f;
                float pr = d > 0 ? accR[g] / d * denorm : 0f;
                float ml = src.sample(0, o), mr = src.sample(1, o);
                sink.write(pl, pr, ml - pl * compensate, mr - pr * compensate);
            }
            // desplazar el acumulador
            int keep = chunk - count;
            if (keep > 0) {
                System.arraycopy(accL, count, accL, 0, keep);
                System.arraycopy(accR, count, accR, 0, keep);
                System.arraycopy(div, count, div, 0, keep);
            }
            for (int g = Math.max(keep, 0); g < chunk; g++) { accL[g] = 0f; accR[g] = 0f; div[g] = 0f; }
            base = finalUpTo;

            hecho++;
            if (progress != null) progress.update(Math.min(1f, hecho / (float) chunks));
        }
    }

    /** Entrada de longitud `chunk` por canal → tensor plano [4, dimF, dimT]. */
    void stft(float[] l, float[] r, float[] out) {
        final int len = l.length;
        for (int t = 0; t < dimT; t++) {
            int s0 = t * hop - trim;
            for (int k = 0; k < nFft; k++) {
                int idx = s0 + k;
                if (idx < 0) idx = -idx;                          // reflejo sin repetir el borde
                else if (idx >= len) idx = 2 * (len - 1) - idx;
                float w = window[k];
                fr[k] = l[idx] * w;
                fi[k] = r[idx] * w;
            }
            fft.forward(fr, fi);
            for (int f = 0; f < dimF; f++) {
                int c = f == 0 ? 0 : nFft - f;
                float ar = fr[f], ai = fi[f], br = fr[c], bi = -fi[c];   // B = conj(Z[N−f])
                float lr = 0.5f * (ar + br), li = 0.5f * (ai + bi);
                float rr = 0.5f * (ai - bi), ri = -0.5f * (ar - br);
                if (f < 3) { lr = li = rr = ri = 0f; }                     // UVR anula los 3 primeros bins
                out[(0 * dimF + f) * dimT + t] = lr;
                out[(1 * dimF + f) * dimT + t] = li;
                out[(2 * dimF + f) * dimT + t] = rr;
                out[(3 * dimF + f) * dimT + t] = ri;
            }
        }
    }

    /** Tensor plano [4, dimF, dimT] → señal de longitud `chunk` por canal. */
    void istft(float[] spec, float[] outL, float[] outR) {
        final int padded = chunk + 2 * trim;
        float[] yl = new float[padded], yr = new float[padded];
        final int half = nFft / 2;
        for (int t = 0; t < dimT; t++) {
            for (int f = 0; f <= half; f++) {
                float lr = 0, li = 0, rr = 0, ri = 0;
                if (f < dimF) {
                    lr = spec[(0 * dimF + f) * dimT + t];
                    li = spec[(1 * dimF + f) * dimT + t];
                    rr = spec[(2 * dimF + f) * dimT + t];
                    ri = spec[(3 * dimF + f) * dimT + t];
                }
                if (f == 0 || f == half) { li = 0f; ri = 0f; }    // irfft ignora la parte imaginaria aquí
                // Z = L + i·R
                fr[f] = lr - ri;
                fi[f] = li + rr;
                if (f != 0 && f != half) {
                    // Z[N−f] = conj(L) + i·conj(R)
                    fr[nFft - f] = lr + ri;
                    fi[nFft - f] = -li + rr;
                }
            }
            fft.inverse(fr, fi);
            int s0 = t * hop;
            for (int k = 0; k < nFft; k++) {
                float w = window[k];
                yl[s0 + k] += fr[k] * w;
                yr[s0 + k] += fi[k] * w;
            }
        }
        for (int j = 0; j < chunk; j++) {
            float e = envelope[j + trim];
            outL[j] = e > 1e-11f ? yl[j + trim] / e : 0f;
            outR[j] = e > 1e-11f ? yr[j + trim] / e : 0f;
        }
    }
}
