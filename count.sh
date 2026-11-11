#!/bin/bash
ssh himtenduh 'cd ~/RJ/FutureMe/app/build/test-results/testDebugUnitTest && python3 - <<PY
import glob,re
t=f=e=s=0
for x in sorted(glob.glob("*.xml")):
    d=open(x).read(); m=re.search(r"tests=\"(\d+)\" skipped=\"(\d+)\" failures=\"(\d+)\" errors=\"(\d+)\"",d)
    t+=int(m[1]); s+=int(m[2]); f+=int(m[3]); e+=int(m[4])
print("tests",t,"skipped",s,"failures",f,"errors",e)
PY'
