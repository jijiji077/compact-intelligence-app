#!/usr/bin/env bash
# CPU-only Ubuntu 24.04 build environment; invoke as root on the approved VM.
set -Eeuo pipefail
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq openjdk-21-jdk-headless build-essential git curl unzip zip rsync python3-venv ninja-build ca-certificates
install -d -o ubuntu -g ubuntu /home/ubuntu/tools /home/ubuntu/android-sdk
sudo -u ubuntu bash <<'USER_SETUP'
set -Eeuo pipefail
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export ANDROID_HOME=/home/ubuntu/android-sdk
export PATH="$JAVA_HOME/bin:$PATH"
cd /home/ubuntu/tools
python3 - <<'PY'
import urllib.request,hashlib,tarfile,json
from pathlib import Path
base='https://nodejs.org/dist/latest-v24.x/'
checks=urllib.request.urlopen(base+'SHASUMS256.txt',timeout=60).read().decode()
sha,name=next(line.split() for line in checks.splitlines() if line.endswith('linux-x64.tar.xz'))
path=Path(name)
with urllib.request.urlopen(base+name,timeout=120) as src,path.open('wb') as out:
    import shutil;shutil.copyfileobj(src,out)
if hashlib.sha256(path.read_bytes()).hexdigest()!=sha:raise SystemExit('Node checksum mismatch')
with tarfile.open(path) as archive:archive.extractall(filter='data')
node=Path('node')
if not node.exists():node.symlink_to(name.removesuffix('.tar.xz'))
print('Verified Node distribution',name)
PY
python3 - <<'PY'
from pathlib import Path
import urllib.request,xml.etree.ElementTree as ET,hashlib,zipfile,tempfile,shutil
root=ET.fromstring(urllib.request.urlopen('https://dl.google.com/android/repository/repository2-1.xml',timeout=60).read())
choices=[]
for p in root.findall('.//remotePackage'):
    if not p.attrib.get('path','').startswith('cmdline-tools;'):continue
    channel=p.find('channelRef')
    if channel is not None and channel.attrib.get('ref')!='channel-0':continue
    for a in p.findall('./archives/archive'):
        if a.findtext('host-os')!='linux':continue
        complete=a.find('complete')
        if complete is None:continue
        rev=tuple(int(p.findtext('revision/'+k) or 0) for k in ['major','minor','micro'])
        choices.append((rev,p.attrib['path'],complete.findtext('url'),complete.findtext('checksum')))
_,package,url,sha=max(choices)
path=Path('/home/ubuntu/tools/android-commandline.zip')
with urllib.request.urlopen('https://dl.google.com/android/repository/'+url,timeout=120) as src,path.open('wb') as out:shutil.copyfileobj(src,out)
if hashlib.sha1(path.read_bytes()).hexdigest()!=sha:raise SystemExit('Android tools checksum mismatch')
with tempfile.TemporaryDirectory() as folder:
    with zipfile.ZipFile(path) as archive:archive.extractall(folder)
    dest=Path('/home/ubuntu/android-sdk/cmdline-tools/latest')
    if not dest.exists():dest.parent.mkdir(exist_ok=True);shutil.move(str(Path(folder)/'cmdline-tools'),dest)
    for executable in (dest/'bin').iterdir():executable.chmod(0o755)
print('Verified Android command-line package',package)
PY
SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
(set +o pipefail; yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/home/ubuntu/tools/sdk-licenses.log)
"$SDKMANAGER" --sdk_root="$ANDROID_HOME" --install 'platform-tools' 'platforms;android-36' 'build-tools;36.0.0' 'ndk;29.0.14206865' 'cmake;4.1.2'
touch /home/ubuntu/tools/BOOTSTRAP_COMPLETE
USER_SETUP
