// Linear tools. All operations read un-stretched float samples. The user supplies
// no executable code: PixelMath is a bounded, verified postfix program.
namespace deep {
struct Program {
    struct Op { int code; double arg; };
    vector<Op> ops;
    void read(const Doubles &p,size_t &i,int extra) {
        int depth=0;
        while(i+1<p.size()){
            int c=p[i];double v=p[i+1];i+=2;
            if(c==-1){need(depth==1);return;}
            need(((c>=0&&c<=26+extra)||(c>=30&&c<=43))&&ops.size()<192);
            int argc=c>=42?2:c>=30?1:(c<=5||c>=27)?0:c<=14?1:c<=24?2:3;
            need(depth>=argc);
            depth+=1-argc;need(depth<=48);
            ops.push_back({c,v});
        }
        need(false);
    }
    double eval(double r,double g,double b,double t,const double *extra)const {
        double s[48];int n=0;
        for(const auto &op:ops){
            if(op.code>=27&&op.code<=29){s[n++]=extra[op.code-27];continue;}
            if(op.code<=5){
                s[n++]=op.code==0?op.arg:op.code==1?r:op.code==2?g:op.code==3?b:
                       op.code==4?.2126*r+.7152*g+.0722*b:t;
                continue;
            }
            double z=(op.code==25||op.code==26)?s[--n]:0,y=((op.code>=15&&op.code<=26)||op.code>=42)?s[--n]:0;
            auto &x=s[n-1];
            switch(op.code){
                case 6:x=-x;break;
                case 7:x=abs(x);break;
                case 8:x=sqrt(x);break;
                case 9:x=log(x);break;
                case 10:x=exp(x);break;
                case 11:x=asinh(x);break;
                case 12:x=sin(x);break;
                case 13:x=cos(x);break;
                case 14:x=log10(x);break;
                case 15:x+=y;break;
                case 16:x-=y;break;
                case 17:x*=y;break;
                case 18:x/=y;break;
                case 19:x=pow(x,y);break;
                case 20:x=min(x,y);break;
                case 21:x=max(x,y);break;
                case 22:x=x<y;break;
                case 23:x=x>y;break;
                case 24:x=x==y;break;
                case 25:x=min(max(x,y),z);break;
                case 26:x=x!=0?y:z;break;
                case 30:x=tan(x);break;
                case 31:x=asin(x);break;
                case 32:x=acos(x);break;
                case 33:x=atan(x);break;
                case 34:x=sinh(x);break;
                case 35:x=cosh(x);break;
                case 36:x=tanh(x);break;
                case 37:x=floor(x);break;
                case 38:x=ceil(x);break;
                case 39:x=round(x);break;
                case 40:x=log2(x);break;
                case 41:x=(x>0)-(x<0);break;
                case 42:x=atan2(x,y);break;
                case 43:x=fmod(x,y);break;
            }
        }
        return s[0];
    }
};
#include "psf.inc"
// Richardson-Lucy on luminance. A complete iteration propagates
// information by two kernel radii. Discard this halo at every tile boundary.
void restore(Floats &image,int w,int h,int channels,float sigma,int iterations,float noise,
             Callback &tick,int pct,const Spread &psf,float regularize){
    int radius=psf.radius,n=w*h;
    Floats kernel(2*radius+1),src(n),estimate(n),model(n),scratch(n);
    for(int i=-radius;i<=radius;i++)kernel[i+radius]=exp(-.5*i*i/(sigma*sigma));
    float sum=accumulate(kernel.begin(),kernel.end(),0.f);
    for(auto &v:kernel)v/=sum;
    auto blur=[&](const Floats &input,bool transpose){
        if(!psf.taps.empty()){psf.convolve(input,model,w,h,transpose);return;}
        for(int y=0;y<h;y++){
            auto p=input.data()+y*w;
            auto q=scratch.data()+y*w;
            fill_n(q,w,0);
            for(int d=-radius;d<=radius;d++){
                float weight=kernel[d+radius];
                int start=clamp(-d,0,w),end=clamp(w-d,0,w);
                for(int x=0;x<start;x++)q[x]+=p[0]*weight;
                for(int x=start;x<end;x++)q[x]+=p[x+d]*weight;
                for(int x=end;x<w;x++)q[x]+=p[w-1]*weight;
            }
        }
        fill(model.begin(),model.end(),0.f);
        for(int y=0;y<h;y++)for(int d=-radius;d<=radius;d++){
            auto p=scratch.data()+clamp(y+d,0,h-1)*w;
            auto q=model.data()+y*w;
            float weight=kernel[d+radius];
            for(int x=0;x<w;x++)q[x]+=p[x]*weight;
        }
    };
    for(int i=0;i<n;i++)
        estimate[i]=src[i]=max(0.f,channels==1?image[i]:.2126f*image[i]+.7152f*image[i+n]+.0722f*image[i+2*n]);
    Floats ratio(n);
    for(int j=0;j<iterations;j++){
        tick(pct);
        blur(estimate,false);
        for(int i=0;i<n;i++){
            float delta=src[i]-model[i];
            float damping=delta*delta/(delta*delta+noise*noise+1.e-30f);
            ratio[i]=1+damping*delta/max(1.e-20f,model[i]);
        }
        blur(ratio,true);
        for(int i=0;i<n;i++)estimate[i]*=clamp(model[i],0.f,4.f);
        if(regularize>0){
            // Edge-preserving diffusion constrained by the background noise.
            scratch=estimate;
            for(int y=1;y<h-1;y++)for(int x=1;x<w-1;x++){
                int i=y*w+x;float delta=0;
                float k=max(1.e-10f,noise+.015f*src[i]);
                for(int d:{-1,1,-w,w}){
                    float v=scratch[i+d]-scratch[i];
                    delta+=v/(1+(v/k)*(v/k));
                }
                estimate[i]+=.24f*regularize*delta;
            }
        }
    }
    for(int i=0;i<n;i++)if(src[i]>0){
        float scale=estimate[i]/src[i];
        for(int c=0;c<channels;c++)image[i+c*n]*=scale;
    }
}
} // namespace deep
// options: operation, RGB, L weight, sigma, iterations, noise, RGB sky,
// center preview edge (zero for full), then transforms or three programs.
extern "C" JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_process(
    JNIEnv *e,jobject,jobjectArray files,jdoubleArray args,jobject alive) {
    using namespace deep;
    try {
        Callback tick(e,alive);
        auto p=numbers(e,args,12);
        int kind=p[0],count=e->GetArrayLength(files)-1,steps=p[6];
        need(kind>=0&&kind<=3&&(kind==0?(count==3||count==4):kind==3?(count>=1&&count<=4):count==1));
        need(p[11]>=0&&p[11]<=2048);
        Input inputs[4]{};
        Calibration cal;
        Program expressions[3];
        if(kind==3){
            size_t i=12;
            for(auto &ex:expressions)ex.read(p,i,count-1);
            need(i==p.size());
        }
        if(kind==2)need(p[5]>=.35&&p[5]<=4&&steps>=1&&steps<=24&&p[7]>=0);
        if(kind==0)need(p.size()==12+4*count||p.size()==12+12*count);
        auto &img=inputs[0].s.f;
        int stacked=0;
        double seconds=0;
        vector<string> unique;
        for(int i=0;i<count;i++){
            auto &src=inputs[i];
            string filename=path(e,files,i+1);
            src.s.open(filename,"");
            auto &f=src.s.f;
            need(img.w==f.w&&img.h==f.h);
            if(kind==0){
                need(f.bands==1 && key(f,"BAYERPAT").empty());
                src.a=p[12+4*i];src.b=p[13+4*i];src.tx=p[14+4*i];src.ty=p[15+4*i];
                if(p.size()==12+12*count){
                    copy_n(&p[12+4*count+8*i],8,src.h);
                    src.useH=true;
                }
                need(abs(hypot(src.a,src.b)-1)<.06&&abs(src.tx)<200000&&abs(src.ty)<200000);
            }else src.a=1;
            src.scale=1;
            filename=key(f,"SRCGROUP",filename);
            if(kind==3&&i>0)continue;
            if(find(unique.begin(),unique.end(),filename)==unique.end()){
                unique.push_back(filename);
                stacked+=clamp(atoi(key(f,"NCOMBINE","1").c_str()),1,10000000);
                seconds+=atof(key(f,"EXPTIME","0").c_str());
            }
        }
        need(kind!=1||img.bands==3);
        int bands=kind==0||(kind==3&&p[4]==1)?3:img.bands,edge=p[11];
        int w=edge?min(edge,img.w):img.w,h=edge?min(edge,img.h):img.h;
        int ox=(img.w-w)/2,oy=(img.h-h)/2;
        Spread psf;
        if(kind==2){
            need(p[10]>=0&&p[10]<=1);
            psf.build(img,p);
        }
        Fits out;
        out.create(path(e,files,0).c_str(),w,h,bands,stacked);
        put(out,TDOUBLE,"EXPTIME",seconds);
        if(unique.size()==1&&!key(img,"SRCGROUP").empty())label(out,"SRCGROUP",key(img,"SRCGROUP"));
        for(auto tag:{"OBJECT","FILTER","INSTRUME"}){
            string value=key(img,tag);
            if(kind==0&&string(tag)!="OBJECT")continue;
            if(!value.empty())label(out,tag,value);
        }
        label(out,"PROCESS",vector<string>{"CHANNELS","TYCHO-PCC","RL","PIXELMATH"}[kind]);
        if(kind==0&&count==4)put(out,TDOUBLE,"LWEIGHT",p[4]);
        if(kind==1)for(int k=0;k<3;k++)put(out,TDOUBLE,"SKY"+to_string(k+1),p[8+k]);
        if(kind==2){
            label(out,"PSF",vector<string>{"GAUSSIAN","MOFFAT","AIRY","EMPIRICAL"}.at(int(p[8])));
            put(out,TDOUBLE,"RLREG",p[10]);
            put(out,TINT,"PSFSTARS",psf.used);
            if(p[8]==1)put(out,TDOUBLE,"MOFBETA",p[9]);
            if(p[8]!=3)put(out,TDOUBLE,"PSFSIGMA",p[5]);put(out,TINT,"RLSTEPS",steps);put(out,TDOUBLE,"RLDAMP",p[7]);}
        if(kind<=1)for(int i=0;i<3;i++)put(out,TDOUBLE,"GAIN"+to_string(i+1),p[1+i]);
        int halo=kind==2?steps*(2*psf.radius+(p[10]>0)):0;
        int done=0,total=((w+767)/768)*((h+511)/512);
        long bad=0;
        Floats data,plane;
        for(int y=0;y<h;y+=512)for(int x=0;x<w;x+=768){
            int tw=min(768,w-x),th=min(512,h-y);
            int l=max(0,ox+x-halo),t=max(0,oy+y-halo);
            int sw=min(img.w,ox+x+tw+halo)-l,sh=min(img.h,oy+y+th+halo)-t;
            int n=sw*sh;
            tick(done*1000/total);
            data.resize(n*max(bands,count));plane.resize(tw*th);
            Floats extra;
            int starts[3]={};
            if(kind==3) for(int i=1;i<count;i++){
                starts[i-1]=extra.size();
                int planes=inputs[i].s.f.bands;
                extra.resize(extra.size()+n*planes);
                inputs[i].sample(cal,l,t,sw,sh,planes,extra.data()+starts[i-1],true,1);
            }
            for(int i=0;i<(kind==3?1:count);i++)
                inputs[i].sample(cal,l,t,sw,sh,img.bands,data.data()+i*n,true,1);
            if(kind==3&&img.bands==1&&bands==3){
                copy_n(data.data(),n,data.data()+n);
                copy_n(data.data(),n,data.data()+2*n);
            }
            for(float &v:data)if(!isfinite(v)){bad++;v=0;}
            if(kind==2)restore(data,sw,sh,bands,p[5],steps,p[7],tick,done*1000/total,psf,p[10]);
            else for(int i=0;i<n;i++){
                double c[3]={data[i],data[i+(bands==3?n:0)],data[i+(bands==3?2*n:0)]};
                if(kind==0){
                    double lum=0;
                    for(int k=0;k<3;k++)c[k]*=p[1+k];
                    lum=.2126*c[0]+.7152*c[1]+.0722*c[2];
                    if(count==4&&lum>1.e-20){
                        double scale=1+p[4]*(max(0.f,data[i+3*n])/lum-1);
                        for(double &v:c)v*=scale;
                    }
                }
                for(int k=0;k<bands;k++){
                    double aux[3]={};
                    if(kind==3)for(int j=1;j<count;j++)
                        aux[j-1]=extra[starts[j-1]+i+(inputs[j].s.f.bands==1?0:k*n)];
                    data[i+k*n]=kind==3?expressions[k].eval(c[0],c[1],c[2],c[k],aux):
                                kind==1?(c[k]-p[8+k])*p[1+k]+p[9]:c[k];
                }
            }
            for(int k=0;k<bands;k++){
                for(int j=0;j<th;j++){
                    auto row=data.data()+k*n+(j+oy+y-t)*sw+ox+x-l;
                    for(int i=0;i<tw;i++){
                        float v=row[i];
                        if(!isfinite(v)){bad++;v=0;}
                        plane[j*tw+i]=v;
                    }
                }
                out.tile(x,y,tw,th,k,plane.data(),true);
            }
            tick(++done*1000/total);
        }
        need(out.close());
        return result(e,{double(w),double(h),double(bad),seconds,double(stacked),double(psf.used)});
    } catch(...){return nullptr;}
}
extern "C" JNIEXPORT jboolean JNICALL Java_sky_stratum_Native_snapshot(
    JNIEnv *e,jobject,jstring filename,jfloatArray pixels,jint count,jdouble seconds){
    using namespace deep;
    try{
        int size=e->GetArrayLength(pixels);
        need(size>=4&&count>0);
        float hdr[4];e->GetFloatArrayRegion(pixels,0,4,hdr);
        int w=hdr[0],h=hdr[1];
        need(w>=8&&w<=8192&&h>=8&&h<=8192&&size==4+4*w*h);
        auto name=e->GetStringUTFChars(filename,nullptr);need(name);
        string file(name);e->ReleaseStringUTFChars(filename,name);
        Fits out;out.create(file.c_str(),w,h,3,count);
        put(out,TDOUBLE,"EXPTIME",seconds);
        label(out,"PROCESS","LIVE RGB");
        put(out,TFLOAT,"SRCBIN",hdr[2]);
        Floats rows(w*3*64),plane(w*64);
        for(int y=0;y<h;y+=64){
            int len=min(64,h-y);
            e->GetFloatArrayRegion(pixels,4+w*h+3*y*w,3*w*len,rows.data());
            for(int k=0;k<3;k++){
                for(int i=0;i<w*len;i++)plane[i]=rows[i*3+k];
                out.tile(0,y,w,len,k,plane.data(),true);
            }
        }
        return out.close();
    }catch(...){return false;}
}
