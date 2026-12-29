#!/usr/bin/env python3
# Download pinned binary dependencies missing from git (connector pushes text only).
# Each file verified by sha256; mismatch aborts.
import hashlib, os, sys, urllib.request, zipfile, io
M="https://repo1.maven.org/maven2/"
FILES={
 "libs/dexlib2-2.5.2.jar":(M+"org/smali/dexlib2/2.5.2/dexlib2-2.5.2.jar","5a5c8982d8bd7d6e3bb1a0713049e3c78b719ec32b20f6b619885cec30a0dd61"),
 "libs/guava-27.1-android.jar":(M+"com/google/guava/guava/27.1-android/guava-27.1-android.jar","686404f2d1d4d221911f96bd627ff60dac2226a5dfa6fb8ba517073eb97ec0ef"),
 "libs/jsr305-3.0.2.jar":(M+"com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2.jar","766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7"),
 "libs/jadx-core-1.5.6.jar":(M+"io/github/skylot/jadx-core/1.5.6/jadx-core-1.5.6.jar","81237e3cc6eff6265643a08fa24caabb1ce614e4ed05daf8cfc18c906229c048"),
 "libs/jadx-dex-input-1.5.6.jar":(M+"io/github/skylot/jadx-dex-input/1.5.6/jadx-dex-input-1.5.6.jar","3b6adf6a38a9db2b480a28d8675124907073fb22d691556e96afde12a864c627"),
 "libs/jadx-input-api-1.5.6.jar":(M+"io/github/skylot/jadx-input-api/1.5.6/jadx-input-api-1.5.6.jar","3fbb2e70c6dcc4f02a39d9185560f779fd1042e053af903eb4b764baf58173ef"),
 "libs/jadx-zip-1.5.6.jar":(M+"io/github/skylot/jadx-zip/1.5.6/jadx-zip-1.5.6.jar","5bd0967715c6502cd5c0a75d732358e9469796d402a928f8852b504cc16f9cef"),
 "libs/slf4j-api-2.0.18.jar":(M+"org/slf4j/slf4j-api/2.0.18/slf4j-api-2.0.18.jar","44508fd1576500688c790b190acdd16fec4f8c79a3e0b900afd70503cf055f55"),
 "libs/gson-2.14.0.jar":(M+"com/google/code/gson/gson/2.14.0/gson-2.14.0.jar","2cbd119bf1961c28788310963dc80ba65f58cdeec1dd139c8bdb1240faa2c36f"),
 "libs/flatbuffers-java-23.5.26.jar":(M+"com/google/flatbuffers/flatbuffers-java/23.5.26/flatbuffers-java-23.5.26.jar","8d10cac2ea9878896077ba437d76fdb1b9a07f55a863c560bb8a024b04103f8b"),
 "libs/kotlin-stdlib-1.5.0.jar":(M+"org/jetbrains/kotlin/kotlin-stdlib/1.5.0/kotlin-stdlib-1.5.0.jar","52283996fe4067cd7330288b96ae67ecd463614dc741172c54d9d349ab6a9cd7"),
 "libs/dexkit-2.3.1.aar":(M+"org/luckypray/dexkit/2.3.1/dexkit-2.3.1.aar","da4448017a2a66dd299da2a300db05987e253aa6e865ad7a7879a7a48906b373"),
}
def sha(b): return hashlib.sha256(b).hexdigest()
root=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
for rel,(url,want) in FILES.items():
    p=os.path.join(root,rel)
    if os.path.exists(p) and sha(open(p,'rb').read())==want: continue
    print("fetch",rel)
    data=urllib.request.urlopen(url,timeout=120).read()
    if sha(data)!=want: sys.exit("sha mismatch "+rel)
    os.makedirs(os.path.dirname(p),exist_ok=True)
    open(p,'wb').write(data)
# dexkit classes.jar + native so from aar
aar=open(os.path.join(root,"libs/dexkit-2.3.1.aar"),'rb').read()
z=zipfile.ZipFile(io.BytesIO(aar))
for src,dst,want in [("classes.jar","libs/dexkit-2.3.1-classes.jar","34a8c16d548aa7d8562128f4d2293cec4e0f9896bb1f46224dcd532e878900f5"),
 ("jni/arm64-v8a/libdexkit.so","app/lib/arm64-v8a/libdexkit.so","87cd13b54a1b97b408e602e9566a4f228d340e23a85382d13dfddf914b83eb91")]:
    p=os.path.join(root,dst)
    if os.path.exists(p) and sha(open(p,'rb').read())==want: continue
    data=z.read(src)
    if sha(data)!=want: sys.exit("sha mismatch "+dst)
    os.makedirs(os.path.dirname(p),exist_ok=True)
    open(p,'wb').write(data)
print("libs ok")
