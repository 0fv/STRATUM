// Additional linear operations. No asset or inference runtime is required.
// All profiles are measured in sensor coordinates, even for a central test.
namespace deep {
struct PhotometricPlane {
    float medianValue, spread;
};
PhotometricPlane samplePlane(Fits &src, int channel) {
    int dx = max(1, src.w / 160), dy = max(1, src.h / 160);
    long lo[] = {1, 1, channel + 1}, hi[] = {src.w, src.h, channel + 1}, stride[] = {dx, dy, 1};
    Floats data(((src.w + dx - 1) / dx) * ((src.h + dy - 1) / dy));
    fits_read_subset(src.p, TFLOAT, lo, hi, stride, nullptr, data.data(), nullptr, &src.status);
    need(!src.status);
    data.erase(remove_if(data.begin(), data.end(), [](float v) { return !isfinite(v); }), data.end());
    float mid = median(data.data(), data.size());
    for (float &v : data)
        v = abs(v - mid);
    return {mid, 1.4826f * median(data.data(), data.size())};
}

// Robust marginal medians minus their slowly varying local trend. A clipped
// star only affects its row if it covers more than half of the samples.
Floats bandProfile(Fits &src, int channel, bool columns, int radius, Callback &tick) {
    int lines = columns ? src.w : src.h, across = columns ? src.h : src.w;
    int step = max(1, across / 512), points = (across + step - 1) / step;
    Floats profile(lines), correct(lines), sample(points * 256), row(points);
    for (int start = 0; start < lines; start += 256) {
        tick(0);
        int n = min(256, lines - start);
        long lo[] = {columns ? 1 + start : 1, columns ? 1 : 1 + start, channel + 1};
        long hi[] = {columns ? start + n : src.w, columns ? src.h : start + n, channel + 1};
        long inc[] = {columns ? 1 : step, columns ? step : 1, 1};
        fits_read_subset(src.p, TFLOAT, lo, hi, inc, nullptr, sample.data(), nullptr, &src.status);
        need(!src.status);
        for (int i = 0; i < n; i++) {
            int count = 0;
            for (int j = 0; j < points; j++) {
                float v = sample[columns ? j * n + i : i * points + j];
                if (isfinite(v))
                    row[count++] = v;
            }
            profile[start + i] = count ? median(row.data(), count) : 0;
        }
    }
    Floats window(2 * radius + 1);
    for (int i = 0; i < lines; i++) {
        int m = 0;
        for (int j = max(0, i - radius); j <= min(lines - 1, i + radius); j++)
            window[m++] = profile[j];
        correct[i] = profile[i] - median(window.data(), m);
    }
    auto copy = correct;
    float shift = median(copy.data(), lines);
    for (float &v : correct)
        v -= shift;
    return correct;
}

float linearSample(const float *data, int w, int h, float x, float y) {
    x = clamp(x, 0.f, w - 1.0001f);
    y = clamp(y, 0.f, h - 1.0001f);
    int ix = min(w - 2, int(x)), iy = min(h - 2, int(y));
    float a = x - ix, b = y - iy;
    auto src = data + iy * w + ix;
    return (1 - b) * ((1 - a) * src[0] + a * src[1]) + b * ((1 - a) * src[w] + a * src[w + 1]);
}
// Detect compact, roughly round peaks. Use four robust, opposed sectors to
// reconstruct local sky gradients and feather smoothly into the surroundings.
int separate(const Floats &src, Floats &dst, Floats &stars, int w, int h, int bands, int mode, float noise,
             float threshold, float scale, float size, float amount, int left, int top, int tw, int th) {
    int n = w * h, count = 0;
    Floats light(n), mask(n);
    for (int i = 0; i < n; i++)
        light[i] = bands == 1 ? src[i] : .2126f * src[i] + .7152f * src[i + n] + .0722f * src[i + 2 * n];
    dst = src;
    stars.assign(n * bands, 0);
    for (int y = 4; y < h - 4; y++)
        for (int x = 4; x < w - 4; x++) {
            int pos = y * w + x;
            float value = light[pos];
            if (value <= light[pos - 1] || value < light[pos + 1] || value <= light[pos - w] ||
                value < light[pos + w])
                continue;
            if (value < max({light[pos - w - 1], light[pos + w - 1], light[pos - w + 1], light[pos + w + 1]}))
                continue;
            // Cheap early rejection then verify with local robust noise.
            float floor = min({light[pos - 4], light[pos + 4], light[pos - 4 * w], light[pos + 4 * w]});
            if (value - floor < threshold * noise * .55f)
                continue;
            int dist = min({x, w - 1 - x, y, h - 1 - y, 12});
            float ring[160];
            int m = 0;
            for (int j = -dist; j <= dist; j++)
                for (int i = -dist; i <= dist; i++) {
                    int d2 = i * i + j * j;
                    if (d2 <= dist * dist && d2 > (dist - 2) * (dist - 2))
                        ring[m++] = light[pos + i + j * w];
                }
            float bg = median(ring, m);
            for (int i = 0; i < m; i++)
                ring[i] = abs(ring[i] - bg);
            float local = max(noise, median(ring, m) * 1.4826f);
            float peak = value - bg;
            if (peak <= local * threshold)
                continue;
            int d = min(dist - 1, 7);
            float sum = 0, cx = 0, cy = 0, xx = 0, yy = 0, xy = 0;
            for (int j = -d; j <= d; j++)
                for (int i = -d; i <= d; i++) {
                    if (i * i + j * j > d * d)
                        continue;
                    float z = max(0.f, light[pos + i + j * w] - bg - max(local * 2, peak * .12f));
                    sum += z;
                    cx += i * z;
                    cy += j * z;
                    xx += i * i * z;
                    yy += j * j * z;
                    xy += i * j * z;
                }
            if (sum < peak * 1.18f)
                continue; // isolated hot pixel
            cx /= sum;
            cy /= sum;
            xx = xx / sum - cx * cx;
            yy = yy / sum - cy * cy;
            xy = xy / sum - cx * cy;
            float trace = xx + yy, ratio = hypotf(xx - yy, 2 * xy) / max(1.e-6f, trace);
            if (ratio > .62f || cx * cx + cy * cy > 2.4f || trace > 17.f)
                continue;
            float radius = clamp(scale * 3.7f * sqrtf(max(.25f, trace)), 2.5f, 16.f);
            int outer = min({int(ceil(radius)) + 3, x, y, w - 1 - x, h - 1 - y});
            if (outer < radius)
                continue;
            float sky[3][4];
            for (int k = 0; k < bands; k++) {
                float bins[4][160];
                int used[4] = {};
                for (int j = -outer; j <= outer; j++)
                    for (int i = -outer; i <= outer; i++) {
                        int d2 = i * i + j * j;
                        if (d2 > outer * outer || d2 < (outer - 2) * (outer - 2))
                            continue;
                        int sector = abs(i) > abs(j) ? int(i > 0) : 2 + int(j > 0);
                        bins[sector][used[sector]++] = src[k * n + pos + i + j * w];
                    }
                for (int q = 0; q < 4; q++)
                    sky[k][q] = median(bins[q], used[q]);
            }
            if (x >= left && x < left + tw && y >= top && y < top + th)
                count++;
            for (int j = -outer; j <= outer; j++)
                for (int i = -outer; i <= outer; i++) {
                    float r = hypotf(i - cx, j - cy) / radius;
                    if (r >= 1)
                        continue;
                    float a = clamp((1 - r) * 3, 0.f, 1.f);
                    a = a * a * (3 - 2 * a);
                    int q = pos + i + j * w;
                    if (a <= mask[q])
                        continue;
                    mask[q] = a;
                    for (int k = 0; k < bands; k++) {
                        const float *f = sky[k];
                        auto skyAt = [&](float u, float v) {
                            return .25f * (f[0] + f[1] + f[2] + f[3]) +
                                   .5f * ((f[1] - f[0]) * u + (f[3] - f[2]) * v) / (outer - 1);
                        };
                        int id = q + k * n;
                        float residual = a * max(0.f, src[id] - skyAt(i, j));
                        stars[id] = residual;
                        dst[id] = src[id] - residual;
                        if (mode == 1) {
                            float u = cx + (i - cx) / size, v = cy + (j - cy) / size;
                            float val = r >= size
                                            ? 0
                                            : max(0.f, linearSample(src.data() + k * n, w, h, x + u, y + v) -
                                                           skyAt(u, v));
                            dst[id] += amount * min(residual, val * a);
                        }
                    }
                }
        }
    if (mode == 2)
        dst = stars;
    if (mode == 3)
        dst.swap(mask);
    return count;
}
} // namespace deep

