// Non-separable, potentially asymmetric PSFs. Measured kernels are
// centroid-aligned and combined using a median across isolated stars.
struct Spread {
    int radius = 0, used = 0;
    struct Tap {
        int x, y;
        float amplitude;
    };
    vector<Tap> taps;
    void build(Fits &src, const Doubles &p) {
        int mode = p[8];
        double sigma = p[5], beta = p[9], fwhm = sigma * 2.35482;
        radius = ceil(3 * float(sigma));
        if (!mode)
            return;
        need(mode >= 1 && mode <= 3);
        if (mode == 1)
            need(beta >= 1.1 && beta <= 10);
        radius = mode == 3 ? 7 : clamp(int(ceil(sigma * 4)), 3, 14);
        int size = 2 * radius + 1;
        Floats kernel(size * size);
        if (mode == 3) {
            need(p.size() <= 212 && p.size() % 2 == 0);
            const int r = 12, w = 2 * r + 1;
            vector<Floats> stamps;
            for (size_t j = 12; j + 1 < p.size() && stamps.size() < 24; j += 2) {
                if (p[j] < r || p[j + 1] < r || p[j] >= src.w - r - 1 || p[j + 1] >= src.h - r - 1)
                    continue;
                int l = round(p[j]) - r, t = round(p[j + 1]) - r;
                Floats a(w * w, 0), plane(w * w), ring;
                for (int k = 0; k < src.bands; k++) {
                    src.tile(l, t, w, w, k, plane.data());
                    for (int i = 0; i < w * w; i++)
                        a[i] += plane[i] / src.bands;
                }
                if (!all_of(a.begin(), a.end(), [](float v) { return isfinite(v); }))
                    continue;
                for (int i = 0; i < w * w; i++)
                    if (hypot(i % w - r, i / w - r) > 10)
                        ring.push_back(a[i]);
                float sky = median(ring.data(), ring.size());
                for (auto &z : ring)
                    z = abs(z - sky);
                float noise = 1.4826f * median(ring.data(), ring.size());
                auto peak = max_element(a.begin(), a.end());
                int pos = peak - a.begin();
                if (*peak - sky <= 8 * noise || hypot(pos % w - r, pos / w - r) > 3)
                    continue;
                if (count_if(a.begin(), a.end(), [&](float v) { return v >= sky + .995f * (*peak - sky); }) >
                    3)
                    continue;
                double x = 0, y = 0, total = 0;
                for (int i = 0; i < w * w; i++)
                    if (hypot(i % w - r, i / w - r) < 7) {
                        double flux = max(0.f, a[i] - sky - noise * 2);
                        x += flux * (i % w);
                        y += flux * (i / w);
                        total += flux;
                    }
                if (total <= 0)
                    continue;
                x /= total;
                y /= total;
                if (hypot(x - r, y - r) > 3)
                    continue;
                Floats stamp(size * size);
                double norm = 0;
                for (int i = 0; i < size * size; i++) {
                    double xx = x + i % size - radius, yy = y + i / size - radius;
                    float fx = xx - floor(xx), fy = yy - floor(yy);
                    auto q = a.data() + int(yy) * w + int(xx);
                    float val =
                        (1 - fy) * ((1 - fx) * q[0] + fx * q[1]) + fy * ((1 - fx) * q[w] + fx * q[w + 1]);
                    norm += stamp[i] = max(0.f, val - sky - noise);
                }
                if (norm > 0) {
                    for (auto &z : stamp)
                        z /= norm;
                    stamps.push_back(std::move(stamp));
                }
            }
            used = stamps.size();
            need(used >= 3);
            for (int i = 0; i < size * size; i++) {
                float v[24];
                for (int j = 0; j < used; j++)
                    v[j] = stamps[j][i];
                kernel[i] = median(v, used);
            }
        } else
            for (int i = 0; i < size * size; i++) {
                double r = hypot(i % size - radius, i / size - radius);
                double u = 3.23268 * r / fwhm;
                if (mode == 1)
                    kernel[i] = pow(1 + 4 * r * r * expm1(log(2.) / beta) / (fwhm * fwhm), -beta);
                else
                    kernel[i] = r == 0 ? 1 : pow(2 * ::j1(u) / u, 2);
            }
        float cutoff = *max_element(kernel.begin(), kernel.end()) * .0005f, sum = 0;
        for (int i = 0; i < size * size; i++)
            if (kernel[i] > cutoff) {
                taps.push_back({i % size - radius, i / size - radius, kernel[i]});
                sum += kernel[i];
            }
        need(sum > 0);
        for (auto &tap : taps)
            tap.amplitude /= sum;
    }
    void convolve(const Floats &input, Floats &model, int w, int h, bool transpose) const {
        fill(model.begin(), model.end(), 0.f);
        for (const auto &tap : taps) {
            int dx = transpose ? tap.x : -tap.x, dy = transpose ? tap.y : -tap.y;
            int lo = clamp(-dx, 0, w), hi = clamp(w - dx, 0, w);
            for (int y = 0; y < h; y++) {
                auto src = input.data() + clamp(y + dy, 0, h - 1) * w;
                auto dst = model.data() + y * w;
                for (int x = 0; x < lo; x++)
                    dst[x] += src[0] * tap.amplitude;
                for (int x = lo; x < hi; x++)
                    dst[x] += src[x + dx] * tap.amplitude;
                for (int x = hi; x < w; x++)
                    dst[x] += src[w - 1] * tap.amplitude;
            }
        }
    }
};
