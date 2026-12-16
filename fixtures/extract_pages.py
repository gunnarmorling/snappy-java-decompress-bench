#!/usr/bin/env python3
"""Dump the compressed page bodies of one column chunk (all row groups) of Parquet files.
Usage: extract_pages.py <column, or * for all> <outdir> <file>...  Writes <outdir>/<file>-<rg>-<n>-<kind>.snappy
and a manifest line per page: name kind encoding compressed uncompressed. No dependencies."""
import os, struct, sys

class R:
    def __init__(s, b, p=0): s.b, s.p = b, p
    def byte(s):
        v = s.b[s.p]; s.p += 1; return v
    def varint(s):
        r = sh = 0
        while True:
            x = s.byte(); r |= (x & 0x7f) << sh; sh += 7
            if not x & 0x80: return r
    def zz(s):
        v = s.varint(); return (v >> 1) ^ -(v & 1)
    def val(s, t):
        if t in (1, 2): return t == 1
        if t == 3: return struct.unpack('b', bytes([s.byte()]))[0]
        if t in (4, 5, 6): return s.zz()
        if t == 7: v = struct.unpack('<d', s.b[s.p:s.p+8])[0]; s.p += 8; return v
        if t == 8: n = s.varint(); v = bytes(s.b[s.p:s.p+n]); s.p += n; return v
        if t in (9, 10):
            h = s.byte(); n = h >> 4; et = h & 0xf
            if n == 15: n = s.varint()
            return [s.val(et) for _ in range(n)]
        if t == 11:
            n = s.varint()
            if n == 0: return {}
            kv = s.byte(); return {s.val(kv >> 4): s.val(kv & 0xf) for _ in range(n)}
        if t == 12: return s.struct()
        raise ValueError(t)
    def struct(s):
        out = {}; last = 0
        while True:
            h = s.byte()
            if h == 0: return out
            t = h & 0xf; d = h >> 4
            fid = last + d if d else s.zz()
            last = fid
            out[fid] = s.val(t)

def main():
    col, outdir, files = sys.argv[1], sys.argv[2], sys.argv[3:]
    os.makedirs(outdir, exist_ok=True)
    enc_names = {0: 'PLAIN', 2: 'PLAIN_DICTIONARY', 3: 'RLE', 8: 'RLE_DICTIONARY'}
    for f in files:
        data = open(f, 'rb').read()
        flen = struct.unpack('<I', data[-8:-4])[0]
        fmd = R(data, len(data) - 8 - flen).struct()
        base = os.path.basename(f).replace('.parquet', '')
        for rgi, rg in enumerate(fmd[4]):
            for cc in rg[1]:
                md = cc[3]
                cname = b'.'.join(md[3]).decode()
                if col != '*' and cname != col: continue
                start = md.get(11) or md[9]
                end = start + md[7]
                p = start; n = 0
                while p < end:
                    r = R(data, p); h = r.struct(); p = r.p
                    kind = {0: 'data', 2: 'dict', 3: 'datav2'}[h[1]]
                    enc = h[5][2] if 5 in h else (h[7][2] if 7 in h else h[8][4])
                    body = data[p:p + h[3]]; p += h[3]
                    name = f'{base}-{rgi}-{n}-{kind}.snappy' if col != '*' else f'{base}-{cname}-{rgi}-{n}-{kind}.snappy'
                    open(os.path.join(outdir, name), 'wb').write(body)
                    print(name, kind, enc_names.get(enc, enc), h[3], h[2], 'codec', md[4])
                    n += 1
main()
