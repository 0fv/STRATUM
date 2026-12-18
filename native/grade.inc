// Generalized hyperbolic stretch in integral form. Same shape convention as
// Siril GHTsetup. Linear extensions at LP/HP meet the curve tangentially.
struct Hyperbolic {
    double b, d, sp, lp, hp, zero, span;
    double primitive(double x) const {
        double u = d * abs(x - sp), z;
        if (abs(b) < 1e-7)
            z = -expm1(-u);
        else if (b > 0)
            z = -expm1(-log1p(u * b) / b);
        else if (abs(b + 1) < 1e-7)
            z = log1p(u);
        else
            z = expm1((1 + 1 / b) * log1p(-b * u)) / (-b - 1);
        return x < sp ? -z : z;
    }
    double slope(double x) const {
        double u = d * abs(x - sp);
        if (abs(b) < 1e-7)
            return d * exp(-u);
        return d * exp(log1p(u * abs(b)) * (b < 0 ? 1 / b : -1 - 1 / b));
    }
    Hyperbolic(double shape, double strength, double pivot, double shadows, double highlights)
        : b(shape), d(strength), sp(pivot), lp(min(sp, shadows)), hp(max(sp, highlights)) {
        zero = primitive(lp) - lp * slope(lp);
        span = primitive(hp) + (1 - hp) * slope(hp) - zero;
        need(span > 0 && isfinite(span));
    }
    double eval(double x) const {
        auto q = clamp(x, lp, hp);
        return (primitive(q) + (x == q ? 0 : (x - q) * slope(q)) - zero) / span;
    }
};

// Piecewise cubic Hermite curves with monotonic slopes between adjacent
// control points. Identity knots are exactly linear.
inline float curve(const float *nodes, float value) {
    float x = clamp(value, 0.f, 1.f) * 8;
    int i = min(7, int(x));
    float t = x - i;
    auto slope = [&](int j) {
        if (j == 0)
            return nodes[1] - nodes[0];
        if (j == 8)
            return nodes[8] - nodes[7];
        float a = nodes[j] - nodes[j - 1], b = nodes[j + 1] - nodes[j];
        return a * b <= 0 ? 0.f : 2 * a * b / (a + b);
    };
    return nodes[i] + (nodes[i + 1] - nodes[i]) * t * t * (3 - 2 * t) + slope(i) * t * (1 - t) * (1 - t) -
           slope(i + 1) * t * t * (1 - t);
}

