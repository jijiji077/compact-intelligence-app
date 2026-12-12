"""Check the APK includes the new logo, three presets and native CPU runtime."""
import hashlib,sys,zipfile
from pathlib import Path
with zipfile.ZipFile(sys.argv[1]) as z:
    names=z.namelist()
    if 'lib/arm64-v8a/libcompact_llm.so' not in names:raise SystemExit('Missing native runtime')
    for backend in ['android_armv8.0_1','android_armv8.2_1','android_armv8.2_2','android_armv8.6_1','android_armv9.0_1','android_armv9.2_1','android_armv9.2_2']:
        if f'lib/arm64-v8a/libggml-cpu-{backend}.so' not in names:raise SystemExit('Missing CPU backend '+backend)
    logo=z.read('assets/public/logo.png')
    if hashlib.sha256(logo).digest()!=hashlib.sha256(Path('public/logo.png').read_bytes()).digest():raise SystemExit('Wrong app logo')
    js=b'\n'.join(z.read(n) for n in names if n.startswith('assets/public/assets/') and n.endswith('.js'))
    for item in [b'900899e5cdd8',b'Terminus-1-Q4_0.gguf',b'Terminus-1-Q4_K_M.gguf',b'Terminus-1-Q8_0.gguf']:
        if item not in js:raise SystemExit('Missing model preset '+repr(item))
    if b'X-Amz-Signature=' in js or b'opd-dense-v16-q4_0.gguf' in js:raise SystemExit('Stale expiring model link in APK')
print('APK branding, all quantizations and native CPU backends verified.')
