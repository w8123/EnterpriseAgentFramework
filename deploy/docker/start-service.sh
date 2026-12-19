#!/bin/sh
# 用法：start-service.sh <model|knowledge|capability|runtime|document|control>
# JVM 内存可用 JAVA_OPTS 覆盖。
set -e
svc="$1"
case "$svc" in
  model|knowledge|capability|runtime|document|control) ;;
  *) echo "unknown service: $svc" >&2; exit 2 ;;
esac
jar="/app/reachai-${svc}-service.jar"
[ -f "$jar" ] || { echo "unknown service: $svc" >&2; exit 2; }
if [ "$svc" = "document" ]; then
  export REACHAI_DOCUMENT_PORT="${REACHAI_DOCUMENT_PORT:-18609}"
  export SERVER_PORT="${SERVER_PORT:-$REACHAI_DOCUMENT_PORT}"
fi
exec java ${JAVA_OPTS:--Xms128m -Xmx512m -XX:+UseSerialGC} -Duser.timezone=Asia/Shanghai -jar "$jar"
