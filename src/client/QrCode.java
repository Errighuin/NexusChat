package nexuschatgui;

import java.nio.charset.StandardCharsets;

/** Generatore di QR code autonomo (modalita' byte, livello M, versioni 1-10). Nessuna libreria esterna. */
public final class QrCode {

    private static final int[] ECC_PER_BLOCK = {0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26};
    private static final int[] BLOCKS = {0, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5};

    public final int size;
    private final boolean[][] mod;
    private final boolean[][] fn;

    public boolean get(int x, int y) {
        return x >= 0 && y >= 0 && x < size && y < size && mod[y][x];
    }

    public static QrCode encode(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        for (int ver = 1; ver <= 10; ver++) {
            int cap = rawModules(ver) / 8 - ECC_PER_BLOCK[ver] * BLOCKS[ver];
            int need = (4 + (ver < 10 ? 8 : 16) + data.length * 8 + 7) / 8;
            if (need <= cap) {
                return new QrCode(ver, data, cap);
            }
        }
        throw new IllegalArgumentException("Testo troppo lungo per il QR");
    }

    private QrCode(int ver, byte[] data, int cap) {
        size = ver * 4 + 17;
        mod = new boolean[size][size];
        fn = new boolean[size][size];

        // bit dei dati
        StringBuilder bits = new StringBuilder();
        append(bits, 4, 4);
        append(bits, data.length, ver < 10 ? 8 : 16);
        for (byte b : data) {
            append(bits, b & 0xFF, 8);
        }
        append(bits, 0, Math.min(4, cap * 8 - bits.length()));
        while (bits.length() % 8 != 0) {
            bits.append('0');
        }
        byte[] cw = new byte[cap];
        for (int i = 0; i < bits.length(); i++) {
            if (bits.charAt(i) == '1') {
                cw[i / 8] |= 1 << (7 - i % 8);
            }
        }
        for (int i = bits.length() / 8, pad = 0xEC; i < cap; i++, pad ^= 0xEC ^ 0x11) {
            cw[i] = (byte) pad;
        }

        byte[] all = interleave(cw, ver);
        drawFunctions(ver);
        place(all);

        int best = 0;
        long bestPen = Long.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            mask(m);
            drawFormat(m);
            long p = penalty();
            if (p < bestPen) {
                bestPen = p;
                best = m;
            }
            mask(m); // annulla (xor)
        }
        mask(best);
        drawFormat(best);
    }

    private static void append(StringBuilder sb, int val, int len) {
        for (int i = len - 1; i >= 0; i--) {
            sb.append(((val >>> i) & 1) == 1 ? '1' : '0');
        }
    }

    private static int rawModules(int v) {
        int r = (16 * v + 128) * v + 64;
        if (v >= 2) {
            int n = v / 7 + 2;
            r -= (25 * n - 10) * n - 55;
            if (v >= 7) {
                r -= 36;
            }
        }
        return r;
    }

    // ---------- Reed-Solomon ----------
    private static int mul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static byte[] rs(byte[] data, int off, int len, int deg) {
        int[] gen = new int[deg];
        gen[deg - 1] = 1;
        int root = 1;
        for (int i = 0; i < deg; i++) {
            for (int j = 0; j < deg; j++) {
                gen[j] = mul(gen[j], root);
                if (j + 1 < deg) {
                    gen[j] ^= gen[j + 1];
                }
            }
            root = mul(root, 2);
        }
        byte[] res = new byte[deg];
        for (int i = 0; i < len; i++) {
            int f = (data[off + i] & 0xFF) ^ (res[0] & 0xFF);
            System.arraycopy(res, 1, res, 0, deg - 1);
            res[deg - 1] = 0;
            for (int j = 0; j < deg; j++) {
                res[j] ^= mul(gen[j], f);
            }
        }
        return res;
    }

    private static byte[] interleave(byte[] data, int ver) {
        int nb = BLOCKS[ver], ecc = ECC_PER_BLOCK[ver], raw = rawModules(ver) / 8;
        int shortBlocks = nb - raw % nb, shortLen = raw / nb;
        byte[][] blocks = new byte[nb][];
        byte[][] eccs = new byte[nb][];
        for (int i = 0, k = 0; i < nb; i++) {
            int dl = shortLen - ecc + (i < shortBlocks ? 0 : 1);
            blocks[i] = new byte[dl];
            System.arraycopy(data, k, blocks[i], 0, dl);
            eccs[i] = rs(data, k, dl, ecc);
            k += dl;
        }
        byte[] out = new byte[raw];
        int p = 0;
        for (int i = 0; i <= shortLen - ecc; i++) {
            for (int j = 0; j < nb; j++) {
                if (i < blocks[j].length) {
                    out[p++] = blocks[j][i];
                }
            }
        }
        for (int i = 0; i < ecc; i++) {
            for (int j = 0; j < nb; j++) {
                out[p++] = eccs[j][i];
            }
        }
        return out;
    }

    // ---------- disegno ----------
    private void set(int x, int y, boolean dark) {
        if (x >= 0 && y >= 0 && x < size && y < size) {
            mod[y][x] = dark;
            fn[y][x] = true;
        }
    }

    private void drawFunctions(int ver) {
        for (int i = 0; i < size; i++) {
            set(6, i, i % 2 == 0);
            set(i, 6, i % 2 == 0);
        }
        finder(3, 3);
        finder(size - 4, 3);
        finder(3, size - 4);
        if (ver > 1) {
            int n = ver / 7 + 2;
            int step = (ver * 4 + n * 2 + 1) / (n * 2 - 2) * 2;
            int[] pos = new int[n];
            pos[0] = 6;
            for (int i = n - 1, p = size - 7; i >= 1; i--, p -= step) {
                pos[i] = p;
            }
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) {
                        continue;
                    }
                    for (int dy = -2; dy <= 2; dy++) {
                        for (int dx = -2; dx <= 2; dx++) {
                            set(pos[i] + dx, pos[j] + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
                        }
                    }
                }
            }
        }
        drawFormat(0);
        if (ver >= 7) {
            int rem = ver;
            for (int i = 0; i < 12; i++) {
                rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            }
            int bits = ver << 12 | rem;
            for (int i = 0; i < 18; i++) {
                boolean b = ((bits >>> i) & 1) != 0;
                int a = size - 11 + i % 3, c = i / 3;
                set(a, c, b);
                set(c, a, b);
            }
        }
    }

    private void finder(int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int d = Math.max(Math.abs(dx), Math.abs(dy));
                set(cx + dx, cy + dy, d != 2 && d != 4);
            }
        }
    }

    private void drawFormat(int m) {
        int data = (0 << 3) | m;          // livello M = 00
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        }
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) {
            set(8, i, bit(bits, i));
        }
        set(8, 7, bit(bits, 6));
        set(8, 8, bit(bits, 7));
        set(7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) {
            set(14 - i, 8, bit(bits, i));
        }
        for (int i = 0; i < 8; i++) {
            set(size - 1 - i, 8, bit(bits, i));
        }
        for (int i = 8; i < 15; i++) {
            set(8, size - 15 + i, bit(bits, i));
        }
        set(8, size - 8, true);
    }

    private static boolean bit(int x, int i) {
        return ((x >>> i) & 1) != 0;
    }

    private void place(byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) {
                right = 5;
            }
            for (int v = 0; v < size; v++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean up = ((right + 1) & 2) == 0;
                    int y = up ? size - 1 - v : v;
                    if (!fn[y][x] && i < data.length * 8) {
                        mod[y][x] = bit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private void mask(int m) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean inv;
                switch (m) {
                    case 0: inv = (x + y) % 2 == 0; break;
                    case 1: inv = y % 2 == 0; break;
                    case 2: inv = x % 3 == 0; break;
                    case 3: inv = (x + y) % 3 == 0; break;
                    case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                    case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                if (!fn[y][x] && inv) {
                    mod[y][x] = !mod[y][x];
                }
            }
        }
    }

    private long penalty() {
        long p = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int a = 0; a < size; a++) {
                int run = 1;
                for (int b = 1; b < size; b++) {
                    boolean cur = pass == 0 ? mod[a][b] : mod[b][a];
                    boolean prev = pass == 0 ? mod[a][b - 1] : mod[b - 1][a];
                    if (cur == prev) {
                        run++;
                        if (run == 5) {
                            p += 3;
                        } else if (run > 5) {
                            p++;
                        }
                    } else {
                        run = 1;
                    }
                }
            }
        }
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                if (mod[y][x] == mod[y][x + 1] && mod[y][x] == mod[y + 1][x] && mod[y][x] == mod[y + 1][x + 1]) {
                    p += 3;
                }
            }
        }
        int dark = 0;
        for (boolean[] r : mod) {
            for (boolean b : r) {
                if (b) {
                    dark++;
                }
            }
        }
        p += Math.abs(dark * 20 - size * size * 10) / (size * size) * 10;
        return p;
    }
}
