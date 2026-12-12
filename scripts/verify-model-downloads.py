"""Fail the release build if permanent model URLs cannot serve exact ranges."""
import sys,urllib.request
base=sys.argv[1].rstrip('/')
for name,size in [('Q4_0',1224767168),('Q4_K_M',1296676544),('Q8_0',1944319680)]:
    url=base+'/Terminus-1-'+name+'.gguf'
    with urllib.request.urlopen(urllib.request.Request(url,headers={'Range':'bytes=0-3'}),timeout=60) as response:
        if response.status!=206 or response.read()!=b'GGUF' or response.headers.get('Content-Range')!=f'bytes 0-3/{size}':
            raise SystemExit('Range/size/GGUF verification failed: '+name)
    print('Verified permanent range download:',name,size)
