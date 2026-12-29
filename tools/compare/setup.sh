set -euo pipefail
. ~/t3/env.sh; cd $T3W
t(){ echo "== $(date +%T) $*"; }
( t sdk; [ -d sdk ] || cp -r /opt/android-sdk sdk; chmod -R u+w sdk; t sdk done ) &
( t node; if [ ! -d node ]; then curl -fsSLO https://nodejs.org/dist/v26.15.1/node-v26.15.1-linux-x64.tar.xz; curl -fsSL https://nodejs.org/dist/v26.15.1/SHASUMS256.txt | grep linux-x64.tar.xz | sha256sum -c; mkdir node.tmp; tar -xJf node-v26.15.1-linux-x64.tar.xz -C node.tmp --strip-components=1; mv node.tmp node; fi; node/bin/npm i -g pnpm@12.26.0 --prefix node --no-fund --no-audit; t node done ) &
( t clone; if [ ! -d src ]; then git clone -q --filter=blob:none --depth 1 --no-checkout https://github.com/pingdotgg/t3code.git src; cd src; git sparse-checkout set --no-cone '/*' '!/.repos/'; git checkout -q; git log -1 --format='%H %cd'; fi; t clone done ) &
wait
[ -x node/bin/pnpm ] && [ -d src/apps ] && [ -d sdk/licenses ]
cd src; t install
pnpm install --frozen-lockfile --filter=@t3tools/mobile... --filter=@t3tools/scripts... --filter=t3...
t installed
cd apps/mobile
export APP_VARIANT=production EXPO_NO_GIT_STATUS=1 NODE_ENV=production
pnpm exec expo prebuild --clean --platform android --no-install
t prebuilt
cd android
nice -n 10 ./gradlew app:assembleRelease -PreactNativeArchitectures=x86_64 --no-daemon --max-workers=12 --console=plain -Dorg.gradle.jvmargs="-Xmx8g -XX:MaxMetaspaceSize=1g"
t built; find app/build/outputs -name '*.apk' | xargs ls -la
