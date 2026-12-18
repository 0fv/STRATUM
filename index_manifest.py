"""Regenerate the offline download catalog from Astrometry.net directory listings."""
import re,sys,urllib.request,pathlib
root=pathlib.Path('app/src/main/assets/indexes.tsv')
def read(series,file):
 if len(sys.argv)>1:return pathlib.Path(sys.argv[1],series+('.md5' if file else '.html')).read_text()
 with urllib.request.urlopen('https://data.astrometry.net/'+series+'/'+file,timeout=45) as f:return f.read().decode()
rows=[]
for series in ('4100','4200'):
 hashes={file:digest for digest,file in re.findall(r'([a-f0-9]{32})\s+\*?(index-[\d-]+\.fits)',read(series,'md5sums.txt'))}
 for name,size in re.findall(r'href="(index-\d+(?:-\d+)?\.fits)".*? (\d+)\s*$',read(series,''),re.M):
  if series=='4200' and int(name[6:10])>4206:continue
  rows.append(f'{name}\t{size}\t{hashes[name]}\n')
assert len(rows)==277,len(rows)
root.write_text(''.join(rows))
