"""Rebuild the three independent offline layers from Stellarium, AT-HYG and KStars."""
import csv
import gzip
from pathlib import Path
import struct
import sys

DATA = Path(__file__).resolve().parent / 'fixtures/constellations'
OUTPUT = Path('app/src/main/assets')
# HIP identifiers of three multiple systems absent from AT-HYG. Use the
# corresponding AT-HYG component for the purpose of drawing a chart line.
SYSTEMS = {55203: 1175645, 78727: 1578146, 115125: 2498777}


def lines(path):
    for line in path.read_text().splitlines():
        parts = line.partition('#')[0].split()
        if not parts:
            continue
        if len(parts) != 2 + int(parts[1]) * 2:
            raise ValueError(line)
        stars = iter(map(int, parts[2:]))
        yield from zip(stars, stars)


def positions(directory, wanted):
    result = {}
    systems = {i: hip for hip, i in SYSTEMS.items()}
    for volume in (1, 2):
        with gzip.open(directory / f'athyg_v32-{volume}.csv.gz', 'rt', newline='') as stream:
            rows = csv.reader(stream)
            if volume == 1:
                header = next(rows)
                if [header[i] for i in (0, 4, 12, 13, 20)] != ['id', 'hip', 'ra', 'dec', 'mag']:
                    raise ValueError('Unexpected AT-HYG columns')
            for row in rows:
                hip = int(row[4]) if row[4] else None
                if hip not in wanted:
                    hip = systems.get(int(row[0]))
                if hip in wanted:
                    point = (float(row[20] or 99), int(row[0]), float(row[12])*15, float(row[13]))
                    if hip not in result or point < result[hip]:
                        result[hip] = point
    if wanted.difference(result):
        raise ValueError(sorted(wanted.difference(result)))
    return {hip: row[2:] for hip, row in result.items()}


def boundaries():
    last = None
    for line in (DATA/'cbounds.dat').read_text().splitlines():
        if line.startswith(':'):
            last = None
        elif line and not line.startswith('#'):
            a, d, flag = line.split()
            point = (float(a)*15 % 360, float(d)) if int(flag) else None
            if last and point and last != point:
                yield last, point
            last = point


def write(name, pairs):
    data = bytearray()
    for a, b in pairs:
        if not all(0 <= x < 360 and -90 <= y <= 90 for x, y in [a, b]):
            raise ValueError((a, b))
        data.extend(struct.pack('>ffff', *a, *b))
    (OUTPUT / (name + '.bin')).write_bytes(data)
    print(name, len(data) // 16)


if __name__ == '__main__':
    layers = {k: list(lines(DATA/f'{v}.fab')) for k, v in [('western','modern'), ('chinese','chinese')]}
    points = positions(Path(sys.argv[1]), {i for edges in layers.values() for pair in edges for i in pair})
    write('bounds', boundaries())
    for name, edges in layers.items():
        write(name, ((points[a], points[b]) for a, b in edges))
