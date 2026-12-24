"""Reads what a 64-bit ELF, PE or Mach-O library exports and needs, without outside tools: they differ on every system."""
import struct


def _string(data, at):
    return data[at:data.index(b"\0", at)].decode()


def read(path):
    """Returns {"exports": set of names, "needs": set of libraries, "versions": set of required symbol versions, "imports": set of names}."""
    data = path.read_bytes()
    if data[:4] == b"\x7fELF":
        return _elf(data)
    if data[:2] == b"MZ":
        return _pe(data)
    if data[:4] == b"\xcf\xfa\xed\xfe":
        return _macho(data)
    raise ValueError("%s: unknown file format" % path)


def _elf(data):
    count, = struct.unpack_from("<H", data, 60)
    table, = struct.unpack_from("<Q", data, 40)
    sections = [struct.unpack_from("<IIQQQQIIQQ", data, table + 64 * i) for i in range(count)]
    out = {"exports": set(), "imports": set(), "needs": set(), "versions": set()}
    for _, kind, _, _, offset, size, link, info, _, _ in sections:
        if kind not in (6, 11, 0x6FFFFFFE):
            continue
        strings = sections[link][4]
        if kind == 11:  # .dynsym
            for at in range(offset + 24, offset + size, 24):
                name, bind, _, section = struct.unpack_from("<IBBH", data, at)
                if bind >> 4:  # not local
                    out["exports" if section else "imports"].add(_string(data, strings + name))
        elif kind == 6:  # .dynamic
            for at in range(offset, offset + size, 16):
                tag, value = struct.unpack_from("<QQ", data, at)
                if tag == 1:
                    out["needs"].add(_string(data, strings + value))
        else:  # .gnu.version_r
            at = offset
            for _ in range(info):
                _, versions, _, first, following = struct.unpack_from("<HHIII", data, at)
                version = at + first
                for _ in range(versions):
                    _, _, _, name, step = struct.unpack_from("<IHHII", data, version)
                    out["versions"].add(_string(data, strings + name))
                    version += step
                at += following
    return out


def _pe(data):
    header, = struct.unpack_from("<I", data, 60)
    count, optional = struct.unpack_from("<H12xH", data, header + 6)
    start = header + 24
    sections = [struct.unpack_from("<8xIIII", data, start + optional + 40 * i) for i in range(count)]

    def at(rva):
        for size, address, raw, offset in sections:
            if address <= rva < address + max(size, raw):
                return offset + rva - address
        raise ValueError("address outside of all sections")

    exports, _, imports, _ = struct.unpack_from("<IIII", data, start + 112)
    out = {"exports": set(), "imports": set(), "needs": set(), "versions": set()}
    if exports:
        names, = struct.unpack_from("<I", data, at(exports) + 24)
        table, = struct.unpack_from("<I", data, at(exports) + 32)
        out["exports"] = {_string(data, at(struct.unpack_from("<I", data, at(table) + 4 * i)[0])) for i in range(names)}
    entry = at(imports) if imports else None
    while entry is not None:
        lookup, _, _, name, _ = struct.unpack_from("<IIIII", data, entry)
        if not name:
            break
        out["needs"].add(_string(data, at(name)))
        item = at(lookup)
        while struct.unpack_from("<Q", data, item)[0]:
            value, = struct.unpack_from("<Q", data, item)
            if not value >> 63:
                out["imports"].add(_string(data, at(value & 0x7FFFFFFF) + 2))
            item += 8
        entry += 20
    return out


def _macho(data):
    count, = struct.unpack_from("<I", data, 16)
    out = {"exports": set(), "imports": set(), "needs": set(), "versions": set()}
    at = 32
    for _ in range(count):
        command, size = struct.unpack_from("<II", data, at)
        if command in (0xC, 0x80000018, 0x8000001F):  # LC_LOAD_DYLIB, weak, re-export
            out["needs"].add(_string(data, at + struct.unpack_from("<I", data, at + 8)[0]))
        elif command == 0x32:  # LC_BUILD_VERSION
            minimum, = struct.unpack_from("<I", data, at + 12)
            out["versions"].add("macOS %d.%d" % (minimum >> 16, minimum >> 8 & 255))
        elif command == 0x1D:  # LC_CODE_SIGNATURE
            out["versions"].add("signed")
        elif command == 2:  # LC_SYMTAB
            symbols, number, strings, _ = struct.unpack_from("<IIII", data, at + 8)
            for i in range(number):
                name, kind = struct.unpack_from("<IB", data, symbols + 16 * i)
                if kind & 0xEF == 1:  # external and undefined
                    out["imports"].add(_string(data, strings + name)[1:])  # without the leading _
        elif command in (0x22, 0x80000022):  # LC_DYLD_INFO
            out["exports"] |= _trie(data, *struct.unpack_from("<II", data, at + 40))
        elif command == 0x80000033:  # LC_DYLD_EXPORTS_TRIE
            out["exports"] |= _trie(data, *struct.unpack_from("<II", data, at + 8))
        at += size
    return out


def _trie(data, start, size):
    """What the dynamic linker can find. The symbol table also lists names that are private to the library."""

    def number(at):
        value = shift = 0
        while True:
            value |= (data[at] & 127) << shift
            shift += 7
            at += 1
            if data[at - 1] < 128:
                return value, at

    names = set()
    todo = [(0, b"")] if size else []
    while todo:
        node, prefix = todo.pop()
        length, at = number(start + node)
        if length:
            names.add(prefix.decode()[1:])  # without the leading _
        at += length
        children = data[at]
        at += 1
        for _ in range(children):
            end = data.index(b"\0", at)
            child, following = number(end + 1)
            todo.append((child, prefix + data[at:end]))
            at = following
    return names
