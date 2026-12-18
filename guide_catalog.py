"""Build guide.bin from the two original AT-HYG 3.2 gzip streams (CC BY-SA 4.0)."""
import csv
import gzip
from pathlib import Path
import struct
import sys


def build(folder, output):
    # The second volume continues the first CSV without a header.
    tiles = [bytearray() for _ in range(36 * 72)]
    count = 0
    for part in (1, 2):
        with gzip.open(folder / f'athyg_v32-{part}.csv.gz', 'rt', encoding='utf-8', newline='') as f:
            rows = csv.reader(f)
            if part == 1:
                header = next(rows)
                if [header[i] for i in (0, 11, 12, 13, 20)] != ['id', 'proper', 'ra', 'dec', 'mag']:
                    raise ValueError('Unexpected AT-HYG schema')
            for row in rows:
                if row[11] == 'Sol' or not row[20]:
                    continue
                ra, dec, mag = float(row[12]) * 15 % 360, float(row[13]), float(row[20])
                if not (-90 <= dec <= 90 and -2 <= mag <= 23.5):
                    raise ValueError(row[0])
                tile = min(35, int((dec + 90) / 5)) * 72 + int(ra / 5)
                tiles[tile].extend(struct.pack('>ffB', ra, dec, round((mag + 2) * 10)))
                count += 1
    if count < 2500000 or not all(tiles):
        raise ValueError(f'Incomplete AT-HYG data: {count} stars')
    # Astro.reference sorts the selected stars by magnitude after filtering.
    with output.open('wb') as stream:
        for tile in tiles:
            stream.write(struct.pack('>I', len(tile)))
        stream.writelines(tiles)
    print(count, 'stars in', len(tiles), 'tiles')


if __name__ == '__main__':
    build(Path(sys.argv[1]), Path('app/src/main/assets/guide.bin'))
