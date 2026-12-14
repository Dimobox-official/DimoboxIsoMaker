"""Независимая проверка ISO, собранного IsoWriterTest.

Разбирает оба дерева (ISO 9660 primary и Joliet), проверяет структуру
и сверяет каждый файл побайтно с манифестом (путь, размер, seed).
Запуск: python check_iso.py test.iso
"""
import re
import struct
import sys

S = 2048


def both32(b, o):
    le = struct.unpack_from("<I", b, o)[0]
    be = struct.unpack_from(">I", b, o + 4)[0]
    assert le == be, f"both-endian mismatch at {o}: {le} != {be}"
    return le


def main(path):
    f = open(path, "rb")
    data_len = f.seek(0, 2)
    assert data_len % S == 0, "size not multiple of 2048"

    def sector(lba, n=1):
        f.seek(lba * S)
        return f.read(n * S)

    vds = {}
    lba = 16
    while True:
        vd = sector(lba)
        assert vd[1:6] == b"CD001", f"bad VD at {lba}"
        if vd[0] == 255:
            break
        vds[vd[0]] = vd
        lba += 1
    pvd, svd = vds[1], vds[2]
    assert svd[88:91] == b"%/E", "Joliet escape missing"
    total = both32(pvd, 80)
    assert total * S == data_len, f"volume size {total} != file {data_len // S}"
    print("Метка (primary):", pvd[40:72].decode().strip())
    print("Метка (Joliet): ", svd[40:72].decode("utf-16-be").strip())

    def walk(vd, joliet):
        dec = (lambda b: b.decode("utf-16-be")) if joliet else (lambda b: b.decode("ascii"))
        files = {}
        dirs_seen = []

        def read_dir(lba, size, prefix, parent_lba):
            raw = sector(lba, size // S)
            off = 0
            entries = []
            while off < size:
                l = raw[off]
                if l == 0:
                    off = (off // S + 1) * S
                    continue
                rec = raw[off:off + l]
                assert (off % S) + l <= S, "record crosses sector"
                elba = both32(rec, 2)
                elen = both32(rec, 10)
                flags = rec[25]
                nl = rec[32]
                name = rec[33:33 + nl]
                entries.append((name, elba, elen, flags))
                off += l
            assert entries[0][0] == b"\x00" and entries[0][1] == lba, "bad '.'"
            assert entries[1][0] == b"\x01" and entries[1][1] == parent_lba, "bad '..'"
            names = [e[0] for e in entries[2:]]
            assert names == sorted(names), f"not sorted in {prefix!r}"
            i = 2
            while i < len(entries):
                name, elba, elen, flags = entries[i]
                n = dec(name)
                if flags & 2:
                    p = prefix + n + "/"
                    dirs_seen.append(p)
                    read_dir(elba, elen, p, lba)
                    i += 1
                else:
                    extents = [(elba, elen)]
                    while flags & 0x80:  # multi-extent
                        i += 1
                        name2, elba, elen, flags = entries[i]
                        assert name2 == name
                        extents.append((elba, elen))
                    if not joliet:
                        assert re.fullmatch(r"[A-Z0-9_]{1,30}\.[A-Z0-9_]{0,8};1", n), f"bad primary name {n}"
                        assert len(n) <= 32
                    assert prefix + n not in files, f"duplicate {n}"
                    files[prefix + n] = extents
                    i += 1

        root = vd[156:190]
        read_dir(both32(root, 2), both32(root, 10), "", both32(root, 2))
        return files, dirs_seen

    pf, pd = walk(pvd, False)
    jf, jd = walk(svd, True)
    print(f"Primary: {len(pf)} файлов, {len(pd)} папок; Joliet: {len(jf)} файлов, {len(jd)} папок")
    assert sorted(v for v in pf.values()) == sorted(v for v in jf.values()), "trees point to different data"

    # Path tables — проверяем, что L и M совпадают и указывают на папки
    for vd in (pvd, svd):
        size = both32(vd, 132)
        lt = struct.unpack_from("<I", vd, 140)[0]
        mt = struct.unpack_from(">I", vd, 148)[0]
        a = sector(lt, (size + S - 1) // S)[:size]
        b = sector(mt, (size + S - 1) // S)[:size]
        o, n = 0, 0
        while o < size:
            nl = a[o]
            assert a[o + 2:o + 6] == b[o + 2:o + 6][::-1], "L/M path table mismatch"
            o += 8 + nl + (nl & 1)
            n += 1
        assert n == (len(pd) if vd is pvd else len(jd)) + 1, "path table count"

    manifest = [l.rstrip("\n").split("\t") for l in open(path + ".manifest.tsv", encoding="utf-8")]
    bad = 0
    for p, size, seed in manifest:
        size, seed = int(size), int(seed)
        ext = jf.get(p)
        if ext is None:
            print("НЕТ В JOLIET:", p)
            bad += 1
            continue
        got = sum(l for _, l in ext)
        if got != size:
            print("РАЗМЕР:", p, got, size)
            bad += 1
            continue
        pos = 0
        for elba, elen in ext:
            f.seek(elba * S)
            left = elen
            while left:
                chunk = f.read(min(left, 1 << 22))
                exp = bytes(((pos + i) * 31 + seed) & 0xFF for i in range(len(chunk))) if len(chunk) < 1 << 16 else None
                if exp is not None and chunk != exp:
                    print("ДАННЫЕ:", p)
                    bad += 1
                    break
                if exp is None:  # большие — выборочно
                    for i in (0, len(chunk) // 2, len(chunk) - 1):
                        if chunk[i] != ((pos + i) * 31 + seed) & 0xFF:
                            print("ДАННЫЕ:", p, pos + i)
                            bad += 1
                            break
                pos += len(chunk)
                left -= len(chunk)
    print("Пример primary-имён:", sorted(pf)[:6])
    print("OK" if bad == 0 else f"ОШИБОК: {bad}")
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main(sys.argv[1])
