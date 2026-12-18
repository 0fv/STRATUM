// Streaming linear integration. A single worker owns the temporary files.
// The reference pixel (x,y) maps to (a*x-b*y+tx, b*x+a*y+ty) in this exposure.
#include <jni.h>
#include "fitsio.h"
#include <libraw/libraw.h>
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <memory>
#include <string>
#include <vector>
#include <cstring>
#include <sys/statvfs.h>

namespace {
void need(bool ok) { if(!ok) throw 1; }
struct Fits {
    fitsfile *p=nullptr;
    int status=0, w=0, h=0, bands=1;
    ~Fits() { close(); }
    bool close() {
        int e=0;
        if(p) fits_close_file(p,&e);
        p=nullptr;
        return e==0;
    }
    void open(const char *file) {
        fits_open_diskfile(&p,file,READONLY,&status);
        need(!status);
        int dim=0,type;
        fits_get_img_dim(p,&dim,&status);
        if(!status && dim==0) {
            fits_movabs_hdu(p,2,&type,&status);
            if(!status) fits_get_img_dim(p,&dim,&status);
        }
        long size[3]={};
        fits_get_img_size(p,3,size,&status);
        need(!status && (dim==2 || (dim==3 && (size[2]==1 || size[2]==3))) &&
            size[0]>=8 && size[1]>=8 && size[0]<=65536 && size[1]<=65536 && size[0]*size[1]<=256000000);
        w=size[0]; h=size[1]; bands=dim==2?1:size[2];
    }
    void create(const char *name,int width,int height,int planes,int n) {
        w=width;h=height;bands=planes;
        fits_create_diskfile(&p,name,&status);
        need(!status);
        long size[]={w,h,bands};
        fits_create_img(p,FLOAT_IMG,bands==1?2:3,size,&status);
        fits_update_key(p,TINT,"NCOMBINE",&n,"STRATUM averaged frames",&status);
        fits_write_history(p,"STRATUM linear integration, reference frame coordinates, no WCS",&status);
        need(!status);
    }
    void tile(int x,int y,int width,int height,int plane,float *data,bool write=false) {
        long start[]={x+1,y+1,plane+1},end[]={x+width,y+height,plane+1},inc[]={1,1,1};
        if(write) fits_write_subset(p,TFLOAT,start,end,data,&status);
        else fits_read_subset(p,TFLOAT,start,end,inc,nullptr,data,nullptr,&status);
        need(!status);
    }
    double level(int plane) {
        int dx=std::max(1,w/64),dy=std::max(1,h/64);
        long start[]={1,1,plane+1},end[]={w,h,plane+1},inc[]={dx,dy,1};
        std::vector<float> values(((w+dx-1)/dx)*((h+dy-1)/dy));
        fits_read_subset(p,TFLOAT,start,end,inc,nullptr,values.data(),nullptr,&status);
        need(!status);
        auto mid=values.begin()+values.size()/2;
        std::nth_element(values.begin(),mid,values.end());
        return *mid;
    }
};
struct Source {
    Fits image;
    std::unique_ptr<LibRaw> raw;
    int w,h,bands,pattern[6][6]={},radius=0;
    float black[6][6]={},wb[3]={1,1,1};
    void open(const char *file,bool camera) {
        if(!camera) {
            image.open(file);
            w=image.w;h=image.h;bands=image.bands;
            int e=0,xoff=0,yoff=0;
            char cfa[FLEN_VALUE]={};
            fits_read_key(image.p,TSTRING,"BAYERPAT",cfa,nullptr,&e);
            if(bands==1 && !e && *cfa) {
                need(!strcmp(cfa,"RGGB")||!strcmp(cfa,"BGGR")||!strcmp(cfa,"GRBG")||!strcmp(cfa,"GBRG"));
                fits_read_key(image.p,TINT,"XBAYROFF",&xoff,nullptr,&e);e=0;
                fits_read_key(image.p,TINT,"YBAYROFF",&yoff,nullptr,&e);
                for(int y=0;y<6;y++) for(int x=0;x<6;x++) {
                    char c=cfa[2*((y+(yoff&1))&1)+((x+(xoff&1))&1)];
                    pattern[y][x]=c=='R'?0:c=='G'?1:2;
                }
                bands=3;radius=1;
            }
            return;
        }
        raw=std::make_unique<LibRaw>();
        auto &d=raw->imgdata;
        d.rawparams.max_raw_memory_mb=384;
        need(!raw->open_file(file));
        auto &s=d.sizes;
        w=s.width;h=s.height;bands=3;
        need((d.idata.filters==9 || d.idata.filters>=1000) && d.idata.colors==3 &&
             w>=16 && h>=16 && long(w)*h<=120000000 && s.left_margin+w<=s.raw_width &&
             s.top_margin+h<=s.raw_height && !raw->unpack() && d.rawdata.raw_image &&
             s.raw_pitch>=2*s.raw_width && !(s.raw_pitch%2));
        radius=d.idata.filters==9?2:1;
        auto &c=d.color;
        for(int y=0;y<6;y++) for(int x=0;x<6;x++) {
            int k=raw->COLOR(y,x);need(k>=0 && k<4);
            pattern[y][x]=k==3?1:k;
            black[y][x]=c.black+c.cblack[k];
            if(c.cblack[4] && c.cblack[4]<=6 && c.cblack[5] && c.cblack[5]<=6)
                black[y][x]+=c.cblack[6+(y%c.cblack[4])*c.cblack[5]+x%c.cblack[5]];
        }
        auto balance=c.cam_mul[1]>0?c.cam_mul:c.pre_mul;
        for(int i=0;i<3;i++) if(balance[1]>0 && balance[i]>0)wb[i]=balance[i]/balance[1];
    }
    // Produce planar linear RGB with a halo, so interpolation is identical
    // on both sides of a tile boundary. Bayer and X-Trans use local CFA samples.
    void read(int x,int y,int width,int height,std::vector<float>& planes) {
        const int n=width*height;
        planes.resize(n*bands);
        if(!radius) {
            for(int b=0;b<bands;b++)image.tile(x,y,width,height,b,planes.data()+b*n);
            return;
        }
        int l=std::max(0,x-radius),t=std::max(0,y-radius);
        int r=std::min(w,x+width+radius),bot=std::min(h,y+height+radius);
        std::vector<float> sensor((r-l)*(bot-t));
        if(raw) {
            auto &d=raw->imgdata;
            for(int j=t;j<bot;j++) {
                auto row=d.rawdata.raw_image+size_t(j+d.sizes.top_margin)*(d.sizes.raw_pitch/2)+d.sizes.left_margin;
                for(int i=l;i<r;i++)sensor[(j-t)*(r-l)+i-l]=row[i]-black[j%6][i%6];
            }
        } else image.tile(l,t,r-l,bot-t,0,sensor.data());
        for(int j=y;j<y+height;j++)for(int i=x;i<x+width;i++) {
            float sum[3]={},weights[3]={};
            for(int yy=std::max(t,j-radius);yy<=std::min(bot-1,j+radius);yy++)
                for(int xx=std::max(l,i-radius);xx<=std::min(r-1,i+radius);xx++) {
                    int b=pattern[yy%6][xx%6],d=(xx-i)*(xx-i)+(yy-j)*(yy-j);
                    float f=1.f/std::max(1,d);
                    sum[b]+=f*sensor[(yy-t)*(r-l)+xx-l];weights[b]+=f;
                }
            float rgb[3];
            for(int b=0;b<3;b++)
                rgb[b]=wb[b]*(b==pattern[j%6][i%6]?sensor[(j-t)*(r-l)+i-l]:sum[b]/std::max(weights[b],.01f));
            for(int b=0;b<3;b++) {
                float v=rgb[b];
                if(raw) {
                    auto m=raw->imgdata.color.rgb_cam[b];
                    v=m[0]*rgb[0]+m[1]*rgb[1]+m[2]*rgb[2];
                }
                planes[b*n+(j-y)*width+i-x]=v;
            }
        }
    }
};
std::string path(JNIEnv *env,jobjectArray names,int i) {
    auto value=(jstring)env->GetObjectArrayElement(names,i);
    need(value);
    const char *s=env->GetStringUTFChars(value,nullptr);
    need(s);
    std::string result(s);
    env->ReleaseStringUTFChars(value,s);
    env->DeleteLocalRef(value);
    return result;
}
}

