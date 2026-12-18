"""python3 catalog.py PATH/TO/kstars/kstars/data"""
from pathlib import Path
import sqlite3,sys,struct
root=Path(sys.argv[1])
assets=Path('app/src/main/assets')
db=sqlite3.connect(f'file:{root}/OpenNGC.kscat?mode=ro',uri=True)
with (assets/'sky.tsv').open('w') as f, (assets/'stars.bin').open('wb') as b:
 for n,alias,i,r,d,kind,mag in db.execute('select name,long_name,catalog_identifier,ra,dec,type,magnitude from cat order by magnitude is null,magnitude'):
  print(n,r,d,(alias or '')+' '+(i or ''),kind,'' if mag is None else mag,sep='\t',file=f)
 for line in (root/'stars.dat').read_text(errors='replace').splitlines():
  if not line[:2].isdigit():continue
  r=(int(line[:2])+int(line[2:4])/60+float(line[4:9])/3600)*15
  d=(int(line[11:13])+int(line[13:15])/60+float(line[15:19])/3600)*(-1 if line[10]=='-' else 1)
  b.write(struct.pack('>ff',r,d))
  names=line.split(',')
  if len(names)>2 and names[2].strip(): print(names[2].strip(),r,d,names[1].strip(),0,float(line[46:51]),sep='\t',file=f)
