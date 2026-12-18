// STRATUM sensor pipeline. Algorithm references: Siril 1.4.5 OSC_Preprocessing,
// normalization.c and rejection_float.c (GPL-3.0-or-later). No desktop state.
#include <array>
#include <atomic>
#include <chrono>
#include <fstream>
#include <numeric>
#include <sstream>
#include <thread>
#include <unistd.h>
namespace deep {
using namespace std;
using Floats = vector<float>;
using Doubles = vector<double>;
string key(Fits &f, const char *name, string fallback = "") {
    char value[FLEN_VALUE] = {};
    int e = 0;
    fits_read_key(f.p, TSTRING, name, value, nullptr, &e);
    return e ? fallback : value;
}
template <class T> void put(Fits &f, int type, const string &name, T v) {
    fits_update_key(f.p, type, name.c_str(), &v, nullptr, &f.status);
    need(!f.status);
}
void label(Fits &f, string name, string value) {
    fits_update_key(f.p, TSTRING, name.c_str(), (void *)value.c_str(), nullptr, &f.status);
    need(!f.status);
}
Doubles numbers(JNIEnv *e, jdoubleArray a, int size) {
    need(e->GetArrayLength(a) >= size);
    Doubles v(e->GetArrayLength(a));
    e->GetDoubleArrayRegion(a, 0, v.size(), v.data());
    for (double d : v)
        need(isfinite(d));
    return v;
}
jdoubleArray result(JNIEnv *e, const Doubles &v) {
    auto a = e->NewDoubleArray(v.size());
    if (a)
        e->SetDoubleArrayRegion(a, 0, v.size(), v.data());
    return a;
}
struct Callback {
    JNIEnv *e;
    jobject obj;
    jmethodID method;
    Callback(JNIEnv *env, jobject o) : e(env), obj(o) {
        method = e->GetMethodID(e->GetObjectClass(obj), "test", "(I)Z");
        need(method);
    }
    void operator()(int pct) { need(e->CallBooleanMethod(obj, method, pct) && !e->ExceptionCheck()); }
};
float median(float *p, int n) {
    need(n > 0);
    nth_element(p, p + n / 2, p + n);
    return n % 2 ? p[n / 2] : .5f * (p[n / 2] + *max_element(p, p + n / 2));
}
struct Sensor {
    Fits f;
    string pattern, filename;
    void acquire() {
        if (!f.p) {
            int w=f.w,h=f.h,b=f.bands;
            f.open(filename.c_str());
            need(w==f.w && h==f.h && b==f.bands);
        }
    }
    int period = 0;
    float black[36] = {}, matrix[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    int band(int x, int y) const { return pattern[(y % period) * period + x % period] - '0'; }
    void open(string name, string cfa) {
        filename = name;
        f.open(name.c_str());
        pattern = cfa;
        if (cfa.empty())
            return;
        need(f.bands == 1 && (cfa.size() == 4 || cfa.size() == 36) &&
             cfa.find_first_not_of("012") == string::npos);
        period = cfa.size() == 4 ? 2 : 6;
        if (key(f, "STRRAW") == "1") {
            for (int i = 0; i < 36; i++)
                black[i] = stof(key(f, ("BL" + to_string(i)).c_str()));
            for (int i = 0; i < 9; i++)
                matrix[i] = stof(key(f, ("CM" + to_string(i)).c_str()));
        }
    }
    void read(int x, int y, int w, int h, int k, float *p) {
        f.tile(x, y, w, h, k, p);
        if (period)
            for (int j = 0; j < h; j++)
                for (int i = 0; i < w; i++)
                    p[j * w + i] -= black[(y + j) % 6 * 6 + (x + i) % 6];
    }
};
} // namespace deep
extern "C" JNIEXPORT jobjectArray JNICALL Java_sky_stratum_Native_sensor(JNIEnv *e, jobject, jobjectArray names,
                                                                         jboolean raw) {
    using namespace deep;
    try {
        auto file = path(e, names, 0), cache = path(e, names, 1);
        Source src;
        src.open(file.c_str(), raw);
        auto &f = src.image;
        vector<string> meta = {to_string(src.w), to_string(src.h), to_string(raw ? 1 : f.bands), ""};
        int period = src.radius == 2 ? 6 : src.radius ? 2 : 0;
        for (int y = 0; y < period; y++)
            for (int x = 0; x < period; x++)
                meta[3] += char('0' + src.pattern[y][x]);
        Fits out;
        if (raw) {
            auto &d = src.raw->imgdata;
            auto &s = d.sizes;
            meta.insert(meta.end(),
                        {d.idata.model, "", "", to_string(d.other.shutter), to_string(d.other.iso_speed), "",
                         "", "1x1", to_string(s.left_margin) + "," + to_string(s.top_margin), ""});
            fits_create_diskfile(&out.p, cache.c_str(), &out.status);
            long dims[] = {src.w, src.h};
            fits_create_img(out.p, USHORT_IMG, 2, dims, &out.status);
            need(!out.status);
            label(out, "STRRAW", "1");
            for (int i = 0; i < 36; i++)
                put(out, TFLOAT, "BL" + to_string(i), src.black[i / 6][i % 6]);
            for (int i = 0; i < 9; i++)
                put(out, TFLOAT, "CM" + to_string(i), d.color.rgb_cam[i / 3][i % 3] * src.wb[i % 3]);
            for (int y = 0; y < src.h; y++) {
                auto p = d.rawdata.raw_image + (y + s.top_margin) * size_t(s.raw_pitch / 2) + s.left_margin;
                fits_write_img(out.p, TUSHORT, 1L + y * src.w, src.w, p, &out.status);
                need(!out.status);
            }
        } else {
            meta.insert(meta.end(), {key(f, "INSTRUME", key(f, "CAMERA")), key(f, "OBJECT"),
                                     key(f, "IMAGETYP", key(f, "FRAME")), key(f, "EXPTIME", key(f, "EXPOSURE")),
                                     key(f, "GAIN", key(f, "ISOSPEED")), key(f, "CCD-TEMP"), key(f, "FILTER"),
                                     key(f, "XBINNING", "1") + "x" + key(f, "YBINNING", "1"),
                                     key(f, "XORGSUBF", "0") + "," + key(f, "YORGSUBF", "0"), key(f,"OFFSET",key(f,"CCD-OFFS"))});
            if (!cache.empty()) {
                fits_create_diskfile(&out.p, cache.c_str(), &out.status);
                need(!out.status);
                if (fits_is_compressed_image(f.p, &f.status))
                    fits_img_decompress(f.p, out.p, &out.status);
                else
                    fits_copy_hdu(f.p, out.p, 0, &out.status);
                need(!out.status);
            }
        }
        need(out.close());
        auto arr = e->NewObjectArray(meta.size(), e->FindClass("java/lang/String"), nullptr);
        for (int i = 0; i < int(meta.size()); i++) {
            for (char &c : meta[i])
                if ((unsigned char)c >= 127 || c < 32)
                    c = ' ';
            auto s = e->NewStringUTF(meta[i].c_str());
            e->SetObjectArrayElement(arr, i, s);
            e->DeleteLocalRef(s);
        }
        return arr;
    } catch (...) {
        return nullptr;
    }
}
// Native resolution star profiles, using the border median and centroid moments.
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_sky_stratum_Native_profiles(JNIEnv *e, jobject, jobjectArray names, jdoubleArray points) {
    using namespace deep;
    try {
        Sensor s;
        s.open(path(e, names, 0), path(e, names, 1));
        auto xy = numbers(e, points, 0);
        Doubles resultData;
        for (int i = 0; i + 1 < int(xy.size()); i += 2) {
            int l = lround(xy[i]) - 8, t = lround(xy[i + 1]) - 8;
            if (l < 0 || t < 0 || l + 17 > s.f.w || t + 17 > s.f.h)
                continue;
            float p[289], border[64];
            int count = 0;
            s.read(l, t, 17, 17, s.f.bands == 3 ? 1 : 0, p);

            // Estimate each CFA channel's pedestal separately. Apodization
            // suppresses gradients and neighboring stars in the centroid.
            float floor[3] = {};
            for (int c = 0; c < (s.period ? 3 : 1); c++) {
                count = 0;
                for (int j = 0; j < 289; j++)
                    if ((j < 17 || j >= 272 || j % 17 == 0 || j % 17 == 16) &&
                        (!s.period || s.band(l + j % 17, t + j / 17) == c))
                        border[count++] = p[j];
                if (count)
                    floor[c] = median(border, count);
            }
            double x = 0, y = 0, a = 0, b = 0, sum = 0;
            for (int pass = 0; pass < 5; pass++) {
                double dx = 0, dy = 0, xx = 0, yy = 0, xy0 = 0;
                sum = 0;
                for (int j = 0; j < 289; j++) {
                    double u = j % 17 - 8 - x, v = j / 17 - 8 - y, d = u * u + v * v;
                    if (d > 49)
                        continue;
                    int c = s.period ? s.band(l + j % 17, t + j / 17) : 0;
                    double z = max(0.f, p[j] - floor[c]) * exp(-d / 12.5);
                    sum += z;
                    dx += u * z;
                    dy += v * z;
                    xx += u * u * z;
                    yy += v * v * z;
                    xy0 += u * v * z;
                }
                if (!(sum > 0))
                    break;
                dx /= sum;
                dy /= sum;
                x += dx;
                y += dy;
                xx = xx / sum - dx * dx;
                yy = yy / sum - dy * dy;
                xy0 = xy0 / sum - dx * dy;
                a = (xx + yy) / 2;
                b = hypot((xx - yy) / 2, xy0);
            }
            if (!(sum > 0) || hypot(x, y) >= 5)
                continue;
            // Undo the variance of the Gaussian window for the FWHM estimate.
            double variance = a / max(.25, 1 - a / 6.25);
            if (a > b && hypot(x, y) < 5)
                resultData.insert(resultData.end(), {l + 8 + x, t + 8 + y, 2.35482 * sqrt(variance),
                                                     sqrt((a - b) / (a + b)), sum});
        }
        return result(e, resultData);
    } catch (...) {
        return nullptr;
    }
}
namespace deep {
// Multiplicative flat normalization is per calibrated input, per sensor color.
struct Calibration {
    Fits dark, bias, flat;
    double threshold[3] = {INFINITY, INFINITY, INFINITY};
    void open(JNIEnv *e, jobjectArray files, Sensor &s) {
        Fits *m[] = {&dark, &bias, &flat};
        for (int i = 0; i < 3; i++) {
            auto name = path(e, files, i + 1);
            if (name.empty())
                continue;
            m[i]->open(name.c_str());
            need(s.f.w == m[i]->w && s.f.h == m[i]->h && s.f.bands == m[i]->bands);
        }
        if (dark.p) for(int plane=0; plane<dark.bands; ++plane) {
            Floats a;
            int dx = max(1, s.f.w / 128), dy = max(1, s.f.h / 128);
            Floats row(s.f.w);
            for (int y = 0; y < s.f.h; y += dy) {
                dark.tile(0, y, s.f.w, 1, plane, row.data());
                for (int x = 0; x < s.f.w; x += dx)
                    if (isfinite(row[x]))
                        a.push_back(row[x]);
            }
            auto center = median(a.data(), a.size());
            for (auto &v : a)
                v = abs(v - center);
            threshold[plane] = center + max(1e-6f, 12 * median(a.data(), a.size()));
        }
    }
    void tile(Sensor &s, int l, int t, int w, int h, int k, Floats &p) {
        int n = w * h;
        p.resize(n);
        s.read(l, t, w, h, k, p.data());
        if (!dark.p && !bias.p && !flat.p && all_of(p.begin(), p.end(), [](float x) { return isfinite(x); }))
            return;
        Floats a(n), b;
        if (dark.p || bias.p) {
            (dark.p ? dark : bias).tile(l, t, w, h, k, a.data());
            for (int i = 0; i < n; i++)
                p[i] = a[i] > threshold[k] ? NAN : p[i] - a[i];
        }
        if (flat.p) {
            b.resize(n);
            flat.tile(l, t, w, h, k, b.data());
            for (int i = 0; i < n; i++)
                p[i] = b[i] > .1f && b[i] < 8 ? p[i] / b[i] : NAN;
        }
        int r = s.period == 6 ? 3 : s.period ? 2 : 1;
        for (int i = 0; i < n; i++)
            if (!isfinite(p[i])) {
                int x = i % w, y = i / w;
                float near[49];
                int z = 0;
                for (int u = max(0, x - r); u <= min(w - 1, x + r); u++)
                    for (int v = max(0, y - r); v <= min(h - 1, y + r); v++)
                        if (isfinite(p[v * w + u]) &&
                            (!s.period || s.band(l + x, t + y) == s.band(l + u, t + v)))
                            near[z++] = p[v * w + u];
                if (z)
                    p[i] = median(near, z);
            }
    }
};
float sd(float *p, int n) {
    double m = 0, v = 0;
    for (int j = 0; j < n; j++)
        m += p[j];
    m /= n;
    for (int j = 0; j < n; j++) {
        double d = p[j] - m;
        v += d * d;
    }
    return sqrt(v / (n - 1));
}
// Generalized ESD, two-sided alpha=.05. Precompute critical values once per stack.
// Student t survival via the regularized incomplete beta continued fraction.
double esdCritical(int n) {
    double a=(n-2)*.5, b=.5;
    auto beta=[&](double x) {
        double c=1., d=1./(1.-(a+b)*x/(a+1.)), f=d;
        auto advance=[&](double v) {
            d=1./(1.+v*d); c=1.+v/c;
            f*=d*c;
        };
        for(int i=1;i<=200;i++) {
            double m=a+2*i;
            advance(i*(b-i)*x/((m-1)*m));
            advance(-(a+i)*(a+b+i)*x/(m*(m+1)));
            if (abs(d*c-1.)<1.e-12) break;
        }
        return exp(lgamma(a+b)-lgamma(a)-lgamma(b)+a*log(x)+b*log1p(-x))*f/a;
    };
    double l=0,r=1;
    for(int i=0;i<44;i++){
        double x=(l+r)/2;
        if(beta(x)<.05/n) l=x; else r=x;
    }
    return (n-1)*sqrt((1.-l)/n);
}
float reject(float *p, float *work, int &n, int mode, double low, double high, const double *critical) {
    if (!n)
        return 0;
    if (mode == 3)
        return median(p, n);
    if (mode==6 && n>=5) {
        // Remove one extreme at a time, then retain the largest significant rejection count.
        sort(p,p+n);
        double origin=p[n/2],sum=0,sum2=0;
        for(int i=0;i<n;++i){double x=p[i]-origin;sum+=x;sum2+=x*x;}
        int lo=0,hi=n,keepL=0,keepH=n;
        const int limit=min(n-4,max(1,n/5));
        for(int k=0;k<limit;++k) {
            int m=hi-lo;
            double avg=sum/m,sigma=sqrt(max(0.,(sum2-avg*sum)/(m-1)));
            if(sigma<=1e-12)break;
            double x=(avg-(p[lo]-origin)>(p[hi-1]-origin)-avg ? p[lo++] : p[--hi])-origin;
            if(abs(x-avg)>critical[m]*sigma){keepL=lo;keepH=hi;}
            sum-=x;sum2-=x*x;
        }
        n=keepH-keepL;
        memmove(p,p+keepL,n*sizeof(float));
        return accumulate(p,p+n,0.)/n;
    }
    if (mode == 7) {
        // Ordered least squares with mean absolute residual clipping.
        sort(p,p+n);
        while(n>4){
            double mid=(n-1)*0.5,mean=accumulate(p,p+n,0.0)/n;
            double slope=0;
            for(int i=0;i<n;i++)slope+=(i-mid)*(p[i]-mean);
            slope*=12.0/(double(n)*(n*n-1));
            double sigma=0;
            for(int i=0;i<n;i++)sigma+=abs(p[i]-mean-slope*(i-mid));
            sigma/=n;
            if(sigma<=1e-12)break;
            int kept=0;
            for(int i=0;i<n;i++){
                double residual=p[i]-mean-slope*(i-mid);
                if(n-i+kept<=4 || (residual>=-low*sigma && residual<=high*sigma))
                    p[kept++]=p[i];
            }
            if(kept==n)break;
            n=kept;
        }
        return accumulate(p,p+n,0.)/n;
    }
    if (mode == 4) {
        // Robust Linear Fit Clipping (median-slope fit against rank index, Siril-style)
        for (int pass = 0; n >= 5 && pass < 10; pass++) {
            sort(p, p + n);
            int half = n / 2;
            for (int i = 0; i < half; i++)
                work[i] = (p[i + half] - p[i]) / float(half);
            double slope = median(work, half);
            for (int i = 0; i < n; i++)
                work[i] = float(p[i] - slope * i);
            double intercept = median(work, n);
            for (int i = 0; i < n; i++)
                work[i] = fabsf(float(p[i] - (intercept + slope * i)));
            double sig = 1.4826 * median(work, n);
            if (sig <= 1e-12) {
                double meanAbs = accumulate(work, work + n, 0.0) / n;
                if (meanAbs <= 1e-12)
                    break;
                sig = 1e-6;
            }
            int kept = 0;
            for (int i = 0; i < n; i++) {
                double dev = p[i] - (intercept + slope * i);
                if (-dev <= low * sig && dev <= high * sig)
                    work[kept++] = p[i];
            }
            if (kept < 4 || kept == n)
                break;
            copy(work, work + kept, p);
            n = kept;
        }
        return accumulate(p, p + n, 0.) / n;
    }
    if (mode)
        for (int pass = 0; n >= 5 && pass < 10; pass++) {
            float mid = median(p, n), sig = sd(p, n);
            if(mode==5) {
                for(int j=0;j<n;++j)work[j]=abs(p[j]-mid);
                sig=1.4826f*median(work,n);
            }
            if (mode == 2 && sig > 0) {
                copy(p, p + n, work);
                for (int it = 0; it < 24; it++) {
                    float lim = 1.5f * sig;
                    for (int i = 0; i < n; i++)
                        work[i] = clamp(work[i], mid - lim, mid + lim);
                    float prev = sig;
                    sig = 1.134f * sd(work, n);
                    if (abs(sig - prev) <= .0005f * prev)
                        break;
                }
            }
            int kept = 0;
            for (int i = 0; i < n; i++)
                if (p[i] >= mid - low * sig && p[i] <= mid + high * sig)
                    work[kept++] = p[i];
            if (kept < 4 || kept == n)
                break;
            copy(work, work + kept, p);
            n = kept;
        }
    return accumulate(p, p + n, 0.) / n;
}
#include "xtrans.inc"
struct Input {
    Fuji fuji;
    Sensor s;
    double a, b, tx, ty, scale, offset;
    bool useH = false;
    double h[8] = {1, 0, 0, 0, 1, 0, 0, 0};
    int narrow = 0;
    bool perChannel = false;
    double cScale[3] = {1, 1, 1}, cOffset[3] = {0, 0, 0};
    float levels[3] = {1, 1, 1};
    void mapPt(double rx, double ry, double &px, double &py) const {
        if (!useH) {
            px = a * rx - b * ry + tx;
            py = b * rx + a * ry + ty;
        } else {
            double d = h[6] * rx + h[7] * ry + 1.0;
            px = (h[0] * rx + h[1] * ry + h[2]) / d;
            py = (h[3] * rx + h[4] * ry + h[5]) / d;
        }
    }
    void normalizeFlat(Calibration &cal) {
        Floats v[3], p;
        for (int k = 0; k < s.f.bands; k++)
            for (int y = 0; y < s.f.h; y += max(1, s.f.h / 32)) {
                int rows = min(6, s.f.h - y);
                cal.tile(s, 0, y, s.f.w, rows, k, p);
                for (int j = 0; j < rows; j++)
                    for (int x = 0; x < s.f.w; x += max(1, s.f.w / 128) | 1)
                        v[s.period ? s.band(x, y + j) : k].push_back(p[j * s.f.w + x]);
            }
        for (int k = 0; k < (s.period ? 3 : s.f.bands); k++) {
            levels[k] = median(v[k].data(), v[k].size());
            need(levels[k] > 0);
        }
    }
    void sample(Calibration &cal, int x, int y, int w, int h, int bands, float *out, bool light, int step) {
        int n = w * h;
        if (!s.period && !useH && a == 1 && b == 0 && tx == 0 && ty == 0 && step == 1 && !cal.dark.p && !cal.bias.p &&
            !cal.flat.p) {
            for (int k = 0; k < bands; k++) {
                float *plane = out + n * k;
                s.read(x, y, w, h, k, plane);
                double sc = perChannel ? cScale[k] : scale;
                double off = perChannel ? cOffset[k] : offset;
                float gain = sc / levels[k];
                if (gain != 1 || off != 0)
                    for (int i = 0; i < n; i++)
                        plane[i] = plane[i] * gain + off;
            }
            return;
        }
        fill(out, out + bands * n, NAN);
        int radius = s.period == 6 ? 2 : s.period ? 1 : 0;
        int halo = fuji.edge?9:radius + 3;
        double minX = 1e18, minY = 1e18, maxX = -1e18, maxY = -1e18;
        for (int cy = 0; cy <= 1; cy++)
            for (int cx = 0; cx <= 1; cx++) {
                double px, py;
                mapPt(x + cx * (w - 1) * step, y + cy * (h - 1) * step, px, py);
                minX = min(minX, px); minY = min(minY, py);
                maxX = max(maxX, px); maxY = max(maxY, py);
            }
        int l = max(0, int(floor(minX)) - halo),
            t = max(0, int(floor(minY)) - halo),
            r = min(s.f.w, int(floor(maxX)) + halo + 2),
            end = min(s.f.h, int(floor(maxY)) + halo + 2);
        if (l >= r || t >= end)
            return;
        int sw = r - l, sh = end - t, sn = sw * sh;
        Floats p, data(sn * bands);
        for (int k = 0; k < s.f.bands; k++) {
            cal.tile(s, l, t, sw, sh, k, p);
            fuji.correct(p,l,t,sw,sh);
            if(narrow){
                // Calibrated Bayer samples, before interpolation onto the reference and rejection.
                // Ha uses red sites. OIII uses the two green and one blue sites per cell.
                for(int j=0;j<sh;j++)for(int i=0;i<sw;i++){
                    double sum=0, weight=0;
                    for(int dy=max(-1,-j);dy<=min(1,sh-1-j);dy++)
                    for(int dx=max(-1,-i);dx<=min(1,sw-1-i);dx++){
                        int ch=s.band(l+i+dx,t+j+dy);
                        if((ch==0)!=(narrow==1))continue;
                        float sample=p[(j+dy)*sw+i+dx];
                        if(!isfinite(sample))continue;
                        double wt=(dx?1:2)*(dy?1:2);
                        sum+=sample*wt;weight+=wt;
                    }
                    data[j*sw+i]=weight?sum/weight:NAN;
                }
            }else if(fuji.edge&&light){
                fuji.interpolate(s,p,l,t,sw,sh,data);
            }else if (!s.period || !light) {
                for (int i = 0; i < sn; i++)
                    data[k * sn + i] = p[i] / levels[s.period ? s.band(l + i % sw, t + i / sw) : k];
            } else if (s.period == 2) {
                // Edge-directed color-difference Bayer demosaicing (Hamilton-Adams style)
                Floats gbuf(sn);
                auto at = [&](int x, int y) { return p[clamp(y, 0, sh - 1) * sw + clamp(x, 0, sw - 1)]; };
                for (int j = 0; j < sh; j++)
                    for (int i = 0; i < sw; i++) {
                        int index = j * sw + i, own = s.band(l + i, t + j);
                        if (own == 1) {
                            gbuf[index] = p[index];
                        } else {
                            float c = p[index];
                            float gl = at(i - 1, j), gr = at(i + 1, j), gu = at(i, j - 1), gd = at(i, j + 1);
                            float cll = at(i - 2, j), crr = at(i + 2, j), cuu = at(i, j - 2), cdd = at(i, j + 2);
                            float dh = fabsf(gl - gr) + fabsf(2.f * c - cll - crr);
                            float dv = fabsf(gu - gd) + fabsf(2.f * c - cuu - cdd);
                            float gh = .5f * (gl + gr) + .25f * (2.f * c - cll - crr);
                            float gv = .5f * (gu + gd) + .25f * (2.f * c - cuu - cdd);
                            float wh = 1.f / (1e-5f + dh * dh), wv = 1.f / (1e-5f + dv * dv);
                            float g = (wh * gh + wv * gv) / (wh + wv);
                            float lo = min(min(gl, gr), min(gu, gd)), hi = max(max(gl, gr), max(gu, gd));
                            gbuf[index] = clamp(g, lo, hi);
                        }
                    }
                for (int j = 0; j < sh; j++)
                    for (int i = 0; i < sw; i++) {
                        int index = j * sw + i, own = s.band(l + i, t + j);
                        float g0 = gbuf[index], sum[3] = {0, g0, 0}, weights[3] = {};
                        for (int dy = max(-1, -j); dy <= min(1, sh - 1 - j); dy++)
                            for (int dx = max(-1, -i); dx <= min(1, sw - 1 - i); dx++) {
                                int c = s.band(l + i + dx, t + j + dy);
                                if (c == 1 || c == own) continue;
                                int nb = index + dy * sw + dx;
                                float w = (dx == 0 || dy == 0) ? 1.f : .5f;
                                sum[c] += (p[nb] - gbuf[nb]) * w;
                                weights[c] += w;
                            }
                        for (int c = 0; c < 3; c++) {
                            if (c == 1) sum[c] = g0;
                            else if (c == own) sum[c] = p[index];
                            else sum[c] = g0 + sum[c] / max(.01f, weights[c]);
                        }
                        for (int c = 0; c < 3; c++) {
                            auto m = s.matrix + 3 * c;
                            data[c * sn + index] = sum[0] * m[0] + sum[1] * m[1] + sum[2] * m[2];
                        }
                    }
            } else {
                for (int j = 0; j < sh; j++)
                    for (int i = 0; i < sw; i++) {
                        int index = j * sw + i, own = s.band(l + i, t + j);
                        float sum[3] = {}, weights[3] = {};
                        for (int dy = max(-radius, -j); dy <= min(radius, sh - 1 - j); dy++)
                            for (int dx = max(-radius, -i); dx <= min(radius, sw - 1 - i); dx++) {
                                int c = s.band(l + i + dx, t + j + dy);
                                float weight = 1.f / max(1, dx * dx + dy * dy);
                                sum[c] += p[index + dy * sw + dx] * weight;
                                weights[c] += weight;
                            }
                        for (int c = 0; c < 3; c++)
                            sum[c] = c == own ? p[index] : sum[c] / max(.01f, weights[c]);
                        for (int c = 0; c < 3; c++) {
                            auto m = s.matrix + 3 * c;
                            data[c * sn + index] = sum[0] * m[0] + sum[1] * m[1] + sum[2] * m[2];
                        }
                    }
            }
        }
        auto cubicW = [](float t, float w[4]) {
            float t2 = t * t, t3 = t2 * t;
            w[0] = -.5f * t + t2 - .5f * t3;
            w[1] = 1.f - 2.5f * t2 + 1.5f * t3;
            w[2] = .5f * t + 2.f * t2 - 1.5f * t3;
            w[3] = -.5f * t2 + .5f * t3;
        };
        for (int j = 0; j < h; j++)
            for (int i = 0; i < w; i++) {
                double px, py;
                mapPt(x + i * step, y + j * step, px, py);
                px -= l; py -= t;
                if (px < 0 || py < 0 || px > sw - 1 || py > sh - 1)
                    continue;
                int ix = px, iy = py, idx = iy * sw + ix, dx = ix + 1 < sw, dy = iy + 1 < sh ? sw : 0;
                float fx = px - ix, fy = py - iy;
                bool interior = ix >= 1 && iy >= 1 && ix + 2 < sw && iy + 2 < sh && (fx > 1e-4f || fy > 1e-4f);
                float wx[4], wy[4];
                if (interior) { cubicW(fx, wx); cubicW(fy, wy); }
                for (int k = 0; k < bands; k++) {
                    auto plane = data.data() + k * sn;
                    auto q = plane + idx;
                    float value;
                    if (interior) {
                        float acc = 0.f;
                        for (int ry = -1; ry <= 2; ry++) {
                            const float *row = plane + (iy + ry) * sw + (ix - 1);
                            acc += wy[ry + 1] * (wx[0] * row[0] + wx[1] * row[1] + wx[2] * row[2] + wx[3] * row[3]);
                        }
                        float lo = min(min(q[0], q[dx]), min(q[dy], q[dy + dx]));
                        float hi = max(max(q[0], q[dx]), max(q[dy], q[dy + dx]));
                        value = clamp(acc, lo, hi);
                    } else {
                        value = (1 - fy) * ((1 - fx) * q[0] + fx * q[dx]) + fy * ((1 - fx) * q[dy] + fx * q[dy + dx]);
                    }
                    double sc = perChannel ? cScale[k] : scale;
                    double off = perChannel ? cOffset[k] : offset;
                    out[k * n + j * w + i] = value * sc + off;
                }
            }
    }
};
#include "drop.inc"
} // namespace deep
// files: staging result, dark, bias, flat, CFA, then one path per registered frame.
// options: kind, rejection, low, high, live seconds, cpu limit, resume tile, then 6 values/input.
extern "C" JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_reduce(JNIEnv *e, jobject, jobjectArray files,
                                                                         jdoubleArray options, jobject alive) {
    using namespace deep;
    try {
        Callback tick(e, alive);
        int count = e->GetArrayLength(files) - 5;
        need(count > 0 && count <= 9999);
        // Bound open descriptors and CFITSIO buffers independently of the number of lights.
        auto release = [](Input &in, int i) { if (i>=48) need(in.s.f.close()); };
        auto params = numbers(e, options, 7 + 6 * count);
        int kind = params[0], mode = params[1], cpus = clamp(int(params[5]), 1, 4);
        bool light = kind == 0;
        auto cfa = path(e, files, 4), name = path(e, files, 0);
        int narrow=cfa.rfind("H:",0)==0?1:cfa.rfind("O:",0)==0?2:0;
        if(narrow){
            cfa.erase(0,2);
            need(light && cfa.size()==4 && std::count(cfa.begin(),cfa.end(),'0')==1 &&
                 std::count(cfa.begin(),cfa.end(),'1')==2 && std::count(cfa.begin(),cfa.end(),'2')==1);
        }
        unique_ptr<Input[]> in(new Input[count]);
        Calibration cal;
        for (int i = 0; i < count; i++) {
            tick(0);
            auto &f = in[i];
            f.narrow=narrow;
            f.s.open(path(e, files, 5 + i), cfa);
            if (i == 0)
                cal.open(e, files, f.s);
            auto &img = f.s.f;
            need(img.w == in[0].s.f.w && img.h == in[0].s.f.h && img.bands == in[0].s.f.bands);
            auto p = params.data() + 7 + 6 * i;
            f.a = p[0];
            f.b = p[1];
            f.tx = p[2];
            f.ty = p[3];
            f.scale = p[4];
            f.offset = p[5];
            need(abs(hypot(f.a, f.b) - 1) < .06 && abs(f.tx) < 200000 && abs(f.ty) < 200000);
            if (kind == 3)
                f.normalizeFlat(cal);
            release(f,i);
        }
        auto &img = in[0].s.f;
        int w = img.w, h = img.h, bands = light && !narrow && !cfa.empty() ? 3 : img.bands;
        const int extra=7+6*count;
        // After the original Drizzle triplet, v24 supplies two Fuji switches and
        // per-frame reliability; v29 may optionally append 8-DOF homographies (8*count).
        bool hasHomog = light && int(params.size()) == extra + 5 + count + 8 * count;
        bool extended = light && (int(params.size()) == extra + 5 + count || hasHomog);
        bool driz = light && (int(params.size()) == extra + 3 || extended) && params[extra] > 0;
        need(!narrow || !driz);
        Doubles reliability(count, 1);
        bool weighted = false;
        int fixes = 0;
        if (extended)
            for (int i = 0; i < count; i++) {
                reliability[i] = params[extra + 5 + i];
                need(reliability[i] > 0 && reliability[i] <= 100);
                weighted |= reliability[i] != 1;
                if (in[i].s.period == 6) {
                    tick(0);
                    in[i].fuji.edge = params[extra + 3] != 0;
                    if (params[extra + 4] != 0)
                        { in[i].s.acquire(); in[i].fuji.measure(in[i].s, cal); release(in[i],i); }
                    fixes += in[i].fuji.corrected;
                }
                if (hasHomog) {
                    auto hp = params.data() + extra + 5 + count + 8 * i;
                    if (isfinite(hp[0]) && isfinite(hp[4]) && hp[0] * hp[0] + hp[1] * hp[1] > 0.5) {
                        copy_n(hp, 8, in[i].h);
                        in[i].useH = true;
                    }
                }
            }
        // Per-channel RGB additive-with-scaling normalization for color light stacks
        if (light && bands == 3 && count >= 2 && !driz) {
            int pw = min(64, img.w), ph = min(64, img.h), px0 = (img.w - pw) / 2, py0 = (img.h - ph) / 2, pn = pw * ph;
            Floats patch(pn * 3), tmp(pn);
            double refMed[3] = {}, refMad[3] = {};
            bool refOk = true;
            for (int i = 0; i < count; i++) {
                double origS = in[i].scale, origO = in[i].offset;
                in[i].scale = 1; in[i].offset = 0;
                in[i].s.acquire();
                in[i].sample(cal, px0, py0, pw, ph, 3, patch.data(), true, 1);
                release(in[i],i);
                in[i].scale = origS; in[i].offset = origO;
                double med[3] = {}, mad[3] = {};
                bool ok = true;
                for (int c = 0; c < 3; c++) {
                    int m = 0;
                    for (int k = 0; k < pn; k++) {
                        float v = patch[c * pn + k];
                        if (isfinite(v)) tmp[m++] = v;
                    }
                    if (m < pn / 2) { ok = false; break; }
                    med[c] = median(tmp.data(), m);
                    for (int k = 0; k < m; k++) tmp[k] = fabsf(tmp[k] - float(med[c]));
                    mad[c] = median(tmp.data(), m);
                    if (mad[c] <= 1e-4) { ok = false; break; }
                }
                if (i == 0) {
                    refOk = ok;
                    if (ok) { copy_n(med, 3, refMed); copy_n(mad, 3, refMad); }
                    else break;
                } else if (refOk && ok) {
                    in[i].perChannel = true;
                    for (int c = 0; c < 3; c++) {
                        in[i].cScale[c] = clamp(refMad[c] / mad[c], 0.25, 4.0);
                        in[i].cOffset[c] = refMed[c] - in[i].cScale[c] * med[c];
                    }
                }
            }
        }
        double zoom=driz?params[extra]:1, fraction=driz?params[extra+1]:1;
        bool mosaic=driz&&!cfa.empty()&&params[extra+2]!=0;
        need(zoom>=1&&zoom<=2&&fraction>=.2&&fraction<=1);
        w=int(ceil(w*zoom));h=int(ceil(h*zoom));
        need(w<=65536&&h<=65536&&int64_t(w)*h<=256000000);
        int tw = min(w,512), th = min(h,256);
        while (int64_t(tw) * th * bands * count * (driz?8:4) > 144 * 1024 * 1024)
            if (th>1) th /= 2; else { need(tw>1); tw/=2; }
        int tiles = ((w + tw - 1) / tw) * ((h + th - 1) / th), start = params[6];
        Fits output;
        Doubles stats(8, 0);
        const bool benchmark = name.empty();
        auto begin = chrono::steady_clock::now();
        if (benchmark)
            start = 0;
        else if (start > 0) {
            fits_open_diskfile(&output.p, name.c_str(), READWRITE, &output.status);
            need(!output.status);
            output.w = w;
            output.h = h;
            output.bands = bands;
            need(key(output, "TILES") == to_string(start));
            for (int i = 0; i < 4; i++)
                stats[i] = stod(key(output, ("SUM" + to_string(i)).c_str()));
        } else {
            output.create(name.c_str(), w, h, bands, count);
            put(output, TDOUBLE, "EXPTIME", params[4]);
            if(light)for(auto tag:{"OBJECT","FILTER","INSTRUME"}){
                string value=key(img,tag);
                if(!value.empty())label(output,tag,value);
            }
            if(narrow)label(output,"FILTER",narrow==1?"Ha":"OIII");
            label(output, "IMAGETYP", vector<string>{"LIGHT", "DARK", "BIAS", "FLAT", "DARKFLAT"}.at(kind));
            label(output, "REJECT", vector<string>{"MEAN", "SIGMA", "WINSOR", "MEDIAN", "LINEAR_FIT", "MAD", "GESDT", "LINEAR_LS"}.at(mode));
            if(extended){
                put(output,TINT,"XAFN",fixes);
                put(output,TINT,"XEDGE",int(in[0].fuji.edge&& !mosaic));
                if(weighted){
                    put(output,TDOUBLE,"WGTSUM",accumulate(reliability.begin(),reliability.end(),0.));
                    for(int i=0;i<count;i++)put(output,TDOUBLE,"WGT"+to_string(i+1),reliability[i]);
                }
            }
            if(driz){
                put(output,TDOUBLE,"DRIZSCAL",zoom);
                put(output,TDOUBLE,"PIXFRAC",fraction);
                label(output,"DRIZMODE",mosaic?"CFA":"SQUARE");
                fits_write_history(output.p,"STRATUM square drop area weighting; zero marks missing coverage",&output.status);
            }
            put(output, TDOUBLE, "SIGLOW", params[2]);
            put(output, TDOUBLE, "SIGHIGH", params[3]);
        }
        Floats packed(tw * th * bands * count), block(tw * th * bands);
        Floats weights(driz?packed.size():0);
        // Per-pixel multiplicity in a small diagnostic image, accumulated
        // outside the worker pool. No second full-sized sensor plane.
        const int stride = max(1, (max(w, h) + 767) / 768), mw = (w + stride - 1) / stride,
                  mh = (h + stride - 1) / stride;
        vector<unsigned short> removed(light && mode ? tw * th * bands : 0);
        vector<unsigned> map(mw * mh);
        string mapPath = name + ".reject";
        bool trace =
            !removed.empty() && !benchmark && name.size() > 5 && name.substr(name.size() - 5) == ".part";
        if (trace && start) {
            ifstream prev(mapPath, ios::binary);
            int saved = 0;
            prev.read((char *)&saved, sizeof(saved));
            prev.read((char *)map.data(), map.size() * sizeof(unsigned));
            trace = bool(prev) && saved == start;
        }
        Doubles critical;
        if(mode==6){
            critical.resize(count+1);
            for(int n=5;n<=count;++n)critical[n]=esdCritical(n);
        }
        Floats scratch(size_t(cpus)*count*2);
        int tile = 0;
        for (int y = 0; y < h; y += th)
            for (int x = 0; x < w; x += tw) {
                if (tile++ < start)
                    continue;
                if (benchmark) {
                    x = (w / 2 / tw) * tw;
                    y = (h / 2 / th) * th;
                }
                int width = min(tw, w - x), height = min(th, h - y), n = width * height, len = n * bands;
                for (int i = 0; i < count; i++) {
                    if (!(i % 4))
                        tick(int(1000. * (tile - 1 + i * .8 / count) / tiles));
                    in[i].s.acquire();
                    if(driz)drizzle(in[i],cal,x,y,width,height,bands,packed.data()+i*len,weights.data()+i*len,zoom,fraction,mosaic);
                    else in[i].sample(cal, x, y, width, height, bands, packed.data() + i * len, light, 1);
                    release(in[i],i);
                }
                vector<thread> workers;
                array<array<long long, 4>, 4> sums{};
                auto work = [&](int id) {
                    float *p=scratch.data()+2*count*id, *tmp=p+count;
                    for (int idx = id * len / cpus; idx < (id + 1) * len / cpus; idx++) {
                        int valid = 0;
                        for (int i = 0; i < count; i++) {
                            float v = packed[i * len + idx];
                            if (isfinite(v))
                                p[valid++] = v;
                        }
                        int initial = valid;
                        block[idx] = reject(p, tmp, valid, mode, params[2], params[3], critical.data());
                        if((driz||weighted)&&valid&&mode!=3){
                            auto bounds=minmax_element(p,p+valid);
                            double total=0,sum=0;
                            for(int j=idx,frame=0;j<count*len;j+=len,frame++){
                                float value=packed[j];
                                if(value>=*bounds.first&&value<=*bounds.second){
                                    double weight=reliability[frame]*(driz?weights[j]:1.);
                                    total+=weight;sum+=double(value)*weight;
                                }
                            }
                            if(total>0)block[idx]=sum/total;
                        }
                        if (trace)
                            removed[idx] = initial - valid;
                        auto &s = sums[id];
                        s[0] += initial - valid;
                        s[1] += initial;
                        s[2] += initial > 0;
                        s[3] += initial == count;
                    }
                };
                try {
                    for (int j = 1; j < cpus; j++)
                        workers.emplace_back(work, j);
                } catch (...) {
                    for (auto &t : workers)
                        t.join();
                    throw;
                }
                work(0);
                for (auto &t : workers)
                    t.join();
                for (auto &s : sums)
                    for (int j = 0; j < 4; j++)
                        stats[j] += s[j];
                if (benchmark) {
                    stats[4] =
                        chrono::duration<double>(chrono::steady_clock::now() - begin).count() * w * h / n;
                    return result(e, stats);
                }
                if(mosaic)for(int i=0;i<n;i++){
                    float rgb[]={block[i],block[n+i],block[2*n+i]};
                    for(int k=0;k<3;k++){
                        auto m=in[0].s.matrix+3*k;
                        block[k*n+i]=m[0]*rgb[0]+m[1]*rgb[1]+m[2]*rgb[2];
                    }
                }
                for (int k = 0; k < bands; k++)
                    output.tile(x, y, width, height, k, block.data() + k * n, true);
                for (int j = 0; j < 4; j++)
                    put(output, TDOUBLE, "SUM" + to_string(j), stats[j]);
                put(output, TINT, "TILES", tile);
                fits_flush_file(output.p, &output.status);
                need(!output.status);
                if (trace) {
                    for (int i = 0; i < len; i++)
                        if (removed[i]) {
                            int j = i % n;
                            map[((y + j / width) / stride) * mw + (x + j % width) / stride] += removed[i];
                        }
                    // A crash before the map is written only loses the diagnostic.
                    if (tile % 16 == 0 || tile == tiles) {
                        ofstream dest(mapPath, ios::binary);
                        dest.write((char *)&tile, sizeof(tile));
                        dest.write((char *)map.data(), map.size() * sizeof(unsigned));
                        trace = bool(dest);
                    }
                }
                tick(-tile);
            }
        need(output.close());
        stats[6]=fixes;
        if (trace) {
            stats[4] = mw;
            stats[5] = mh;
            stats.insert(stats.end(), map.begin(), map.end());
        }
        stats[2] /= double(w) * h * bands;
        stats[3] /= double(w) * h * bands;
        return result(e, stats);
    } catch (...) {
        return nullptr;
    }
}
// Small linear sensor preview, preserving X-Trans phase and camera matrix.
extern "C" JNIEXPORT jfloatArray JNICALL Java_sky_stratum_Native_sensorPreview(JNIEnv *e, jobject,
                                                                               jobjectArray files, jint limit) {
    using namespace deep;
    try {
        Sensor s;
        s.open(path(e, files, 0), path(e, files, 1));
        int w = s.f.w, h = s.f.h;
        need(limit >= 128 && limit <= 2048);
        int step = max(1, (max(w, h) + limit - 1) / limit);
        if (s.period)
            step = max(step, s.period == 6 ? 4 : 2);
        int W = w / step, H = h / step, n = W * H;
        need(n > 0);
        bool color = s.period || s.f.bands == 3;
        Floats a(4 + n * (color ? 4 : 1)), p(w * step);
        a[0] = W;
        a[1] = H;
        a[2] = step;
        for (int y = 0; y < H; y++) {
            for (int k = 0; k < s.f.bands; k++) {
                s.read(0, y * step, w, step, k, p.data());
                for (int x = 0; x < W; x++) {
                    float val[3] = {};
                    int count[3] = {};
                    for (int j = 0; j < step; j++)
                        for (int i = 0; i < step; i++) {
                            int xx = x * step + i, b = s.period ? s.band(xx, y * step + j) : k;
                            float v = p[j * w + xx];
                            if (isfinite(v)) {
                                val[b] += v;
                                count[b]++;
                            }
                        }
                    for (int c = 0; c < 3; c++)
                        val[c] /= max(1, count[c]);
                    int idx = 4 + y * W + x;
                    if (!color)
                        a[idx] = val[0];
                    else if (s.period)
                        for (int c = 0; c < 3; c++) {
                            auto m = s.matrix + 3 * c;
                            a[4 + n + (idx - 4) * 3 + c] = val[0] * m[0] + val[1] * m[1] + val[2] * m[2];
                        }
                    else
                        a[4 + n + (idx - 4) * 3 + k] = val[k];
                }
            }
        }
        if (color)
            for (int i = 0; i < n; i++) {
                auto q = a.data() + 4 + n + 3 * i;
                a[4 + i] = .2126f * q[0] + .7152f * q[1] + .0722f * q[2];
            }
        auto ar = e->NewFloatArray(a.size());
        if (ar)
            e->SetFloatArrayRegion(ar, 0, a.size(), a.data());
        return ar;
    } catch (...) {
        return nullptr;
    }
}
