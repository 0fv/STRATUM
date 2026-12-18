#include <jni.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <unistd.h>
#include <cstring>
#include <cmath>
#include <vector>
#include <algorithm>
#include "fitsio.h"
#include "erfa.h"
// Astrometry.net 0.97 starutil.inc, lines 180–246. See Astrometry-LICENSE.
#define WarnUnusedResult
#define InlineDefine static inline
#define anbool bool
#define unlikely(a) (a)
#include "coords.inc"
constexpr double D=M_PI/180;
static jdoubleArray result(JNIEnv* e,const std::vector<double>& v){
 auto a=e->NewDoubleArray(v.size());
 if(a)e->SetDoubleArrayRegion(a,0,v.size(),v.data());
 return a;
}
extern "C" JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_epoch(JNIEnv* e,jobject,double ra,double dec,double jd,jboolean back){
 double xyz[3],v[3],m[3][3],a,b;
 eraS2c(ra*D,dec*D,xyz);
 eraPmat06(2451545,jd-2451545,m);
 if(back)eraTrxp(m,xyz,v);else eraRxp(m,xyz,v);
 eraC2s(v,&a,&b);
 return result(e,{eraAnp(a)/D,b/D});
}
extern "C" JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_field(JNIEnv* e,jobject,jfloatArray data,double ra,double dec,double radius){
 double c[3],p[3],x,y;
 eraS2c(ra*D,dec*D,c);
 auto a=e->GetFloatArrayElements(data,nullptr);
 std::vector<double> v;
 int n=e->GetArrayLength(data);
 for(int i=0;i+1<n;i+=2){
  if(fabs(a[i+1]-dec)>radius)continue;
  eraS2c(a[i]*D,a[i+1]*D,p);
  if(star_coords(p,c,true,&x,&y)&&hypot(x,y)<radius*D){
   v.push_back(x/D);v.push_back(y/D);
  }
 }
 e->ReleaseFloatArrayElements(data,a,JNI_ABORT);
 return result(e,v);
}
// Read a single plane in bounded strips. Keep native resolution in the original file.
extern "C" JNIEXPORT jfloatArray JNICALL Java_sky_stratum_Native_read(JNIEnv* e,jobject,jstring path){
 const char* name=e->GetStringUTFChars(path,nullptr);
 fitsfile* f=nullptr; int status=0,dim=0;
 long sz[3]={};
 // A tiled FITS alternates between the descriptor table and compressed heap.
 // Read-only mapping avoids thousands of seeks through Android shared storage.
 void* mapped=MAP_FAILED;
 size_t bytes=0;
 const size_t length=strlen(name);
 if (length>=3 && !strcmp(name+length-3,".fz")) {
   int fd=open(name,O_RDONLY|O_CLOEXEC);
   if (fd>=0) {
     struct stat info{};
     if(!fstat(fd,&info) && S_ISREG(info.st_mode) && info.st_size>0 && info.st_size<=536870912) {
       bytes=info.st_size;
       mapped=mmap(nullptr,bytes,PROT_READ,MAP_PRIVATE,fd,0);
     }
     close(fd);
   }
 }
 void* buffer=mapped;
 size_t capacity=bytes;
 if (mapped==MAP_FAILED) fits_open_diskfile(&f,name,READONLY,&status);
 else fits_open_memfile(&f,name,READONLY,&buffer,&capacity,0,nullptr,&status);
 e->ReleaseStringUTFChars(path,name);
 if(!status) fits_get_img_dim(f,&dim,&status);
 // fpack stores the image as a tiled binary table after an empty primary HDU.
 if (!status && dim==0) {
   int type=0;
   fits_movabs_hdu(f,2,&type,&status);
   if (!status && fits_is_compressed_image(f,&status)) fits_get_img_dim(f,&dim,&status);
 }
 if(!status) fits_get_img_size(f,3,sz,&status);
 jfloatArray out=nullptr;
 long w=sz[0],h=sz[1];
 if(!status&&(dim==2 || (dim==3 && (sz[2]==1||sz[2]==3)))&&w>0&&h>0&&w<=65536&&h<=65536&&w*h<=300000000){
  long k=(std::max(w,h)+2047)/2048,W=w/k,H=h/k;
  char pattern[FLEN_VALUE]={};
  int ks=0,xoff=0,yoff=0;
  fits_read_key(f,TSTRING,"BAYERPAT",pattern,nullptr,&ks);
  bool rgb=dim==3&&sz[2]==3;
  bool cfa=!rgb && !ks && (!strcmp(pattern,"RGGB")||!strcmp(pattern,"GRBG")||
      !strcmp(pattern,"GBRG")||!strcmp(pattern,"BGGR"));
  ks=0;fits_read_key(f,TINT,"XBAYROFF",&xoff,nullptr,&ks);
  ks=0;fits_read_key(f,TINT,"YBAYROFF",&yoff,nullptr,&ks);
  if(cfa||rgb){
    if(cfa) k=(k+1)/2*2;
    while((w/k)*(h/k)>2304000) k+=cfa?2:1;
    W=w/k; H=h/k;
  }
  const long n=W*H;
  std::vector<float> pix(4+n*((rgb||cfa)?4:1)),row(w*16);
  pix[0]=W;pix[1]=H;pix[2]=k;pix[3]=0; int keyStatus=0; float scale=0; fits_read_key(f,TFLOAT,"SCALE",&scale,nullptr,&keyStatus); if(!keyStatus&&scale>0&&scale<120)pix[3]=scale;
  for(int plane=0;plane<(rgb?3:1);plane++)for(long y=0;y<H*k&&!status;y+=16){
   const long rows=std::min(16L,H*k-y);
   fits_read_img(f,TFLOAT,1+plane*w*h+y*w,w*rows,nullptr,row.data(),nullptr,&status);
   for(long j=0;j<rows && !status;j++){
    const float* in=row.data()+j*w;
    for(long x=0;x<W;x++)for(long sub=0;sub<k;sub++){
     float v=*in++;
     if(!std::isfinite(v))continue;
     long i=((y+j)/k)*W+x;
     if(cfa){
       char c=pattern[2*((y+j+yoff)&1)+((x*k+sub+xoff)&1)];
       int b=c=='R'?0:c=='G'?1:2;
       pix[4+n+3*i+b]+=v*(b==1?2:4)/float(k*k);
     }else if(rgb)pix[4+n+3*i+plane]+=v/float(k*k);
     else pix[4+i]+=v/float(k*k);
    }
   }
  }
  if(cfa||rgb)for(long i=0;i<n;i++){
    float *p=pix.data()+4+n+3*i;
    pix[4+i]=.2126f*p[0]+.7152f*p[1]+.0722f*p[2];
  }
  if(!status&&W&&H){
   out=e->NewFloatArray(pix.size());
   if(out)e->SetFloatArrayRegion(out,0,pix.size(),pix.data());
  }
 }
 if(f){int err=0;fits_close_file(f,&err);}
 if(mapped!=MAP_FAILED) munmap(mapped,bytes);
 return out;
}

