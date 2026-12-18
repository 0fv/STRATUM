#include <jni.h>
#include <array>
#include <cstdint>
#include <algorithm>

// Input stops at the next XML tag. Carry the remaining sextets across socket reads.
// State: digit count, accumulator, padding, decoded bytes produced on this call.
extern "C" JNIEXPORT jint JNICALL Java_sky_stratum_Native_unpack(
    JNIEnv *env, jobject, jbyteArray input, jint offset, jint length,
    jbyteArray output, jintArray state) {
    constexpr int limit = 131072;
    if (!input || !output || !state || offset < 0 || length < 0 || length > limit ||
        offset > env->GetArrayLength(input)-length ||
        env->GetArrayLength(output) < length || env->GetArrayLength(state)<4) return -1;
    static const auto table = [] {
        std::array<int,256> t{};
        t.fill(-1);
        const char *abc="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        for (int i=0; i<64; ++i) t[unsigned(abc[i])]=i;
        return t;
    }();
    jint carry[4];
    env->GetIntArrayRegion(state,0,4,carry);
    int digits=carry[0], pad=carry[2], out=0, i=0;
    if (digits<0 || digits>3 || pad<0 || pad>2) return -1;
    uint32_t acc=carry[1];
    // Use region copies instead of pinning the ART heap during file or socket I/O.
    thread_local static uint8_t src[limit], dst[limit];
    env->GetByteArrayRegion(input,offset,length,reinterpret_cast<jbyte*>(src));
    while (i<length && src[i]!='<') {
        if (!digits && !pad && i+4<=length) {
            int a=table[src[i]], b=table[src[i+1]], c=table[src[i+2]], d=table[src[i+3]];
            if ((a|b|c|d)>=0) {
                dst[out++]=(a<<2)|(b>>4);
                dst[out++]=(b<<4)|(c>>2);
                dst[out++]=(c<<6)|d;
                i+=4;
                continue;
            }
        }
        const uint8_t ch=src[i++];
        if (ch=='\r'||ch=='\n'||ch==' '||ch=='\t') continue;
        if (ch=='=') {
            if (digits<2 || ++pad>4-digits) return -1;
            continue;
        }
        int v=table[ch];
        if (pad || v<0) return -1;
        acc=(acc<<6)|unsigned(v);
        if (++digits>=2) dst[out++]=acc>>(8-2*digits);
        digits%=4;
    }
    carry[0]=digits; carry[1]=acc; carry[2]=pad; carry[3]=out;
    env->SetIntArrayRegion(state,0,4,carry);
    env->SetByteArrayRegion(output,0,out,reinterpret_cast<jbyte*>(dst));
    return i;
}
