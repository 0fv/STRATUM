// The same transfer function is used for a proxy, a native-resolution ROI and
// scanline export. Coordinates are always relative to the uncropped sensor.
#include <jpeglib.h>
#include <setjmp.h>
#ifdef __ARM_NEON
#include <arm_neon.h>
#endif
namespace deep {
struct Encoder {
    FILE *file = nullptr;
    jpeg_compress_struct jpeg{};
    struct Error {
        jpeg_error_mgr mgr;
        jmp_buf jump;
    } error;
    int width = 0;
    vector<unsigned char> line;
    ~Encoder() {
        if (jpeg.mem)
            jpeg_destroy_compress(&jpeg);
        if (file)
            fclose(file);
    }
    void start(string path, int w, int h, int format) {
        file = fopen(path.c_str(), "wb");
        need(file);
        width = w;
        if (format == 1) {
            // Baseline little-endian RGB, single uncompressed strip.
            auto u16 = [&](uint16_t v) { need(fwrite(&v, 2, 1, file) == 1); };
            auto u32 = [&](uint32_t v) { need(fwrite(&v, 4, 1, file) == 1); };
            auto tag = [&](int id, int type, int n, int v) {
                u16(id);
                u16(type);
                u32(n);
                u32(v);
            };
            u16(0x4949);
            u16(42);
            u32(8);
            u16(10);
            tag(256, 4, 1, w);
            tag(257, 4, 1, h);
            tag(258, 3, 3, 134);
            tag(259, 3, 1, 1);
            tag(262, 3, 1, 2);
            tag(273, 4, 1, 140);
            tag(277, 3, 1, 3);
            tag(278, 4, 1, h);
            tag(279, 4, 1, w * h * 6);
            tag(284, 3, 1, 1);
            u32(0);
            u16(16);
            u16(16);
            u16(16);
        } else {
            line.resize(w * 3);
            jpeg.err = jpeg_std_error(&error.mgr);
            error.mgr.error_exit = [](j_common_ptr c) { longjmp(reinterpret_cast<Error *>(c->err)->jump, 1); };
            if (setjmp(error.jump))
                throw 1;
            jpeg_create_compress(&jpeg);
            jpeg_stdio_dest(&jpeg, file);
            jpeg.image_width = w;
            jpeg.image_height = h;
            jpeg.input_components = 3;
            jpeg.in_color_space = JCS_RGB;
            jpeg_set_defaults(&jpeg);
            jpeg_set_quality(&jpeg, 95, TRUE);
            jpeg_start_compress(&jpeg, TRUE);
        }
    }
    void write(uint16_t *rgb) {
        if (line.empty()) {
            need(fwrite(rgb, 6, width, file) == size_t(width));
            return;
        }
        if (setjmp(error.jump))
            throw 1;
        for (int i = 0; i < 3 * width; i++)
            line[i] = rgb[i] >> 8;
        auto p = line.data();
        need(jpeg_write_scanlines(&jpeg, &p, 1) == 1);
    }
    void close() {
        if (!line.empty()) {
            if (setjmp(error.jump))
                throw 1;
            jpeg_finish_compress(&jpeg);
        }
        int status = fclose(file);
        file = nullptr;
        need(!status);
    }
};
#include "grade.inc"
    void wave(Floats &rgb, int w, int h) const {
        if (!halo())
            return;
        int n = w * h;
        Floats a(n), tmp(n), next(n);
        for (int i = 0; i < n; i++)
            a[i] = (rgb[i * 3] + 2 * rgb[i * 3 + 1] + rgb[i * 3 + 2]) * .25f;
        for (int level = 0; level < levels; level++) {
            int s = 1 << level;
            for (int pass = 0; pass < 2; pass++) {
                auto src = pass ? tmp.data() : a.data(), dst = pass ? next.data() : tmp.data();
                int d = pass ? w * s : s;
                for (int y = 0; y < h; y++) {
                    int x = 0;
                    if (!pass || (y >= 2 * s && y < h - 2 * s)) {
                        int lo = pass ? 0 : 2 * s, hi = pass ? w : w - 2 * s;
                        for (; x < min(lo, w); x++)
                            dst[y * w + x] = src[y * w + x];
#ifdef __ARM_NEON
                        for (; x + 4 <= hi; x += 4) {
                            auto q = src + y * w + x;
                            auto z = vaddq_f32(vld1q_f32(q - 2 * d), vld1q_f32(q + 2 * d));
                            z = vmlaq_n_f32(z, vaddq_f32(vld1q_f32(q - d), vld1q_f32(q + d)), 4);
                            vst1q_f32(dst + y * w + x, vmulq_n_f32(vmlaq_n_f32(z, vld1q_f32(q), 6), .0625f));
                        }
#endif
                        for (; x < hi; x++) {
                            auto q = src + y * w + x;
                            dst[y * w + x] = (q[-2 * d] + q[2 * d] + 4 * (q[-d] + q[d]) + 6 * q[0]) * .0625f;
                        }
                    }
                    for (; x < w; x++)
                        dst[y * w + x] = src[y * w + x];
                }
            }
            for (int i = 0; i < n; i++) {
                float detail = a[i] - next[i], protect = 1 - p[14] * clamp((a[i] - .45f) * 2, 0.f, 1.f);
                float diff;
                if(advanced){
                    // Soft threshold before sharpening, keeping high signal
                    // features and allowing independent gain at each scale.
                    float threshold=.048f*p[64+level]/(1<<level);
                    float clean=detail-clamp(detail,-threshold,threshold);
                    diff=(clean*(1+p[69+level])-detail)*protect;
                }else diff=(detail*p[12+level]-p[11]*clamp(detail,-.035f,.035f)/(level+1))*protect;
                for (int k = 0; k < 3; k++)
                    rgb[3 * i + k] += diff;
            }
            a.swap(next);
        }
    }
};
} // namespace deep
extern "C" JNIEXPORT jintArray JNICALL Java_sky_stratum_Native_develop(JNIEnv *e, jobject, jobjectArray paths,
                                                                       jfloatArray proxy, jdoubleArray controls,
                                                                       jobject alive) {
    using namespace deep;
    try {
        Callback tick(e, alive);
        auto p = numbers(e, controls, 58);
        Transfer tf(p);
        Fits src;
        Floats data;
        int W, H, bands;
        if (proxy) {
            int size = e->GetArrayLength(proxy);
            need(size >= 5 && size <= 20000004);
            data.resize(size);
            e->GetFloatArrayRegion(proxy, 0, size, data.data());
            W = data[0];
            H = data[1];
            need(W > 0 && H > 0 && int64_t(W) * H <= 5000000);
            bands = size == 4 + W * H ? 1 : 3;
            need(size == 4 + W * H * (bands == 3 ? 4 : 1));
        } else {
            src.open(path(e, paths, 0).c_str());
            W = src.w;
            H = src.h;
            bands = src.bands;
        }
        int l = clamp(int(p[15] * W), 0, W - 1), t = clamp(int(p[16] * H), 0, H - 1);
        int cw = clamp(int(round(p[17] * W)) - l, 1, W - l), ch = clamp(int(round(p[18] * H)) - t, 1, H - t);
        int rot = int(p[19]) & 3, fmt = p[52], limit = p[53];
        int step = limit > 0 ? max(1, (max(cw, ch) + limit - 1) / limit) : 1;
        int ow = rot % 2 ? ch : cw, oh = rot % 2 ? cw : ch;
        int w = (ow + step - 1) / step, h = (oh + step - 1) / step;
        int left = 0, top = 0;
        if (p[56] > 0 && p[57] > 0) {
            w = min(w, int(p[56]));
            h = min(h, int(p[57]));
            left = clamp(int(p[54] * ow) - w / 2, 0, ow - w);
            top = clamp(int(p[55] * oh) - h / 2, 0, oh - h);
        }
        need(w > 0 && h > 0);
        Encoder dest;
        jintArray out = nullptr;
        if (fmt)
            dest.start(path(e, paths, 1), w, h, fmt);
        else {
            need(int64_t(w) * h <= 5000000);
            out = e->NewIntArray(w * h + 2);
            need(out);
            jint dims[] = {w, h};
            e->SetIntArrayRegion(out, 0, 2, dims);
        }
        auto map = [&](int x, int y) {
            int u = (x + left) * step, v = (y + top) * step;
            int xx = rot == 0 ? u : rot == 1 ? v : rot == 2 ? cw - 1 - u : cw - 1 - v;
            int yy = rot == 0 ? v : rot == 1 ? ch - 1 - u : rot == 2 ? ch - 1 - v : u;
            return pair<int, int>{l + (p[20] ? cw - 1 - xx : xx), t + (p[21] ? ch - 1 - yy : yy)};
        };
        Floats rgb, plane;
        vector<jint> line(w);
        vector<uint16_t> encoded(w * 3);
        int halo = tf.halo();
        int strip = max(1, min(128, 2000000 / max(1, ow) / step));
        for (int y = 0; y < h; y += strip) {
            tick(y * 1000 / h);
            int y0 = max(0, y - halo), end = min(h, y + strip), y1 = min(h, end + halo);
            auto [x0, a] = map(0, y0);
            auto [x1, b] = map(w - 1, y1 - 1);
            int sx = min(x0, x1), sy = min(a, b), sw = abs(x1 - x0) + 1, sh = abs(b - a) + 1;
            rgb.resize(w * (y1 - y0) * 3);
            if (!proxy) {
                int nx=(sw-1)/step+1,ny=(sh-1)/step+1;
                plane.resize(nx*ny*bands);
                for(int k=0;k<bands;k++){
                    long start[]={sx+1,sy+1,k+1},last[]={sx+sw,sy+sh,k+1},stride[]={step,step,1};
                    fits_read_subset(src.p,TFLOAT,start,last,stride,nullptr,plane.data()+k*nx*ny,nullptr,&src.status);
                    need(!src.status);
                }
                sw=nx;sh=ny;
            }
            for (int j = y0; j < y1; j++)
                for (int i = 0; i < w; i++) {
                    auto [x, z] = map(i, j);
                    auto q = rgb.data() + 3 * ((j - y0) * w + i);
                    int off = z * W + x;
                    for (int k = 0; k < 3; k++)
                        q[k] = proxy ? data[4 + (bands == 1 ? off : W * H + off * 3 + k)]
                                     : plane[(bands == 1 ? 0 : k * sw * sh) + (z - sy)/step * sw + (x - sx)/step];
                    tf.color(q, (x + .5f) * 2 / W - 1, (z + .5f) * 2 / H - 1);
                }
            tf.wave(rgb, w, y1 - y0);
            for (int j = y; j < end; j++) {
                for (int i = 0; i < w; i++) {
                    auto q = rgb.data() + 3 * ((j - y0) * w + i);
                    unsigned int argb = 0xff;
                    for (int k = 0; k < 3; k++) {
                        auto v = uint16_t(clamp(q[k], 0.f, 1.f) * 65535 + .5f);
                        encoded[3 * i + k] = v;
                        argb = (argb << 8) | (v >> 8);
                    }
                    line[i] = argb;
                }
                if (fmt)
                    dest.write(encoded.data());
                else
                    e->SetIntArrayRegion(out, 2 + w * j, w, line.data());
            }
        }
        if (fmt) {
            dest.close();
            out = e->NewIntArray(0);
        }
        return out;
    } catch (...) {
        return nullptr;
    }
}