// Geocentric J2000 directions for planning. Indices follow Plan94, with
// Earth replaced by the Moon and the Sun in slot 0. No refraction/parallax.
extern "C" JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_solar(JNIEnv* e,jobject,double utc){
 double earth[2][3], bary[2][3], pv[2][3], v[3], ra, dec, tai1, tai2, tt1, tt2;
 if (!std::isfinite(utc) || eraUtctai(2451545,utc-2451545,&tai1,&tai2)<0 ||
     eraTaitt(tai1,tai2,&tt1,&tt2) || eraEpv00(tt1,tt2,earth,bary)) return nullptr;
 std::vector<double> out;
 for(int i=0;i<=8;i++){
   if(i==3){
     eraMoon98(tt1,tt2,pv);
     eraCp(pv[0],v);
   }else if(i==0){
     eraSxp(-1,earth[0],v);
   }else{
     double lag=0;
     for(int j=0;j<2;j++){
       if(eraPlan94(tt1,tt2-lag,i,pv)) return nullptr;
       eraPmp(pv[0],earth[0],v);
       lag=eraPm(v)/173.1446327;
     }
   }
   eraC2s(v,&ra,&dec);
   out.push_back(eraAnp(ra)/D);
   out.push_back(dec/D);
 }
 return result(e,out);
}

extern "C" JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_earth(JNIEnv* e,jobject,double utc){
 double earth[2][3],bary[2][3],ta,tb,a,b;
 if(!std::isfinite(utc) || eraUtctai(2451545,utc-2451545,&ta,&tb)<0 || eraTaitt(ta,tb,&a,&b) ||
     eraEpv00(a,b,earth,bary))return nullptr;
 return result(e,{earth[0][0],earth[0][1],earth[0][2],a+b});
}

// Client-side FITS header completion: writes missing keywords without overwriting driver-supplied cards.
extern "C" JNIEXPORT jboolean JNICALL Java_sky_stratum_Native_patchFitsHeader(
    JNIEnv* e, jobject, jstring path, jobjectArray keys, jobjectArray values) {
 const char* file = e->GetStringUTFChars(path, nullptr);
 if (!file) return JNI_FALSE;
 fitsfile* f = nullptr;
 int status = 0;
 fits_open_file(&f, file, READWRITE, &status);
 e->ReleaseStringUTFChars(path, file);
 if (status || !f) return JNI_FALSE;
 int n = std::min(e->GetArrayLength(keys), e->GetArrayLength(values));
 for (int i = 0; i < n; i++) {
  auto ks = (jstring)e->GetObjectArrayElement(keys, i);
  auto vs = (jstring)e->GetObjectArrayElement(values, i);
  const char* k = ks ? e->GetStringUTFChars(ks, nullptr) : nullptr;
  const char* v = vs ? e->GetStringUTFChars(vs, nullptr) : nullptr;
  if (k && v && k[0] && v[0]) {
   char card[FLEN_CARD];
   int checkStatus = 0;
   fits_read_card(f, k, card, &checkStatus);
   // Existing RA/DEC (degrees) take priority over an inferred object coordinate.
   if (checkStatus == KEY_NO_EXIST && (!strcmp(k,"OBJCTRA") || !strcmp(k,"OBJCTDEC"))) {
    checkStatus=0;
    fits_read_card(f,!strcmp(k,"OBJCTRA") ? "RA" : "DEC",card,&checkStatus);
   }
   if (checkStatus == KEY_NO_EXIST) {
    char* end = nullptr;
    double num = strtod(v, &end);
    int wStatus = 0;
    if (end && *end == '\0' && std::isfinite(num)) {
     fits_update_key(f, TDOUBLE, k, &num, "STRATUM", &wStatus);
    } else {
     fits_update_key_str(f, k, v, "STRATUM", &wStatus);
    }
   }
  }
  if (k) e->ReleaseStringUTFChars(ks, k);
  if (v) e->ReleaseStringUTFChars(vs, v);
  if (ks) e->DeleteLocalRef(ks);
  if (vs) e->DeleteLocalRef(vs);
 }
 status = 0;
 fits_close_file(f, &status);
 return status == 0 ? JNI_TRUE : JNI_FALSE;
}
