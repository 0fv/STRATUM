#include <jni.h>
#include "astrometry/solver.h"
#include <math.h>
#include <time.h>
#include <stdint.h>

typedef struct {
    JNIEnv* env;
    jobject active;
    jmethodID get;
    int64_t deadline;
} SolveTimer;

static int64_t monotonic_ns(void) {
    struct timespec now;
    if(clock_gettime(CLOCK_MONOTONIC,&now))return -1;
    return (int64_t)now.tv_sec*1000000000LL+now.tv_nsec;
}
static time_t poll_timer(void* arg) {
    SolveTimer* t=arg;
    int64_t now=monotonic_ns();
    if(now<0 || now>=t->deadline)return 0;
    if(!t->active)return 1;
    JNIEnv* e=t->env;
    if((*e)->ExceptionCheck(e))return 0;
    jboolean ok=(*e)->CallBooleanMethod(e,t->active,t->get);
    return !(*e)->ExceptionCheck(e) && ok;
}
JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_blind(JNIEnv* e,jobject o,jstring path,jdoubleArray xy,jint w,jint h,jint seconds,jobject active){
 if(!path || !xy || !seconds || seconds==INT32_MIN)return NULL;
 SolveTimer timer={e,active,NULL,0};
 if(active){
  jclass cls=(*e)->GetObjectClass(e,active);
  if(!cls)return NULL;
  timer.get=(*e)->GetMethodID(e,cls,"getAsBoolean","()Z");
  if(!timer.get)return NULL;
 }
 int n=(*e)->GetArrayLength(e,xy)/2;
 if(n<8 || n>100 || w<16 || h<16)return NULL;
 const char* name=(*e)->GetStringUTFChars(e,path,NULL);
 if(!name)return NULL;
 index_t* idx=index_load(name,0,NULL);
 (*e)->ReleaseStringUTFChars(e,path,name);
 if(!idx)return NULL;
 double pos[200];
 (*e)->GetDoubleArrayRegion(e,xy,0,2*n,pos);
 if((*e)->ExceptionCheck(e)){index_free(idx);return NULL;}
 const int quick=seconds<0;
 if(quick)seconds=-seconds;
 int64_t start=monotonic_ns();
 if(start<0){index_free(idx);return NULL;}
 const int64_t budget=(int64_t)seconds*1000000000LL;
 jdoubleArray result=NULL;
 // A tighter quad-code search rejects distant candidates cheaply. Reserve
 // most of the same wall-time budget for the normal tolerance if needed.
 // The short capped passes for wide fields retain their original settings.
 for(int fast=(!quick && seconds>=5);fast>=0;--fast){
  timer.deadline=start+(fast?budget*2/5:budget);
  if(!poll_timer(&timer))break;
  solver_t* s=solver_new();
  if(!s)break;
  if(quick)s->maxquads=1200;
  if(fast)s->codetol=0.005;
  starxy_t* stars=starxy_new(n,FALSE,FALSE);
  if(!stars){solver_free(s);break;}
  for(int i=0;i<n;i++){
   starxy_setx(stars,i,pos[2*i]);
   starxy_sety(stars,i,pos[2*i+1]);
  }
  solver_add_index(s,idx);
  solver_set_field(s,stars);
  solver_set_field_bounds(s,0,w,0,h);
  double minquad=fmin(w,h)*0.1, maxquad=hypot(w,h);
  s->funits_lower=idx->index_scale_lower/maxquad;
  s->funits_upper=idx->index_scale_upper/minquad;
  solver_set_quad_size_range(s,minquad,maxquad);
  solver_set_keep_logodds(s,log(1e9));
  s->logratio_toprint=log(1e9);
  s->verify_pix=1.5;
  s->timer_callback=poll_timer;
  s->userdata=&timer;
  solver_preprocess_field(s);
  if(poll_timer(&timer))solver_run(s);
  if(s->best_match_solves && !(*e)->ExceptionCheck(e)){
   MatchObj* m=solver_get_best_match(s);
   double ra,dec;
   tan_pixelxy2radec(&m->wcstan,w/2.,h/2.,&ra,&dec);
   if(m->wcs_valid && isfinite(ra)&&isfinite(dec)&&m->nmatch>=6 && m->scale>0){
    double data[209]={ra,dec,m->scale,m->nmatch,m->logodds,m->wcstan.cd[0][0],m->wcstan.cd[0][1],m->wcstan.cd[1][0],m->wcstan.cd[1][1]};
    int len=9;
    for(int i=0;m->theta && m->refxy && i<m->nfield && len<209;i++){
     int j=m->theta[i];
     if(j>=0 && j<m->nindex){
      data[len++]=m->refxy[2*j]-w/2.;
      data[len++]=m->refxy[2*j+1]-h/2.;
     }
    }
    result=(*e)->NewDoubleArray(e,len);
    if(result)(*e)->SetDoubleArrayRegion(e,result,0,len,data);
   }
  }
  solver_free(s);
  if(result || (*e)->ExceptionCheck(e))break;
 }
 index_free(idx);
 return result;
}

// Query the Tycho tag-along table already shipped with Astrometry.net's
// 4100-series indexes. Return BT, VT separately to keep the transform explicit.
JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_tycho(JNIEnv* e,jobject o,jstring path,
        jdouble ra,jdouble dec,jdouble radius) {
    if(!(radius>0 && radius<=20 && fabs(dec)<=90 && isfinite(ra)))return NULL;
    const char* file=(*e)->GetStringUTFChars(e,path,NULL);
    if(!file)return NULL;
    index_t* idx=index_load(file,0,NULL);
    (*e)->ReleaseStringUTFChars(e,path,file);
    if(!idx)return NULL;
    double *pos=NULL,*b=NULL,*v=NULL;
    int *ids=NULL,n=0;
    jdoubleArray result=NULL;
    startree_search_for_radec(idx->starkd,ra,dec,radius,NULL,&pos,&ids,&n);
    if(n>0 && n<=200000 && pos && ids){
        b=startree_get_data_column(idx->starkd,"MAG_BT",ids,n);
        v=startree_get_data_column(idx->starkd,"MAG_VT",ids,n);
        if(b && v){
            double *rows=malloc(sizeof(double)*4*n);
            if(rows){
                int used=0;
                for(int i=0;i<n;i++){
                    if(!isfinite(b[i]) || !isfinite(v[i]) || b[i]<=0 || v[i]<=0 || v[i]>17 || b[i]>19 ||
                       b[i]-v[i]<-.5 || b[i]-v[i]>2.4)continue;
                    rows[used++]=pos[2*i];rows[used++]=pos[2*i+1];
                    rows[used++]=b[i];rows[used++]=v[i];
                }
                result=(*e)->NewDoubleArray(e,used);
                if(result)(*e)->SetDoubleArrayRegion(e,result,0,used,rows);
                free(rows);
            }
        }
    }
    free(pos);free(ids);free(b);free(v);
    index_free(idx);
    return result;
}
