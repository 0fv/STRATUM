"""Regenerate SGP4 and the JPL sample from the catalogues/ supplement."""
import pathlib,sys,json,math
repo=pathlib.Path(sys.argv[1])/'kstars'
data=repo/'data'
source=(repo/'skyobjects/satellite.cpp').read_text()
header=(repo/'skyobjects/satellite.h').read_text()
part=lambda a,b:source[source.index(a):source.index(b,source.index(a))]
init=part('void Satellite::init()','int Satellite::updatePos()')
sgp=part('int Satellite::sgp4(double tsince)','    // Observer ECI position')
sgp='\n'.join(s for s in sgp.splitlines() if not any(t in s for t in ['qDebug()', 'qCDebug(', 'KStarsData *data','jul_utc = data->']))
fields=header[header.index('double m_epoch_year'):header.index('char method;')+12]
result=part('/*','#include "satellite.h"')+"""
// Adapted from KStars d7eeb80, skyobjects/satellite.cpp and satellite.h.
// JNI replaces Qt parsing and observation. Returns TEME positions in km.
#include <jni.h>
#include <cmath>
namespace {
"""+part('// Define some constants','namespace')+"""
struct Satellite {
    double xyz[3]={};
    void init();
    int sgp4(double tsince);
"""+fields+"\n};\n"+init+sgp+"""
    xyz[0]=sat_posx;xyz[1]=sat_posy;xyz[2]=sat_posz;
    return 0;
}
}
extern "C" JNIEXPORT jdoubleArray JNICALL Java_sky_stratum_Native_teme(JNIEnv *e,jobject,jdoubleArray el,jdouble now) {
    if(e->GetArrayLength(el)!=8 || !std::isfinite(now))return nullptr;
    double v[8];
    e->GetDoubleArrayRegion(el,0,8,v);
    for(double x:v)if(!std::isfinite(x))return nullptr;
    if(std::abs(now-v[0])>366 || std::abs(v[1])>10 || v[4]<0 || v[4]>=1 || v[7]<.05 || v[7]>18)return nullptr;
    Satellite s{};
    s.m_tle_jd=v[0];s.m_bstar=v[1];s.m_inclination=v[2]*DEG2RAD;
    s.m_ra=v[3]*DEG2RAD;s.m_eccentricity=v[4];s.m_arg_perigee=v[5]*DEG2RAD;
    s.m_mean_anomaly=v[6]*DEG2RAD;s.m_mean_motion=v[7]*TWOPI/MINPD;
    s.init();
    if(s.sgp4((now-v[0])*MINPD))return nullptr;
    for(double x:s.xyz)if(!std::isfinite(x))return nullptr;
    auto out=e->NewDoubleArray(3);
    if(out)e->SetDoubleArrayRegion(out,0,3,s.xyz);
    return out;
}
"""
pathlib.Path('native/satellite.cpp').write_text(result)
rows=[]
aliases = {'C/2025 N1 (ATLAS)': '3I/ATLAS', 'C/2019 Q4 (Borisov)': '2I/Borisov',
           "'Oumuamua (A/2017 U1)": "1I/'Oumuamua"}
for filename in ('full.json', 'hyper.json'):
    table=json.loads((repo.parent/'jpl'/filename).read_text())
    if (table['fields'] != ['full_name','epoch','q','e','i','w','om','tp']
            or int(table['count']) != len(table['data'])
            or not table['signature']['source'].startswith('NASA/JPL SBDB')):
        raise ValueError(filename)
    for name,*values in table['data']:
        name=name.strip()
        if name in aliases:
            name=aliases[name]+' · '+name
        if not name or len(values)!=7 or not all(math.isfinite(float(x)) for x in values):
            raise ValueError(name)
        rows.append([name,*values])
print('JPL comets and hyperbolic asteroids',len(rows))
new_names={r[0] for r in rows}
for a in json.load(open(data/'asteroids.dat'))['data']:
    try:
        if a[0].strip() in new_names:
            continue  # Prefer the newer JPL query over the archived asteroid elements.
        epoch=float(a[9])+2400000.5
        tp=epoch-math.radians(float(a[16]))*abs(float(a[11]))**1.5/.01720209895
        rows.append([a[0].strip(),epoch,float(a[12]),float(a[10]),float(a[13]),float(a[15]),float(a[14]),tp])
    except (ValueError,TypeError):pass
print('Total',len(rows))
with open('app/src/main/assets/orbits.tsv','w') as out:
    for r in rows:out.write('\t'.join(map(str,r))+'\n')
