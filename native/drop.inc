// Forward mapping of a shrunken input pixel into the reference lattice.
// Pixel boundaries, not centers, lie on integer grid lines here.
struct Corner { double x,y; };
inline double overlap(const Corner *quad,int x,int y) {
    Corner a[12],b[12];
    for(int i=0;i<4;i++)a[i]={quad[i].x-x,quad[i].y-y};
    int n=4;
    for(int side=0;side<4;side++){
        int m=0;
        auto signedDistance=[&](Corner p) {
            return side==0?p.x:side==1?1-p.x:side==2?p.y:1-p.y;
        };
        Corner last=a[n-1];double u=signedDistance(last);
        for(int i=0;i<n;i++) {
            Corner q=a[i];double v=signedDistance(q);
            if((v<0)!=(u<0)){
                double t=u/(u-v);
                b[m++]={last.x+t*(q.x-last.x),last.y+t*(q.y-last.y)};
            }
            if(v>=0)b[m++]=q;
            last=q;u=v;
        }
        if(m<3)return 0;
        n=m;copy_n(b,n,a);
    }
    double area=0;
    for(int i=0,j=n-1;i<n;j=i++)area+=a[j].x*a[i].y-a[i].x*a[j].y;
    return .5*abs(area);
}
void drizzle(Input &f, Calibration &cal, int x,int y,int w,int h,int bands,
             float *values,float *weights,double zoom,double fraction,bool mosaic){
    const int n=w*h;
    fill_n(values,n*bands,0.f);fill_n(weights,n*bands,0.f);
    const double a=f.a,b=f.b,tx=f.tx,ty=f.ty;
    int l=f.s.f.w,t=f.s.f.h,r=0,bot=0;
    for(int i:{x,x+w})for(int j:{y,y+h}){
        double u=i/zoom-.5,v=j/zoom-.5;
        double px,py; f.mapPt(u,v,px,py);
        l=min(l,int(floor(px))-1);t=min(t,int(floor(py))-1);
        r=max(r,int(ceil(px))+2);bot=max(bot,int(ceil(py))+2);
    }
    l=max(0,l);t=max(0,t);r=min(r,f.s.f.w);bot=min(bot,f.s.f.h);
    const int sw=r-l,sh=bot-t;
    if(sw<=0||sh<=0){fill_n(values,n*bands,NAN);return;}
    Floats src(sw*sh*(mosaic?1:bands));
    // Read in source coordinates, then map each drop's corners back to the reference.
    bool projective=f.useH;
    f.useH=false;
    f.a=1;f.b=f.tx=f.ty=0;
    f.sample(cal,l,t,sw,sh,mosaic?1:bands,src.data(),!mosaic,1);
    f.a=a;f.b=b;f.tx=tx;f.ty=ty;f.useH=projective;
    auto inverse=[&](double u,double v) {
        const auto &m=f.h;
        double A=m[0]-u*m[6],B=m[1]-u*m[7],C=m[3]-v*m[6],D=m[4]-v*m[7];
        double det=A*D-B*C;
        need(abs(det)>1e-8);
        u-=m[2];v-=m[5];
        return Corner{((D*u-B*v)/det+.5)*zoom-x, ((A*v-C*u)/det+.5)*zoom-y};
    };
    double s=zoom/(a*a+b*b),dx=a*s*fraction*.5,dy=-b*s*fraction*.5;
    double rad=abs(dx)+abs(dy);
    for(int j=0;j<sh;j++)for(int i=0;i<sw;i++){
        double u=l+i-tx,v=t+j-ty;
        double cx=(a*u+b*v)*s+zoom*.5-x,cy=(-b*u+a*v)*s+zoom*.5-y;
        int xmin=max(0,int(floor(cx-rad))),xmax=min(w,int(ceil(cx+rad)));
        int ymin=max(0,int(floor(cy-rad))),ymax=min(h,int(ceil(cy+rad)));
        Corner q[]={{cx-dx+dy,cy-dy-dx},{cx+dx+dy,cy+dy-dx},{cx+dx-dy,cy+dy+dx},{cx-dx-dy,cy-dy+dx}};
        if(projective) {
            double d=fraction*.5, xx=l+i, yy=t+j;
            q[0]=inverse(xx-d,yy-d); q[1]=inverse(xx+d,yy-d);
            q[2]=inverse(xx+d,yy+d); q[3]=inverse(xx-d,yy+d);
            xmin=w;ymin=h;xmax=ymax=0;
            for(auto &p:q){
                xmin=min(xmin,int(floor(clamp(p.x,0.,double(w)))));
                xmax=max(xmax,int(ceil(clamp(p.x,0.,double(w)))));
                ymin=min(ymin,int(floor(clamp(p.y,0.,double(h)))));
                ymax=max(ymax,int(ceil(clamp(p.y,0.,double(h)))));
            }
        }
        int channel=mosaic?f.s.band(l+i,t+j):0;
        for(int yy=ymin;yy<ymax;yy++)for(int xx=xmin;xx<xmax;xx++){
            double ar=!projective && abs(dy)<1e-10?(min(cx+rad,xx+1.)-max(cx-rad,double(xx)))*
                                      (min(cy+rad,yy+1.)-max(cy-rad,double(yy))):overlap(q,xx,yy);
            if(ar<1e-10)continue;
            for(int k=0;k<(mosaic?1:bands);k++){
                int index=(k+channel)*n+yy*w+xx;
                float val=src[k*sw*sh+j*sw+i];
                if(isfinite(val)){values[index]+=ar*val;weights[index]+=ar;}
            }
        }
    }
    for(int i=0;i<n*bands;i++)values[i]=weights[i]>0?values[i]/weights[i]:NAN;
}