extern "C" JNIEXPORT jintArray JNICALL Java_sky_stratum_Native_integrate(JNIEnv *env,jobject,jobjectArray names,
    jboolean camera,jintArray shape,jint index,jint total,jdoubleArray transform,jobject alive) {
    try {
        need(env->GetArrayLength(names)==6 && env->GetArrayLength(shape)==3 &&
            env->GetArrayLength(transform)==4 && index>=0 && total>index);
        auto check=env->GetMethodID(env->GetObjectClass(alive),"test","(I)Z");
        need(check);
        Source src;
        src.open(path(env,names,0).c_str(),camera);
        int w=src.w,h=src.h,c=src.bands;
        jint size[3];
        env->GetIntArrayRegion(shape,0,3,size);
        if(index)need(w==size[0] && h==size[1] && c==size[2]);
        jdouble v[4];
        env->GetDoubleArrayRegion(transform,0,4,v);
        double a=v[0],b=v[1],dx=v[2],dy=v[3];
        need(std::abs(a*a+b*b-1)<.0001 && std::abs(dx)<200000 && std::abs(dy)<200000);
        Fits masters[3],out;
        float normalization[3]={};
        for(int i=0;i<3;i++) {
            auto file=path(env,names,3+i);
            if(file.empty())continue;
            masters[i].open(file.c_str());
            need(masters[i].w==w && masters[i].h==h && masters[i].bands==c);
        }
        if(masters[2].p)for(int k=0;k<c;k++) {
            normalization[k]=masters[2].level(k)-(masters[1].p?masters[1].level(k):0);
            need(normalization[k]>0);
        }
        const bool final=index+1==total;
        auto work=path(env,names,1);
        std::unique_ptr<FILE,decltype(&fclose)> spill(fopen(work.c_str(),index?"r+b":"w+b"),&fclose);
        need(spill!=nullptr);
        struct statvfs fs{};
        need(!statvfs(work.c_str(),&fs));
        unsigned long long required=4ULL*w*h*(c+(total>1 && !index?c+1:0))+67108864;
        need(fs.f_bavail*1ULL*fs.f_frsize>required);
        if(final)out.create(path(env,names,2).c_str(),w,h,c,total);
        std::vector<float> data,buf,cal[3];
        for(int y=0;y<h;y+=96) {
            if(!env->CallBooleanMethod(alive,check,y*100/h) || env->ExceptionCheck())return nullptr;
            for(int x=0;x<w;x+=512) {
                const int width=std::min(512,w-x),height=std::min(96,h-y),n=width*height;
                double x0=a*x-b*y+dx,y0=b*x+a*y+dy;
                int l=std::max(0,int(floor(x0+std::min(0.,a*(width-1))+std::min(0.,-b*(height-1))))),
                    t=std::max(0,int(floor(y0+std::min(0.,b*(width-1))+std::min(0.,a*(height-1))))),
                    r=std::min(w,2+int(floor(x0+std::max(0.,a*(width-1))+std::max(0.,-b*(height-1))))),
                    bottom=std::min(h,2+int(floor(y0+std::max(0.,b*(width-1))+std::max(0.,a*(height-1)))));
                buf.assign(n*(c+1),0);
                auto offset=ftello(spill.get());
                need(offset>=0);
                if(index)need(fread(buf.data(),sizeof(float),buf.size(),spill.get())==buf.size());
                if(r>l && bottom>t) {
                    const int sw=r-l,sh=bottom-t,sn=sw*sh;
                    src.read(l,t,sw,sh,data);
                    for(int k=0;k<c;k++) {
                        auto p=data.data()+k*sn;
                        for(int m=0;m<3;m++)if(masters[m].p) {
                            cal[m].resize(sn);
                            masters[m].tile(l,t,sw,sh,k,cal[m].data());
                        }
                        if(masters[0].p || masters[1].p || masters[2].p)for(int i=0;i<sn;i++) {
                            const float bias=masters[1].p?cal[1][i]:0;
                            const float gain=masters[2].p?(cal[2][i]-bias)/normalization[k]:1;
                            p[i]=gain>.1f && gain<8?(p[i]-(masters[0].p?cal[0][i]:bias))/gain:NAN;
                        }
                    }
                    for(int j=0;j<height;j++)for(int i=0;i<width;i++) {
                        double u=x0+a*i-b*j-l,z=y0+b*i+a*j-t;
                        if(u<0 || z<0 || u>sw-1 || z>sh-1)continue;
                        int ix=int(u),iy=int(z),q=iy*sw+ix;
                        int qx=ix+1<sw?1:0,qy=iy+1<sh?sw:0;
                        float fx=u-ix,fy=z-iy,val[3];
                        bool valid=true;
                        for(int k=0;k<c;k++) {
                            auto p=data.data()+k*sn+q;
                            val[k]=(1-fy)*((1-fx)*p[0]+fx*p[qx])+fy*((1-fx)*p[qy]+fx*p[qy+qx]);
                            valid=valid && std::isfinite(val[k]);
                        }
                        if(!valid)continue;
                        int idx=j*width+i;
                        float count=++buf[c*n+idx];
                        for(int k=0;k<c;k++) {
                            auto &mean=buf[k*n+idx];mean+=(val[k]-mean)/count;
                        }
                    }
                }
                if(final) {
                    for(int k=0;k<c;k++)out.tile(x,y,width,height,k,buf.data()+k*n,true);
                } else {
                    need(fseeko(spill.get(),offset,SEEK_SET)==0);
                    need(fwrite(buf.data(),sizeof(float),buf.size(),spill.get())==buf.size());
                    need(fseeko(spill.get(),0,SEEK_CUR)==0);
                }
            }
        }
        need(out.close() && !fflush(spill.get()));
        jintArray result=env->NewIntArray(3);
        jint dims[]={w,h,c};
        if(result)env->SetIntArrayRegion(result,0,3,dims);
        return result;
    } catch(...) {return nullptr;}
}

#include "reduction.inc"
#include "develop.inc"
#include "tools.inc"
#include "layers.inc"
