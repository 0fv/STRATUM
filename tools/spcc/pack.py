"""Regenerate the offline response grid from the unmodified upstream GPLv3 archive."""
from pathlib import Path
import bisect, gzip, json, math, zipfile

here = Path(__file__).resolve().parent
archive = zipfile.ZipFile(here / 'siril-spcc-304efb29.zip')
assert archive.comment == b'304efb29396e0aaf7a38adb10ef01fc8b236e70d'

def samples(record):
    # Piecewise cubic Hermite interpolation with Akima slope weights.
    factor = {'nm': 1, 'angstrom': .1}[record['wavelength']['units']]
    pairs = sorted(dict(zip(record['wavelength']['value'],record['values']['value'])).items())
    x = [p[0]*factor for p in pairs]
    y = [p[1]/record['values']['range'] for p in pairs]
    slopes = [(v-u)/(b-a) for a,b,u,v in zip(x,x[1:],y,y[1:])]
    s = [3*slopes[0]-2*slopes[1],2*slopes[0]-slopes[1]] + slopes + [2*slopes[-1]-slopes[-2],3*slopes[-1]-2*slopes[-2]]
    tangent = []
    for i in range(len(x)):
        a,b,c,d = s[i:i+4]
        w,v = abs(d-c),abs(b-a)
        tangent.append((b*w+c*v)/(w+v) if w+v else (b+c)*.5)
    for wavelength in range(336,1021,2):
        if wavelength<x[0] or wavelength>x[-1]:
            yield '0'
            continue
        i = min(len(x)-2,bisect.bisect_right(x,wavelength)-1)
        h = x[i+1]-x[i]
        t = (wavelength-x[i])/h
        value = (1-t)**2*((1+2*t)*y[i]+t*h*tangent[i])+t*t*((3-2*t)*y[i+1]+(t-1)*h*tangent[i+1])
        assert math.isfinite(value)
        yield format(max(0,value),'.8g')

rows = []
for path in sorted(archive.namelist()):
    if not path.endswith('.json'):continue
    records=json.loads(archive.read(path))
    if not isinstance(records,list):continue
    for record in records:
        key = 'model' if record['type']=='OSC_SENSOR' else 'name'
        name = record[key].strip()
        rows.append('\t'.join([record['type'],name,record.get('channel','ALL'),*samples(record)]))
assert len(rows)==409
target=here.parents[1] / 'app/src/main/assets/spcc.bin'
with gzip.GzipFile(filename=target,mode='wb',mtime=0) as out:
    out.write(('\n'.join(rows)+'\n').encode())
print(len(rows),target.stat().st_size)
