// Offline asset compiler for NOIRLab noirlab2430b. See docs/manuals/observing.md.
// Input: djpeg -scale 1/2 -rgb -pnm noirlab2430b.jpg | ./panorama
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <vector>
#include <webp/encode.h>

using namespace std;
using Vec = array<double,3>;
constexpr int wSource = 20000, hSource = 10000;
constexpr double scale = hSource / M_PI;
constexpr int side = 512, border = 2, width = side + 2*border;
unsigned char rgb[hSource][wSource][3];

// The panorama is centered on Galactic longitude zero, east left.
// Rotate from the chart's equatorial J2000 basis into Galactic coordinates.
Vec source(Vec p) {
    auto [a,b,c] = p;
    return {
        -0.0548755604*a -0.8734370902*b -0.4838350155*c,
         0.4941094279*a -0.4448296300*b +0.7469822445*c,
        -0.8676661490*a -0.1980763734*b +0.4559837762*c
    };
}

Vec sample(int face,double u,double v) {
    Vec p{};
    p[face/2]=face%2 ? -1 : 1;
    p[(face/2+1)%3]=u;
    p[(face/2+2)%3]=v;
    auto [x,y,z]=source(p);
    double a=wSource/2.-.5-scale*atan2(y,x);
    double b=clamp(hSource/2.-.5-scale*atan2(z,hypot(x,y)),0.,hSource-1.);
    int i=floor(a),j=floor(b);
    a-=i; b-=j;
    Vec color{};
    for(int h=0;h<=1;h++) for(int w=0;w<=1;w++) for(int k=0;k<3;k++)
        color[k]+=rgb[min(j+h,hSource-1)][(i+w+wSource)%wSource][k]*(h?b:1-b)*(w?a:1-a);
    return color;
}

int main() {
    string format;
    int w,h,maxval;
    if(!(cin>>format>>w>>h>>maxval) || format!="P6" || w!=wSource || h!=hSource || maxval!=255 ||
        cin.get()!='\n' || !cin.read(reinterpret_cast<char*>(rgb),sizeof(rgb))) return 1;
    for(int n:{1,4,11}) for(int f=0;f<6;f++) for(int y=0;y<n;y++) for(int x=0;x<n;x++) {
        vector<unsigned char> buf;
        int m=n==1 ? 8 : n==4 ? 3 : 1;
        for(int j=-border;j<side+border;j++) for(int i=-border;i<side+border;i++) {
            Vec sum{};
            for(int r=0;r<m;r++) for(int s=0;s<m;s++) {
                Vec c=sample(f,2*(x*side+i+(s+.5)/m)/(side*n)-1,2*(y*side+j+(r+.5)/m)/(side*n)-1);
                for(int k=0;k<3;k++) sum[k]+=c[k];
            }
            for(double c:sum) buf.push_back(round(c/(m*m)));
        }
        uint8_t* out=nullptr;
        size_t len=WebPEncodeRGB(buf.data(),width,width,width*3,n==11 ? 80 : 84,&out);
        char name[128];
        snprintf(name,sizeof(name),"%d_%d_%d_%d.webp",n,f,x,y);
        ofstream file(name,ios::binary);
        if(!len || !file.write(reinterpret_cast<char*>(out),len)) return 2;
        WebPFree(out);
    }
}
