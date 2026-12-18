"""Generate a deterministic synthetic M31 field, using only the bundled AT-HYG index.

The FITS data is adapted from AT-HYG 3.2 (David Nash / Astronexus), CC BY-SA 4.0.
See NOTICE.md for catalogue attribution. The PSF and noise model are artificial.
"""
import argparse
from array import array
import hashlib
import math
from pathlib import Path
import struct
import sys

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
OUTPUTS = (ROOT / 'fixtures/M31.fits', ASSETS / 'practice.fits',
           ROOT / 'app/src/androidTest/assets/field.fits')
W, H, SCALE = 1280, 1024, 5.3638
RA, DEC = 10.84291, 41.26710


def project():
    """Gnomonic projection of the four neighbouring five-degree tiles."""
    data = (ASSETS / 'guide.bin').read_bytes()
    sizes = struct.unpack_from('>2592I', data)
    base = len(sizes) * 4
    dec = math.radians(DEC)
    pixels = math.degrees(1) * 3600 / SCALE
    for i, size in enumerate(sizes):
        if i // 72 in (25, 26) and i % 72 in (1, 2):
            for ra, de, mag in struct.iter_unpack('>ffB', data[base:base+size]):
                a, b = math.radians(ra-RA), math.radians(de)
                c = math.cos(a)*math.cos(b)
                z = math.sin(dec)*math.sin(b) + math.cos(dec)*c
                x = (W-1)/2 - pixels * math.sin(a)*math.cos(b) / z
                y = (H-1)/2 - pixels * (math.cos(dec)*math.sin(b)-math.sin(dec)*c) / z
                if 10 <= x < W-10 and 10 <= y < H-10:
                    yield x, y, mag/10-2
        base += size


def generate():
    fields = dict(SIMPLE='T', BITPIX=16, NAXIS=2, NAXIS1=W, NAXIS2=H,
                  BZERO=32768, BSCALE=1, ROWORDER="'TOP-DOWN'",
                  INSTRUME="'STRATUM Simulator'", TELESCOP="'Synthetic 200mm'",
                  EXPTIME=2.0, XPIXSZ=5.2, YPIXSZ=5.2, XBINNING=1, YBINNING=1,
                  FRAME="'Light'", IMAGETYP="'Light Frame'", FILTER="'Red'",
                  FOCALLEN=200.0, SCALE=SCALE, GAIN=90, OBJECT="'M31 field'",
                  RA=RA, DEC=DEC, OBJCTRA="'00 43 22.30'", OBJCTDEC="'+41 16 01.56'",
                  EQUINOX=2000.0, **{'DATE-OBS': "'2000-01-01T12:00:00'"})
    cards = [f'{k:8}= ' + (v.ljust(20) if str(v).startswith("'") else str(v).rjust(20))
             for k, v in fields.items()]
    cards += ['COMMENT Synthetic stars and noise. No observation. Date is simulated.',
              'COMMENT Positions and magnitudes adapted from AT-HYG 3.2 by David Nash.',
              'COMMENT https://github.com/astronexus/ATHYG-Database',
              'COMMENT CC BY-SA 4.0 https://creativecommons.org/licenses/by-sa/4.0/',
              'COMMENT See assets/notices/AT-HYG-ACKNOWLEDGMENTS.txt and NOTICE.md.', 'END']
    header = ''.join(c.ljust(80) for c in cards).encode('ascii')
    # Fixed integer generator for the pedestal and read noise, independent of OS RNG.
    rng = 0x4d3130
    image = array('i')
    for _ in range(W*H):
        rng = (1664525*rng + 1013904223) & 0xffffffff
        image.append(960 + (rng >> 27) + ((rng >> 17) & 31) + ((rng >> 7) & 31))
    stars = list(project())
    if len(stars) < 90:
        raise ValueError('Too few stars for plate solving')
    for x, y, mag in stars:
        peak = min(50000, 2200 * 10**(-.35*(mag-10)))
        for j in range(int(y)-8, int(y)+9):
            for i in range(int(x)-8, int(x)+9):
                image[j*W+i] += round(peak * math.exp(-((i-x)**2+(j-y)**2)/(2*1.55**2)))
    raw = array('h', (min(v, 65535)-32768 for v in image))
    if sys.byteorder == 'little':
        raw.byteswap()
    pixels = raw.tobytes()
    print('AT-HYG stars:', len(stars))
    return header + b' '*(-len(header) % 2880) + pixels + bytes(-len(pixels) % 2880)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--write', action='store_true', help='replace all three practice fixtures')
    write = parser.parse_args().write
    data = generate()
    for output in OUTPUTS:
        if write:
            output.write_bytes(data)
        if output.read_bytes() != data:
            raise SystemExit('Unexpected practice field: ' + str(output))
    print('Three identical practice FITS:', hashlib.sha256(data).hexdigest())


if __name__ == '__main__':
    main()