// Paths: result, linear input, optional companion output or star-layer input.
// Options: kind (4 star,5 deband,6 narrowband), center edge, mode, sensitivity,
// mask size, shrink, gain, row radius, strength, OIII blue fraction, equalize.
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_sky_stratum_Native_layers(JNIEnv *e, jobject, jobjectArray paths, jdoubleArray options, jobject alive) {
    using namespace deep;
    try {
        need(e->GetArrayLength(paths) == 3);
        Callback tick(e, alive);
        auto p = numbers(e, options, 11);
        int kind = p[0], edge = p[1], mode = p[2];
        need(kind >= 4 && kind <= 6 && edge >= 0 && edge <= 2048);
        need(mode >= 0 && mode <= 4 && p[3] >= 2 && p[3] <= 20 && p[4] >= .5 && p[4] <= 2 && p[5] >= .3 &&
             p[5] <= 1 && p[6] >= 0 && p[6] <= 2 && p[7] >= 2 && p[7] <= 256 && p[8] >= 0 && p[8] <= 2 &&
             p[9] >= 0 && p[9] <= 1);
        Fits src, out, companion;
        src.open(path(e, paths, 1).c_str());
        int w = edge ? min(src.w, edge) : src.w, h = edge ? min(src.h, edge) : src.h;
        int ox = (src.w - w) / 2, oy = (src.h - h) / 2, bands = src.bands;
        bool dual = kind == 6, rejoin = kind == 4 && mode == 4, split = kind == 4 && mode == 0;
        need(!dual || bands == 3);
        bool second = dual || split;
        int outbands = (dual || (kind == 4 && mode == 3)) ? 1 : bands;
        int stacked = clamp(atoi(key(src, "NCOMBINE", "1").c_str()), 1, 10000000);
        double seconds = atof(key(src, "EXPTIME", "0").c_str());
        auto start = [&](Fits &file, int slot, int planes, string labelText) {
            file.create(path(e, paths, slot).c_str(), w, h, planes, stacked);
            put(file, TDOUBLE, "EXPTIME", seconds);
            label(file, "PROCESS", labelText);
            auto obj = key(src, "OBJECT");
            if (!obj.empty())
                label(file, "OBJECT", obj);
            if (dual)
                label(file, "FILTER", labelText);
            auto group = key(src, "SRCGROUP");
            if (group.empty() && dual)
                group = to_string(hash<string>{}(path(e, paths, 1)));
            if (!group.empty())
                label(file, "SRCGROUP", group);
        };
        start(out, 0, outbands,
              dual        ? "Ha"
              : kind == 5 ? "BAND"
                          : vector<string>{"STARLESS", "SHRINK", "STARS", "MASK", "RECOMBINE"}[mode]);
        if (second)
            start(companion, 2, outbands, dual ? "OIII" : "STARS");
        if (rejoin) {
            companion.open(path(e, paths, 2).c_str());
            need(companion.w == src.w && companion.h == src.h && companion.bands == bands &&
                 key(companion, "PROCESS") == "STARS");
        }
        float noise = 0, scale = 1, offset = 0;
        Floats rows[3], cols[3];
        if (kind == 4 && !rejoin) {
            // High-pass MAD of adjacent pixel differences. Reject large star edges.
            Floats diff, plane;
            int len = min(2048, src.w);
            plane.resize(len);
            for (int y = 0; y < src.h; y += max(1, src.h / 96)) {
                src.tile((src.w - len) / 2, y, len, 1, min(1, bands - 1), plane.data());
                for (int i = 1; i < len; i++)
                    if (isfinite(plane[i] - plane[i - 1]))
                        diff.push_back(abs(plane[i] - plane[i - 1]));
            }
            noise = max(1.e-10f, median(diff.data(), diff.size()) * 1.04836f);
        }
        if (kind == 5)
            for (int k = 0; k < bands; k++) {
                if (mode != 1)
                    rows[k] = bandProfile(src, k, false, p[7], tick);
                if (mode != 0)
                    cols[k] = bandProfile(src, k, true, p[7], tick);
            }
        if (dual && p[10]) {
            auto g = samplePlane(src, 1), b = samplePlane(src, 2);
            if (b.spread > 0 && g.spread > 0)
                scale = clamp(g.spread / b.spread, .25f, 4.f);
            offset = g.medianValue - scale * b.medianValue;
        }
        int total = ((w + 767) / 768) * ((h + 511) / 512), done = 0, halo = kind == 4 && !rejoin ? 38 : 0;
        long bad = 0, stars = 0;
        Floats input, processed, extra, plane;
        for (int y = 0; y < h; y += 512)
            for (int x = 0; x < w; x += 768) {
                tick(done * 1000 / total);
                int tw = min(768, w - x), th = min(512, h - y), l = max(0, x + ox - halo),
                    t = max(0, y + oy - halo);
                int sw = min(src.w, ox + x + tw + halo) - l, sh = min(src.h, oy + y + th + halo) - t,
                    n = sw * sh;
                int lx = x + ox - l, ly = y + oy - t;
                input.resize(n * bands);
                for (int k = 0; k < bands; k++)
                    src.tile(l, t, sw, sh, k, input.data() + k * n);
                for (auto &z : input)
                    if (!isfinite(z)) {
                        bad++;
                        z = 0;
                    }
                if (dual) {
                    processed.assign(input.begin(), input.begin() + n);
                    extra.resize(n);
                    for (int i = 0; i < n; i++)
                        extra[i] = (1 - p[9]) * input[i + n] + p[9] * (input[i + 2 * n] * scale + offset);
                } else if (rejoin) {
                    processed = input;
                    extra.resize(n);
                    for (int k = 0; k < bands; k++) {
                        companion.tile(l, t, sw, sh, k, extra.data());
                        for (int i = 0; i < n; i++)
                            processed[k * n + i] += p[6] * extra[i];
                    }
                } else if (kind == 4)
                    stars += separate(input, processed, extra, sw, sh, bands, mode, noise, p[3], p[4], p[5],
                                      p[6], lx, ly, tw, th);
                else {
                    processed = input;
                    for (int k = 0; k < bands; k++)
                        for (int j = 0; j < sh; j++)
                            for (int i = 0; i < sw; i++)
                                processed[k * n + j * sw + i] -=
                                    p[8] * ((rows[k].empty() ? 0 : rows[k][j + t]) +
                                            (cols[k].empty() ? 0 : cols[k][i + l]));
                }
                plane.resize(tw * th);
                auto write = [&](Fits &f, const Floats &data) {
                    for (int k = 0; k < outbands; k++) {
                        for (int i = 0; i < th; i++)
                            copy_n(data.data() + n * k + (ly + i) * sw + lx, tw, plane.data() + i * tw);
                        for (auto &v : plane)
                            if (!isfinite(v)) {
                                v = 0;
                                bad++;
                            }
                        f.tile(x, y, tw, th, k, plane.data(), true);
                    }
                };
                write(out, processed);
                if (second)
                    write(companion, extra);
                tick(++done * 1000 / total);
            }
        need(out.close() && companion.close());
        return result(
            e, {double(w), double(h), double(bad), seconds, double(stacked), double(stars), scale, offset});
    } catch (...) {
        return nullptr;
    }
}
