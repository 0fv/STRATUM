#include <jni.h>
#include <libraw/libraw.h>
#include <algorithm>
#include <memory>
#include <vector>
#include <cmath>

// Luminance followed by display RGB. Match the CFA relative to the visible crop.
extern "C" JNIEXPORT jfloatArray JNICALL Java_sky_stratum_Native_raw(JNIEnv *env,jobject,jstring file,jint budget,jboolean fine) {
 try {
    auto raw=std::make_unique<LibRaw>();
    auto &d=raw->imgdata;
    d.rawparams.max_raw_memory_mb=std::min(384,std::max(128,budget*2));
    const char *path=env->GetStringUTFChars(file,nullptr);
    if(!path)return nullptr;
    int err=raw->open_file(path);
    env->ReleaseStringUTFChars(file,path);
    auto &s=d.sizes;
    bool xtrans=d.idata.filters==9;
    if(err || (!xtrans && d.idata.filters<1000) || d.idata.colors!=3 ||
       s.width<16 || s.height<16 || s.left_margin+s.width>s.raw_width ||
       s.top_margin+s.height>s.raw_height || raw->unpack() || !d.rawdata.raw_image ||
       s.raw_pitch<2*s.raw_width || s.raw_pitch%2) return nullptr;
    auto &c=d.color;
    int channel[6][6],black[6][6];
    for(int y=0;y<6;y++) for(int x=0;x<6;x++){
        int k=raw->COLOR(y,x);
        if(k<0||k>3)return nullptr;
        channel[y][x]=k==3?1:k;
        black[y][x]=c.black+c.cblack[k];
        if(c.cblack[4] && c.cblack[5] && c.cblack[4]<=6 && c.cblack[5]<=6)
            black[y][x]+=c.cblack[6+(y%c.cblack[4])*c.cblack[5]+x%c.cblack[5]];
    }
    auto wb=c.cam_mul[1]>0 ? c.cam_mul : c.pre_mul;
    float mul[3];
    for(int i=0;i<3;i++)mul[i]=wb[1]>0&&wb[i]>0?wb[i]/wb[1]:1.f;
    int bin=2;
    const long limit=std::min(3200000L,std::max(800000L,long(budget)*12000));
    while(long(s.width/bin)*(s.height/bin)>(fine?limit*3:limit)) bin+=2;
    if(xtrans && !fine) bin=std::max(4,bin);
    int w=s.width/bin,h=s.height/bin,n=w*h;
    std::vector<float> out(4+(fine?1:4)*n);
    out[0]=w;out[1]=h;out[2]=bin;out[3]=xtrans?-6:-2;
    for(int y=0,i=0;y<h;y++)for(int x=0;x<w;x++,i++){
        float sum[3]={};int count[3]={};
        for(int j=0;j<bin;j++){
            auto row=d.rawdata.raw_image+(s.top_margin+bin*y+j)*size_t(s.raw_pitch/2)+s.left_margin+bin*x;
            int v=(bin*y+j)%6;
            for(int l=0;l<bin;l++){
                int u=(bin*x+l)%6,k=channel[v][u];
                sum[k]+=float(row[l])-black[v][u];count[k]++;
            }
        }
        // Keep star detection independent of camera white balance and display colour.
        out[4+i]=(sum[0]+sum[1]+sum[2])/(bin*bin);
        if(fine)continue;
        for(int k=0;k<3;k++)sum[k]*=mul[k]/std::max(1,count[k]);
        float *rgb=out.data()+4+n+i*3;
        for(int k=0;k<3;k++){
            auto m=c.rgb_cam[k];
            rgb[k]=std::max(0.f,m[0]*sum[0]+m[1]*sum[1]+m[2]*sum[2]);
        }
    }
    raw.reset();
    auto result=env->NewFloatArray(out.size());
    if(result)env->SetFloatArrayRegion(result,0,out.size(),out.data());
    return result;
 } catch(...) {return nullptr;}
}
