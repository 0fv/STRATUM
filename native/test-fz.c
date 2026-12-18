// Offline validation: pair of equivalent FITS images, 16-bit Rice with a null primary HDU.
#include "fitsio.h"
#include <stdint.h>
#include <stdio.h>
#include <string.h>
int main(int argc, char **argv) {
    if (argc != 3) return 1;
    int status = 0;
    long axes[] = {4097, 3011};
    unsigned short row[4097];
    fitsfile *f[2]={0};
    fits_create_file(&f[0],argv[1],&status);
    fits_create_file(&f[1],argv[2],&status);
    fits_set_compression_type(f[1],RICE_1,&status);
    for (int i=0;i<2;i++) fits_create_img(f[i],USHORT_IMG,2,axes,&status);
    uint32_t x=17;
    for (long y=0;y<axes[1]&&!status;y++) {
        for (int k=0;k<4097;k++){
            x=x*1664525U+1013904223U;
            row[k]=(x>>24)+y*2;
        }
        row[y%4097]=65535;
        for(int i=0;i<2;i++)fits_write_img(f[i],TUSHORT,y*4097+1,4097,row,&status);
    }
    for(int i=0;i<2;i++)fits_close_file(f[i],&status);
    for(int i=0;i<2;i++)fits_open_file(&f[i],argv[i+1],READONLY,&status);
    fits_movabs_hdu(f[1],2,NULL,&status);
    unsigned short copy[4097];
    for (long y=0;y<axes[1]&&!status;y++) {
        for(int i=0;i<2;i++)fits_read_img(f[i],TUSHORT,y*4097+1,4097,NULL,i?copy:row,NULL,&status);
        if (!status && memcmp(row,copy,sizeof(row)))return 2;
    }
    for(int i=0;i<2;i++)fits_close_file(f[i],&status);
    if(status)fits_report_error(stderr,status);
    else puts("Rice: all 4097 x 3011 unsigned pixels verified");
    return status!=0;
}
