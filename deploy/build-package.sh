#!/usr/bin/env bash
# 打交付包（RFC 002 §6）。在我们自己的 Mac 上执行，包放在 dist/（不进 git）：
#
#   deploy/build-package.sh                        升级包，版本号是今天的日期，如 2026.11.14
#   deploy/build-package.sh 2026.11.14-2           同一天第二次发版，版本号加 -2
#   deploy/build-package.sh --full                 完整包：多带 PostgreSQL、Redis 的镜像，第一次安装用
#   deploy/build-package.sh --arch arm64           给 ARM 服务器打（默认 amd64，也就是 x86_64 服务器）
#   deploy/build-package.sh 2026.11.30-4 --since 2026.11.30-3
#                                                  小包（用户 11-30 要的）：镜像里只带 2026.11.30-3 没有的层，几 MB 到几十 MB；
#                                                  只能装在已经是 2026.11.30-3 的服务器上（本机要还留着它的三个镜像）
#
# 开始前：Docker Desktop 在跑；本机开发库起着（docker compose -f dev/compose.yml up -d，导出接口文档要起一次应用）；
# 工作区除了 docs/ 是干净的（打的是 HEAD，没提交的改动不会进包，干净才不会搞混）。docs/ 不进包——包里的部署手册在
# deploy/package/——所以那里没提交的文档不挡打包。
#
# 步骤：导出 HEAD → 备好导出 PDF 的字体 → mvn verify（跑测试）→ pnpm build → 起一次应用导出 openapi.json →
# 智能助手：单测（拿这份 openapi.json 核对白名单）、连库测、编译、装生产依赖 → 按服务器的 CPU 架构打三个镜像 →
# docker save → 连同 deploy/package/ 打成 dist/scm-<版本>[-full].tar.gz，附 sha256 校验值。
# 这个脚本在 Mac 自带的 bash 3.2 上跑，不用 bash 4 才有的写法。
set -euo pipefail

die()  { printf '\n出错了：%s\n' "$*" >&2; exit 1; }
step() { printf '\n== %s\n' "$*"; }

VERSION=''
SINCE=''
FULL=0
ARCH=amd64
while [ $# -gt 0 ]; do
  case $1 in
    --full) FULL=1 ;;
    --arch)
      if [ $# -lt 2 ]; then die "--arch 后面要写 amd64 或 arm64"; fi
      ARCH=$2
      shift ;;
    --arch=*) ARCH=${1#--arch=} ;;
    --since)
      if [ $# -lt 2 ]; then die "--since 后面写从哪个版本升，比如 2026.11.30-3"; fi
      SINCE=$2
      shift ;;
    --since=*) SINCE=${1#--since=} ;;
    -h | --help) sed -n '2,18p' "$0"; exit 0 ;;
    -*) die "不认识的参数：$1（deploy/build-package.sh --help 看用法）" ;;
    *)
      if [ -n "$VERSION" ]; then die "版本号只能写一个"; fi
      VERSION=$1 ;;
  esac
  shift
done
VERSION=${VERSION:-$(date +%Y.%m.%d)}
if ! printf '%s' "$VERSION" | grep -Eq '^[0-9]{4}\.[0-9]{2}\.[0-9]{2}(-[0-9]+)?$'; then
  die "版本号要写成 2026.11.14 或 2026.11.14-2"
fi
case $ARCH in
  amd64 | arm64) ;;
  *) die "--arch 只能是 amd64 或 arm64" ;;
esac
if [ -n "$SINCE" ]; then
  if [ "$FULL" = 1 ]; then die "--full 是第一次安装用的，不能和 --since 一起用"; fi
  if ! printf '%s' "$SINCE" | grep -Eq '^[0-9]{4}\.[0-9]{2}\.[0-9]{2}(-[0-9]+)?$'; then die "--since 的版本号要写成 2026.11.14 或 2026.11.14-2"; fi
  if [ "$SINCE" = "$VERSION" ]; then die "--since 要写比 $VERSION 旧的版本"; fi
fi

ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
NAME=scm-$VERSION
if [ "$FULL" = 1 ]; then FILE=$NAME-full; else FILE=$NAME; fi
# ARM 的包只装我们 Mac 上的试用环境，文件名带上架构：迁移时同一个版本两种都要打，不能互相顶掉
if [ "$ARCH" = arm64 ]; then FILE=$FILE-arm64; fi
# 小包写上从哪个版本升：拿错了一眼看得出
if [ -n "$SINCE" ]; then FILE=$FILE-from-$SINCE; fi
FILE=$FILE.tar.gz
OPENAPI_DB=scm_package_openapi     # 导出接口文档时应用连的临时库，在本机开发库的 PostgreSQL 里，用完删掉
OPENAPI_PORT=18099
dev_compose() { docker compose -f "$ROOT/dev/compose.yml" "$@"; }

