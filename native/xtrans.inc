// Estimate residual AF-site offsets on the calibrated mosaic. Older Fuji
// models have hard-coded AF rectangles in Siril's fix_xtrans_af.c. Here
// accept only a repeatable green-phase bias across independent strips.
struct Fuji {
    bool edge = false;
    float phase[144] = {};
    int corrected = 0;
    void measure(Sensor &s, Calibration &cal) {
        if (s.period != 6 || s.f.w < 240 || s.f.h < 240)
            return;
        Floats tile;
        float bias[144][5] = {};
        for (int strip = 0; strip < 5; strip++) {
            int w = s.f.w, y0 = (s.f.h - 16) * (strip + 1) / 6;
            cal.tile(s, 0, y0, w, 16, 0, tile);
            Floats residual[144];
            for (int y = 2; y < 14; y++)
                for (int x = 2; x < w - 2; x++) {
                    if (s.band(x, y + y0) != 1)
                        continue;
                    float near[24];
                    int n = 0;
                    for (int j = -2; j <= 2; j++)
                        for (int i = -2; i <= 2; i++)
                            if ((i || j) && s.band(x + i, y + y0 + j) == 1)
                                near[n++] = tile[(y + j) * w + x + i];
                    float d = tile[y * w + x] - median(near, n);
                    if (isfinite(d))
                        residual[(y + y0) % 12 * 12 + x % 12].push_back(d);
                }
            for (int k = 0; k < 144; k++)
                if (!residual[k].empty())
                    bias[k][strip] = median(residual[k].data(), residual[k].size());
        }
        for (int k = 0; k < 144; k++) {
            float mid = median(bias[k], 5), dev[5];
            for (int j = 0; j < 5; j++)
                dev[j] = abs(bias[k][j] - mid);
            int agree = 0;
            for (float z : bias[k])
                agree += z * mid > 0;
            if (agree == 5 && abs(mid) > max(.75f, 5 * median(dev, 5)) && abs(mid) < 128) {
                phase[k] = mid;
                corrected++;
            }
        }
    }
    void correct(Floats &p, int l, int t, int w, int h) const {
        if (!corrected)
            return;
        for (int j = 0; j < h; j++)
            for (int i = 0; i < w; i++)
                p[j * w + i] -= phase[(j + t) % 12 * 12 + (i + l) % 12];
    }
    // Guide green by local gradients. Interpolate R-G and B-G rather than
    // absolute intensities across the changing 6x6 pattern.
    void interpolate(const Sensor &s, const Floats &raw, int l, int t, int w, int h, Floats &data) const {
        const int n = w * h;
        // Precompute the 36 phase-specific stencils once per tile. Keep
        // coordinate checks for boundary taps only.
        struct Tap {
            int dx, dy, offset, k;
            float d2;
            bool pair;
        };
        struct Stencil {
            Tap taps[48];
            int count = 0;
        };
        Stencil green[36], chroma[36];
        for (int y = 6; y < 12; y++)
            for (int x = 6; x < 12; x++) {
                int phase = (y - 6) * 6 + x - 6, own = s.band(x, y);
                for (int j = -3; j <= 3; j++)
                    for (int i = -3; i <= 3; i++) {
                        int k = s.band(x + i, y + j);
                        if (own == k)
                            continue;
                        if (k == 1 && (abs(i) > 2 || abs(j) > 2))
                            continue;
                        auto &a = (k == 1 ? green : chroma)[phase];
                        a.taps[a.count++] = {
                            i, j, i + j * w, k, float(i * i + j * j), s.band(x - i, y - j) == 1};
                    }
            }
        auto inside = [&](int x, int y) { return unsigned(x) < unsigned(w) && unsigned(y) < unsigned(h); };
        Floats g(n);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int id = y * w + x;
                auto &a = green[(y + t) % 6 * 6 + (x + l) % 6];
                if (!a.count) {
                    g[id] = raw[id];
                    continue;
                }
                bool border = x < 2 || y < 2 || x >= w - 2 || y >= h - 2;
                float total = 0, norm = 0, scale = 1 + abs(raw[id]) * .018f;
                for (int i = 0; i < a.count; i++) {
                    auto &tap = a.taps[i];
                    if (border && !inside(x + tap.dx, y + tap.dy))
                        continue;
                    float weight = 1.f / tap.d2;
                    if (tap.pair && (!border || inside(x - tap.dx, y - tap.dy))) {
                        float grad = abs(raw[id + tap.offset] - raw[id - tap.offset]);
                        weight *= 1 + 5.f / (1 + grad / scale);
                    }
                    total += weight * raw[id + tap.offset];
                    norm += weight;
                }
                g[id] = norm > 0 ? total / norm : raw[id];
            }
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int id = y * w + x, own = s.band(l + x, t + y);
                auto &a = chroma[(y + t) % 6 * 6 + (x + l) % 6];
                bool border = x < 3 || y < 3 || x >= w - 3 || y >= h - 3;
                float diff[3] = {}, weights[3] = {}, scale = 1 + .04f * abs(g[id]);
                for (int i = 0; i < a.count; i++) {
                    auto &tap = a.taps[i];
                    if (border && !inside(x + tap.dx, y + tap.dy))
                        continue;
                    int q = id + tap.offset;
                    float weight = 1.f / (tap.d2 * (1 + abs(g[q] - g[id]) / scale));
                    diff[tap.k] += weight * (raw[q] - g[q]);
                    weights[tap.k] += weight;
                }
                float rgb[3] = {g[id], g[id], g[id]};
                for (int k : {0, 2})
                    rgb[k] = k == own ? raw[id] : g[id] + diff[k] / max(1.e-12f, weights[k]);
                for (int k = 0; k < 3; k++) {
                    const auto *m = s.matrix + 3 * k;
                    data[k * n + id] = m[0] * rgb[0] + m[1] * rgb[1] + m[2] * rgb[2];
                }
            }
    }
};