struct Transfer {
    float p[115] = {};
    Floats lut, table, field, hist;
    Hyperbolic hyp{1, 1, 0, 0, 1};
    float invAsinh = 1.f;
    int levels = 2, grid = 0;
    bool linked = false, advanced = false, model = false;
    bool bgDivide = false, scnrPreserve = false, hasHueSat = false;
    float hueSat[6] = {1, 1, 1, 1, 1, 1}, skyMean = 1.f;
    static float lookup(const float *values, float t) {
        t = clamp(t, 0.f, 1.f) * 16384;
        int i = min(16383, int(t));
        return values[i] + (values[i + 1] - values[i]) * (t - i);
    }
    // Direct 32-bit float stretch (avoids 14-bit uniform LUT quantization in deep shadows)
    float stretch(float x) const {
        x = clamp(x, 0.f, 1.f);
        if (p[4] == 1)
            x = asinhf(x * p[3]) * invAsinh;
        else if (p[4] == 2)
            x = p[61] ? lookup(lut.data(), x) : float(hyp.eval(x));
        float m = p[2];
        return (m - 1.f) * x / ((2.f * m - 1.f) * x - m);
    }
    Transfer(const Doubles &v) : lut(16385), table(3 * 16385) {
        const bool full = v.size() >= 115;
        copy_n(v.begin(), full ? 115 : 58, p);
        need(p[1] > p[0] && p[2] > 0 && p[2] < 1 && p[3] > 0);
        if (!full) {
            p[58] = 1;
            p[60] = 1;
            p[63] = 2;
            for (int i = 0; i < 36; i++)
                p[77 + i] = (i % 9) * .125f;
        }
        advanced = p[63] > 2;
        levels = advanced ? 5 : 2;
        model = p[114] != 0;
        linked = p[4] == 2 && p[62] != 0;
        invAsinh = 1.f / max(1e-10f, asinhf(p[3]));
        hyp = Hyperbolic(p[58], p[3], p[5], p[59], p[60]);
        if (p[4] == 2 && p[61] != 0) {
            Floats direct(16385);
            for (int i = 0; i <= 16384; i++)
                direct[i] = hyp.eval(i / 16384.);
            int j = 0;
            for (int i = 0; i <= 16384; i++) {
                float y = i / 16384.f;
                while (j < 16383 && direct[j + 1] < y)
                    ++j;
                lut[i] = (j + (y - direct[j]) / max(1.e-10f, direct[j + 1] - direct[j])) / 16384;
            }
        }
        for (int i = 0; i <= 16384; i++) {
            auto base = curve(p + 77, i / 16384.f);
            for (int k = 0; k < 3; k++)
                table[k * 16385 + i] = curve(p + 86 + 9 * k, base);
        }
        int start = 115;
        if (p[113] != 0) {
            need(p[113] == 65 && v.size() >= 115 + 65 * 65 * 3);
            start += 65 * 65 * 3;
            field.assign(v.begin() + 115, v.begin() + start);
        }
        if (p[74] > 0 && !model) {
            need(int(v.size()) >= start + 256 * 256 * 3);
            buildHist(v.data() + start);
            start += 256 * 256 * 3;
        }
        if (int(v.size()) == start + 9) {
            bgDivide = v[start] != 0;
            scnrPreserve = v[start + 1] != 0;
            for (int k = 0; k < 6; k++) {
                hueSat[k] = float(v[start + 2 + k]);
                if (fabsf(hueSat[k] - 1.f) > 1e-4f) hasHueSat = true;
            }
            skyMean = max(1e-4f, float(v[start + 8]));
        }
    }
    static float light(const float *rgb) { return .2126f * rgb[0] + .7152f * rgb[1] + .0722f * rgb[2]; }
    void transfer(float *rgb, float x, float y) const {
        int off = 0;
        float u = 0, v = 0;
        if (!field.empty()) {
            u = clamp(32 * (x + 1), 0.f, 63.99999f);
            v = clamp(32 * (y + 1), 0.f, 63.99999f);
            off = (int(v) * 65 + int(u)) * 3;
            u -= int(u);
            v -= int(v);
        }
        for (int c = 0; c < 3; c++) {
            auto q = p + 22 + c * 10;
            float sky;
            if (field.empty())
                sky = q[0] + x * (q[1] + x * (q[3] + q[6] * x + q[7] * y) + q[4] * y + q[8] * y * y) +
                      y * (q[2] + y * (q[5] + q[9] * y));
            else {
                auto f = field.data() + off + c;
                sky = (1 - v) * ((1 - u) * f[0] + u * f[3]) + v * ((1 - u) * f[195] + u * f[198]);
            }
            if (model) {
                rgb[c] = .5f + sky * 1.5f / (p[1] - p[0]);
                continue;
            }
            float val = bgDivide ? rgb[c] * (skyMean / max(1e-4f, skyMean + sky)) : (rgb[c] - sky);
            float z = (val - p[0]) * p[6 + c] / (p[1] - p[0]);
            rgb[c] = isfinite(z) ? max(0.f, z) : 0.f;
        }
        if (model)
            return;
        if (linked) {
            float l = light(rgb), lOut = stretch(l), gain = lOut / max(1.e-10f, l);
            float scaled[3] = {rgb[0] * gain, rgb[1] * gain, rgb[2] * gain};
            float maxC = max(scaled[0], max(scaled[1], scaled[2]));
            if (maxC > 1.f && maxC > lOut + 1e-6f) {
                float blend = (1.f - lOut) / (maxC - lOut);
                for (int c = 0; c < 3; c++)
                    scaled[c] = lOut + (scaled[c] - lOut) * blend;
            }
            for (int c = 0; c < 3; c++)
                rgb[c] = lookup(table.data() + 16385 * c, scaled[c]);
        } else {
            for (int c = 0; c < 3; c++)
                rgb[c] = lookup(table.data() + 16385 * c, stretch(rgb[c]));
        }
        if (p[10] > 0.f) {
            float l0 = light(rgb);
            rgb[1] -= p[10] * max(0.f, rgb[1] - .5f * (rgb[0] + rgb[2]));
            if (scnrPreserve) {
                float l1 = light(rgb);
                if (l1 > 1e-6f && l0 > l1) {
                    float k = min(2.f, l0 / l1);
                    for (int c = 0; c < 3; c++) rgb[c] = min(1.f, rgb[c] * k);
                }
            }
        }
        float l = light(rgb);
        float hueMult = 1.f;
        if (hasHueSat) {
            float mx = max(rgb[0], max(rgb[1], rgb[2])), mn = min(rgb[0], min(rgb[1], rgb[2]));
            float d = mx - mn;
            if (d > 1e-5f) {
                float h;
                if (mx == rgb[0]) h = fmodf((rgb[1] - rgb[2]) / d + 6.f, 6.f);
                else if (mx == rgb[1]) h = (rgb[2] - rgb[0]) / d + 2.f;
                else h = (rgb[0] - rgb[1]) / d + 4.f;
                int b0 = int(floorf(h)) % 6;
                int b1 = (b0 + 1) % 6;
                float frac = h - floorf(h);
                hueMult = hueSat[b0] * (1.f - frac) + hueSat[b1] * frac;
            }
        }
        float saturation = p[9] * hueMult * (1.f - p[11] * clamp((.45f - l) * 3, 0.f, 1.f));
        for (int c = 0; c < 3; c++)
            rgb[c] = l + saturation * (rgb[c] - l);
    }
    // Shared full-field histograms. Every strip, region and export uses
    // the same pixel sample, so local contrast never changes on a tile edge.
    void buildHist(const double *sample) {
        grid = int(p[76]);
        need(grid == 4 || grid == 8 || grid == 16);
        hist.resize(grid * grid * 256);
        int area = 65536 / (grid * grid);
        for (int j = 0; j < 256; j++)
            for (int i = 0; i < 256; i++) {
                auto f = sample + 3 * (256 * j + i);
                float rgb[] = {float(f[0]), float(f[1]), float(f[2])};
                transfer(rgb, (i + .5f) / 128 - 1, (j + .5f) / 128 - 1);
                int bin = clamp(int(light(rgb) * 255), 0, 255);
                hist[((j * grid / 256) * grid + i * grid / 256) * 256 + bin]++;
            }
        float limit = max(1.f, p[75] * area / 256);
        for (int i = 0; i < grid * grid; i++) {
            auto bins = hist.data() + i * 256;
            float excess = 0;
            for (int j = 0; j < 256; j++) {
                excess += max(0.f, bins[j] - limit);
                bins[j] = min(bins[j], limit);
            }
            float cdf = 0;
            for (int j = 0; j < 256; j++) {
                float z = bins[j] + excess / 256;
                bins[j] = (cdf + z * .5f) / area;
                cdf += z;
            }
        }
    }
    void color(float *rgb, float x, float y) const {
        transfer(rgb, x, y);
        if (!grid)
            return;
        float l = light(rgb);
        if (l <= 0 || l >= 1)
            return;
        float u = clamp((x + 1) * grid * .5f - .5f, 0.f, grid - 1.00001f);
        float v = clamp((y + 1) * grid * .5f - .5f, 0.f, grid - 1.00001f);
        int cell = int(v) * grid + int(u);
        u -= int(u);
        v -= int(v);
        float z = l * 255;
        int i = min(254, int(z));
        z -= i;
        auto cdf = [&](int c) {
            auto f = hist.data() + c * 256 + i;
            return (1 - z) * f[0] + z * f[1];
        };
        float target = (1 - v) * ((1 - u) * cdf(cell) + u * cdf(cell + 1)) +
                       v * ((1 - u) * cdf(cell + grid) + u * cdf(cell + grid + 1));
        float gain = 1 + p[74] * (target - l) / max(.008f, l);
        for (int k = 0; k < 3; k++)
            rgb[k] *= gain;
    }
    int halo() const { return model ? 0 : advanced ? 62 : (p[11] || p[12] || p[13]) ? 6 : 0; }