step "检查"
if [ -e "dist/$FILE" ]; then
  die "dist/$FILE 已经有了。同一天再发一次，版本号加 -2：deploy/build-package.sh $VERSION-2"
fi
for cmd in docker mvn java git curl python3; do
  if ! command -v "$cmd" > /dev/null 2>&1; then die "没有 $cmd 命令"; fi
done
if ! docker info > /dev/null 2>&1; then die "Docker 没在运行：先启动 Docker Desktop"; fi
if ! docker buildx version > /dev/null 2>&1; then die "没有 docker buildx"; fi
if ! command -v pnpm > /dev/null 2>&1; then
  # nvm 装的 node 不在非交互 shell 的 PATH 里，找一个装了 pnpm 的
  for d in "$HOME"/.nvm/versions/node/*/bin; do
    if [ -x "$d/pnpm" ]; then PATH=$d:$PATH; fi
  done
  if ! command -v pnpm > /dev/null 2>&1; then die "没有 pnpm"; fi
fi
if [ -n "$(git status --porcelain -- . ':(exclude)docs')" ]; then
  die "工作区有没提交的改动（docs/ 以外）。包是从 HEAD 打的，先提交或者 git stash"
fi
running=$(dev_compose ps --status running --services 2> /dev/null || true)
case $running in
  *postgres*) ;;
  *) die "本机开发库没起：docker compose -f dev/compose.yml up -d（导出接口文档要起一次应用）" ;;
esac
case $running in
  *redis*) ;;
  *) die "本机开发用的 Redis 没起：docker compose -f dev/compose.yml up -d" ;;
esac
if lsof -nP -iTCP:$OPENAPI_PORT -sTCP:LISTEN > /dev/null 2>&1; then
  die "端口 $OPENAPI_PORT 被占了，导出接口文档要用它"
fi
if [ -n "$SINCE" ]; then
  for svc in app web assistant; do
    if ! docker image inspect "scm-$svc:$SINCE" > /dev/null 2>&1; then
      die "本机没有 scm-$svc:$SINCE 这个镜像，打不了从 $SINCE 升的小包（不知道服务器上已经有哪些层）。打普通的升级包"
    fi
  done
fi
COMMIT=$(git rev-parse --short HEAD)
KIND=升级包
if [ "$FULL" = 1 ]; then KIND=完整包; fi
if [ -n "$SINCE" ]; then KIND="小包（从 $SINCE 升）"; fi
echo "  ${KIND}，版本 ${VERSION}，linux/${ARCH}，提交 $COMMIT"

BUILD=$(mktemp -d "${TMPDIR:-/tmp}/scm-package.XXXXXX")
APP_PID=''
cleanup() {
  if [ -n "$APP_PID" ]; then
    kill "$APP_PID" 2> /dev/null || true
    wait "$APP_PID" 2> /dev/null || true
  fi
  dev_compose exec -T postgres psql -U scm -d scm -q -c "DROP DATABASE IF EXISTS $OPENAPI_DB WITH (FORCE)" > /dev/null 2>&1 || true
  dev_compose exec -T redis redis-cli -n 15 FLUSHDB > /dev/null 2>&1 || true
  rm -rf "$BUILD"
}
trap cleanup EXIT

step "导出 HEAD"
mkdir "$BUILD/src"
git archive HEAD | tar -x -C "$BUILD/src"

step "导出 PDF 用的字体（不进 git，dev/fetch-font.sh 下到 dev/fonts/，下过一次就不再下）"
"$ROOT/dev/fetch-font.sh"
# 集成测试里有导出 PDF 的，导出的 HEAD 里没有字体，拷一份过去
cp -R "$ROOT/dev/fonts" "$BUILD/src/dev/fonts"

step "后端：mvn verify"
# 单元测试加集成测试（*IT，连本机开发库容器里的 scm_test，每次先清空再从 V1 迁移，RFC 001 §11.2）
(cd "$BUILD/src" && mvn -B -q verify -Drelease.version="$VERSION")
set -- "$BUILD"/src/target/scm-*.jar
JAR=$1
if [ ! -f "$JAR" ]; then die "没找到打出来的 jar"; fi

step "前端：pnpm build"
(cd "$BUILD/src/web" && pnpm install --frozen-lockfile --silent && pnpm build)

step "起一次应用，导出接口文档 openapi.json（生产环境关了 Swagger，接口文档随包给）"
dev_compose exec -T postgres psql -U scm -d scm -q -v ON_ERROR_STOP=1 \
  -c "DROP DATABASE IF EXISTS $OPENAPI_DB WITH (FORCE)" -c "CREATE DATABASE $OPENAPI_DB" < /dev/null
mkdir "$BUILD/uploads"
# 不用 prod 配置（它关了接口文档）；连临时库、Redis 用 15 号库，开发库里的数据一点不碰。密钥随手生成，用完就扔
(cd "$BUILD" && exec env SPRING_PROFILES_ACTIVE=openapi \
  DB_URL="jdbc:postgresql://127.0.0.1:5433/$OPENAPI_DB" DB_USER=scm DB_PASSWORD= \
  REDIS_HOST=127.0.0.1 REDIS_PORT=6380 REDIS_PASSWORD= REDIS_DB=15 \
  JWT_SECRET="$(head -c 48 /dev/urandom | base64)" INIT_ADMIN_PASSWORD="$(head -c 12 /dev/urandom | base64)" \
  FILE_SIGN_KEY="$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')" \
  UPLOAD_DIR="$BUILD/uploads" BACKUP_DIR= \
  java -jar "$JAR" --server.port=$OPENAPI_PORT) > "$BUILD/openapi-app.log" 2>&1 &
APP_PID=$!
tries=0
until curl --noproxy '*' -fsS -o "$BUILD/openapi.json" "http://127.0.0.1:$OPENAPI_PORT/v3/api-docs" 2> /dev/null; do
  tries=$((tries + 1))
  if [ $tries -ge 90 ] || ! kill -0 "$APP_PID" 2> /dev/null; then
    tail -n 50 "$BUILD/openapi-app.log" >&2
    die "应用 3 分钟内没起来，导不出 openapi.json。上面是应用日志的最后 50 行"
  fi
  sleep 2
done
kill "$APP_PID"
wait "$APP_PID" 2> /dev/null || true
APP_PID=''
# 去掉 servers（里面是这次临时起的 127.0.0.1 地址，对拿到文档的人没用），排一下版，方便直接看
python3 - "$BUILD/openapi.json" << 'PY' || die "导出来的 openapi.json 不对"
import json, sys
path = sys.argv[1]
with open(path, encoding='utf-8') as f:
    doc = json.load(f)
if 'openapi' not in doc:
    sys.exit(1)
doc.pop('servers', None)
with open(path, 'w', encoding='utf-8') as f:
    json.dump(doc, f, ensure_ascii=False, indent=2)
    f.write('\n')
PY
echo "  导出了 $(wc -c < "$BUILD/openapi.json" | tr -d ' ') 字节"

step "智能助手：单测、核对白名单、连库测、编译"
# 单测带上这次导出的 openapi.json：tools.yaml 里每个工具都要对得上（只收 GET、返回 R、不像导出下载），对不上不打包。
# 连库测连本机开发库容器里的 scm_assistant_test（setup-db.sh 没有就建，测试每次清空 assistant schema），和 mvn verify 的集成测试一样。
# 测试直接用 node 跑、写明 TAP 格式（不走 package.json，也不受 NODE_OPTIONS 里别的报告格式影响），下面按 TAP 找跳过的
ASSISTANT_SRC=$BUILD/src/assistant
if ! (cd "$ASSISTANT_SRC" && pnpm install --frozen-lockfile --silent && pnpm -s typecheck \
  && ASSISTANT_OPENAPI="$BUILD/openapi.json" node --test --test-reporter=tap 'test/*.test.ts' \
  && ./dev/setup-db.sh scm_assistant_test && node --test --test-reporter=tap 'test/*.dbtest.ts' \
  && pnpm -s build) > "$BUILD/assistant-build.log" 2>&1; then
  tail -n 60 "$BUILD/assistant-build.log" >&2
  die "智能助手的测试或编译没过，上面是最后 60 行"
fi
# 跳过的、待办的都不行：单个的（ok … # SKIP）、整组的（describe.skip 也是一行 # SKIP）、汇总行。
# -a：测试名里有 \0 这种字（防伪造记号的用例），不加的话 grep 当它是二进制文件
skipped=$(grep -aE '^[[:space:]]*(not )?ok [0-9]+ - .*# (SKIP|TODO)|^# (skipped|todo) [1-9]' "$BUILD/assistant-build.log" || true)
if [ -n "$skipped" ]; then
  printf '%s\n' "$skipped" >&2
  die "智能助手有被跳过的测试（上面几行；白名单没核对上的话，是 openapi.json 没交给单测），不打包"
fi
# 镜像里只放运行要的：编译后的 js、生产依赖（pg、yaml，纯 JS，平铺不用符号链接）、迁移、白名单、这次的接口文档
mkdir -p "$BUILD/ctx/assistant"
cp -R "$ASSISTANT_SRC/dist" "$ASSISTANT_SRC/migrations" "$BUILD/ctx/assistant/"
cp "$ASSISTANT_SRC/package.json" "$ASSISTANT_SRC/pnpm-lock.yaml" "$ASSISTANT_SRC/tools.yaml" "$BUILD/ctx/assistant/"
cp "$BUILD/openapi.json" "$BUILD/ctx/assistant/openapi.json"
(cd "$BUILD/ctx/assistant" && pnpm install --prod --frozen-lockfile --silent --ignore-scripts --config.node-linker=hoisted)
# pnpm 自己的记录不进镜像：.modules.yaml 里有本机的目录（带用户名），锁文件装完就没用了
rm -rf "$BUILD/ctx/assistant/pnpm-lock.yaml" "$BUILD/ctx/assistant/node_modules/.modules.yaml" \
  "$BUILD/ctx/assistant/node_modules/.pnpm" "$BUILD/ctx/assistant/node_modules/.bin"
# 依赖是在本机装的、镜像是给服务器的（CPU、系统可能不一样）：只能是纯 JS。以后哪个依赖带了编译好的二进制就停下来，
# 不然要到甲方服务器上启动才报错
native=$(find "$BUILD/ctx/assistant/node_modules" \( -name '*.node' -o -name '*.so' -o -name '*.so.*' -o -name '*.dylib' -o -name '*.dll' \) | head -n 5)
if [ -n "$native" ]; then
  printf '%s\n' "$native" >&2
  die "智能助手的依赖里有编译好的二进制（上面几个），在本机装的给不了 linux/$ARCH 用。要改成在镜像里装依赖"
fi
echo "  好了：$(ls "$BUILD/ctx/assistant/node_modules" | tr '\n' ' ')"

step "打镜像（linux/${ARCH}；和本机 CPU 不一样时 Docker 要模拟，慢一点）"
mkdir -p "$BUILD/ctx/app" "$BUILD/ctx/web"
cp "$JAR" "$BUILD/ctx/app/app.jar"
cp -R "$ROOT/dev/fonts" "$BUILD/ctx/app/fonts"
cp -R "$BUILD/src/web/dist" "$BUILD/ctx/web/dist"
# 不带 provenance、sbom：带了以后镜像多出几层清单，旧版本的 docker load 不认
docker buildx build --platform "linux/$ARCH" --provenance=false --sbom=false --load \
  -f "$BUILD/src/deploy/app.Dockerfile" -t "scm-app:$VERSION" "$BUILD/ctx/app"
docker buildx build --platform "linux/$ARCH" --provenance=false --sbom=false --load \
  -f "$BUILD/src/deploy/web.Dockerfile" -t "scm-web:$VERSION" "$BUILD/ctx/web"
docker buildx build --platform "linux/$ARCH" --provenance=false --sbom=false --load \
  -f "$BUILD/src/deploy/assistant.Dockerfile" -t "scm-assistant:$VERSION" "$BUILD/ctx/assistant"

step "组装安装包"
PKG=$BUILD/pkg/$NAME
mkdir -p "$PKG"
cp -R "$BUILD/src/deploy/package/." "$PKG/"
mkdir -p "$PKG/images" "$PKG/docs"
mv "$PKG/部署手册.md" "$PKG/docs/"
cp "$BUILD/openapi.json" "$PKG/docs/openapi.json"
printf '%s\n' "$VERSION" > "$PKG/VERSION"
printf '%s\n' "$ARCH" > "$PKG/ARCH"
chmod 755 "$PKG"/scripts/*.sh
docker save --platform "linux/$ARCH" -o "$PKG/images/scm-app.tar" "scm-app:$VERSION"
docker save --platform "linux/$ARCH" -o "$PKG/images/scm-web.tar" "scm-web:$VERSION"
docker save --platform "linux/$ARCH" -o "$PKG/images/scm-assistant.tar" "scm-assistant:$VERSION"
if [ -n "$SINCE" ]; then
  # 小包：去掉 $SINCE 的镜像里已经有的层。层的文件名是按内容算的摘要（blobs/sha256/…），名字一样内容就一样。
  # 服务器 docker load 时，已经有的层不读文件，所以缺了也能载入（containerd 镜像存储和老的 overlay2 存储 11-30 都试过）；
  # 服务器上没有 $SINCE 的镜像就载入不了，安装、升级脚本在载入前先查（lib.sh 的 load_images）
  for svc in app web assistant; do
    docker save --platform "linux/$ARCH" -o "$BUILD/base-$svc.tar" "scm-$svc:$SINCE"
    python3 - "$PKG/images/scm-$svc.tar" "$BUILD/base-$svc.tar" <<'PY'
import json, os, sys, tarfile
new, base = sys.argv[1], sys.argv[2]
with tarfile.open(base) as b:
    have = {m.name for m in b.getmembers()}
with tarfile.open(new) as n:
    layers = {p for entry in json.load(n.extractfile('manifest.json')) for p in entry['Layers']}
    drop = layers & have
    with tarfile.open(new + '.part', 'w', format=tarfile.PAX_FORMAT) as out:
        for m in n.getmembers():
            if m.name not in drop:
                out.addfile(m, n.extractfile(m) if m.isfile() else None)
os.replace(new + '.part', new)
print(f'  {os.path.basename(new)}：{len(layers)} 层里 {len(drop)} 层服务器上已经有了，只带 {len(layers) - len(drop)} 层，{os.path.getsize(new) / 1048576:.1f} MB')
PY
    rm -f "$BUILD/base-$svc.tar"
  done
  printf '%s\n' "$SINCE" > "$PKG/BASE"
fi
# 拉镜像：连 Docker Hub 时好时坏（11-27 打完整包时断过一次，前面二十分钟白跑），断了等几秒重试
pull() {
  local i
  for i in 1 2 3 4 5; do
    if docker pull -q "$@" > /dev/null; then return 0; fi
    echo "  没拉下来（第 $i 次），5 秒后再试" >&2
    sleep 5
  done
  die "拉不下来：$*。多半是连不上 Docker Hub，过一会儿再打"
}
if [ "$FULL" = 1 ]; then
  for img in postgres:16 redis:7; do
    echo "  拉 ${img}（linux/${ARCH}）"
    pull --platform "linux/$ARCH" "$img"
    docker save --platform "linux/$ARCH" -o "$PKG/images/$(echo "$img" | tr ':' '-').tar" "$img"
  done
  case $(uname -m) in arm64 | aarch64) NATIVE=arm64 ;; *) NATIVE=amd64 ;; esac
  if [ "$ARCH" != "$NATIVE" ]; then
    # Docker 没开 containerd 镜像存储时，同一个标签只能指向一个架构：拉回本机架构的，免得本机开发库下次用模拟的镜像起
    pull postgres:16
    pull redis:7
  fi
fi

step "打包"
mkdir -p "$ROOT/dist"
if tar --version 2> /dev/null | grep 'GNU tar' > /dev/null; then   # 不用 grep -q：它找到就退出，tar 会被 SIGPIPE，pipefail 下整句算失败
  tar -C "$BUILD/pkg" --owner=0 --group=0 --numeric-owner -czf "$ROOT/dist/$FILE" "$NAME"
else
  # Mac 自带的 bsdtar：属主写成 root，不带 Mac 的扩展属性（Linux 上解压会报一堆警告）
  COPYFILE_DISABLE=1 tar -C "$BUILD/pkg" --uid 0 --gid 0 --uname root --gname root \
    --no-xattrs --no-acls --no-fflags --no-mac-metadata -czf "$ROOT/dist/$FILE" "$NAME"
fi
(cd "$ROOT/dist" && if command -v sha256sum > /dev/null 2>&1; then sha256sum "$FILE"; else shasum -a 256 "$FILE"; fi > "$FILE.sha256")

cat <<EOF

打好了：dist/${FILE}（$(du -h "$ROOT/dist/$FILE" | cut -f1)）
  ${KIND}，版本 ${VERSION}，linux/${ARCH}，提交 $COMMIT
  校验值 dist/$FILE.sha256，和包一起发给部署方

发出去以后打个标签，以后好找这个版本的代码：
  git tag v$VERSION $COMMIT && git push origin v$VERSION
本机还留着 scm-app:${VERSION}、scm-web:${VERSION}、scm-assistant:$VERSION 三个镜像（本机测安装、升级用），不要了就删：
  docker image rm scm-app:$VERSION scm-web:$VERSION scm-assistant:$VERSION
EOF
