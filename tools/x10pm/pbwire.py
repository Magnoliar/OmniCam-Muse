"""Minimal protobuf wire-format walker for byte-level edits (no re-serialisation of untouched data)."""


def varint(b: bytes, i: int):
    v = s = 0
    while True:
        c = b[i]; i += 1
        v |= (c & 0x7F) << s; s += 7
        if c < 0x80:
            return v, i


def enc_varint(v: int) -> bytes:
    out = bytearray()
    while True:
        c = v & 0x7F; v >>= 7
        if v:
            out.append(c | 0x80)
        else:
            out.append(c)
            return bytes(out)


def fields(b: bytes, start: int = 0, end: int | None = None):
    """Yield (field number, wire type, record start, payload start, record end); payload is the value bytes
    (length-delimited contents for wire type 2)."""
    i = start
    end = len(b) if end is None else end
    while i < end:
        rs = i
        tag, i = varint(b, i)
        fn, wt = tag >> 3, tag & 7
        if wt == 0:
            _, j = varint(b, i); ps = i
        elif wt == 2:
            n, ps = varint(b, i); j = ps + n
        elif wt == 5:
            ps = i; j = i + 4
        elif wt == 1:
            ps = i; j = i + 8
        else:
            raise ValueError(f"wire type {wt} at {rs}")
        if j > end:
            raise ValueError("truncated record")
        yield fn, wt, rs, ps, j
        i = j


def ld(fn: int, payload: bytes) -> bytes:
    """Length-delimited record."""
    return enc_varint(fn << 3 | 2) + enc_varint(len(payload)) + payload


def vi(fn: int, value: int) -> bytes:
    return enc_varint(fn << 3) + enc_varint(value) if value else b""
