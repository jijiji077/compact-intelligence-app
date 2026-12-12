"""Check the APK includes the new logo, three presets and native CPU runtime."""
import hashlib,sys,zipfile,struct
from pathlib import Path
with zipfile.ZipFile(sys.argv[1]) as z:
    names=z.namelist()
    if 'lib/arm64-v8a/libcompact_llm.so' not in names:raise SystemExit('Missing native runtime')
    for backend in ['android_armv8.0_1','android_armv8.2_1','android_armv8.2_2','android_armv8.6_1','android_armv9.0_1','android_armv9.2_1','android_armv9.2_2']:
        if f'lib/arm64-v8a/libggml-cpu-{backend}.so' not in names:raise SystemExit('Missing CPU backend '+backend)
    for name in names:
        if not (name.startswith('lib/arm64-v8a/') and name.endswith('.so')):continue
        elf=z.read(name)
        if elf[:6]!=b'\x7fELF\x02\x01' or struct.unpack_from('<H',elf,18)[0]!=183:
            raise SystemExit('Not a little-endian AArch64 library: '+name)
        phoff=struct.unpack_from('<Q',elf,32)[0]
        phsize,phnum=struct.unpack_from('<HH',elf,54)
        for index in range(phnum):
            fields=struct.unpack_from('<IIQQQQQQ',elf,phoff+index*phsize)
            if fields[0]==1 and (fields[7]<16384 or fields[2]%16384!=fields[3]%16384):
                raise SystemExit('Native library lacks 16 KB page compatibility: '+name)
    logo=z.read('assets/public/logo.png')
    if hashlib.sha256(logo).digest()!=hashlib.sha256(Path('public/logo.png').read_bytes()).digest():raise SystemExit('Wrong app logo')
    js=b'\n'.join(z.read(n) for n in names if n.startswith('assets/public/assets/') and n.endswith('.js'))
    for item in [b'900899e5cdd8',b'Terminus-1-Q4_0.gguf',b'Terminus-1-Q4_K_M.gguf',b'Terminus-1-Q8_0.gguf']:
        if item not in js:raise SystemExit('Missing model preset '+repr(item))
    if b'X-Amz-Signature=' in js or b'opd-dense-v16-q4_0.gguf' in js:raise SystemExit('Stale expiring model link in APK')
print('APK branding, quantizations, ARM64 backends and 16 KB ELF alignment verified.')
