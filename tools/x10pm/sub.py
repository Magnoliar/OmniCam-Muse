"""sub.py <file> <old> <new> [count]: exact replace, preserving line endings (CRLF files stay CRLF). old/new use \\n; converted to the file's EOL."""
import sys
p, old, new = sys.argv[1], sys.argv[2], sys.argv[3]
b = open(p, 'rb').read().decode('utf-8'); crlf = '\r\n' in b
if crlf: old, new = old.replace('\n', '\r\n'), new.replace('\n', '\r\n')
n = b.count(old); want = int(sys.argv[4]) if len(sys.argv) > 4 else 1
if n != want: sys.exit(f'{p}: {n} matches, expected {want}')
open(p, 'wb').write(b.replace(old, new).encode('utf-8')); print('ok', p)
