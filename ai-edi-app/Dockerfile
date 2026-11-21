# 运行镜像；构建产物需已生成 target/ai-edi-app.jar
FROM eclipse-temurin:17-jre

# 保持容器内时区与日志时间一致
ENV TZ=Asia/Shanghai
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone

# 数据目录：AS2 原文/MDN/证书必须以卷挂载，否则容器重建即丢失
ENV EDI_AS2_DATA_DIR=/data/as2 \
    EDI_STORAGE_ROOT=/data/edi \
    LOG_PATH=/data/edi/log \
    SPRING_PROFILES_ACTIVE=prod

RUN mkdir -p /data/as2 /data/edi/log && \
    groupadd --system edi && useradd --system --gid edi --home /app edi && \
    chown -R edi:edi /data /app

WORKDIR /app
COPY --chown=edi:edi target/ai-edi-app.jar /app/ai-edi-app.jar

USER edi

# JVM 参数必须在 -jar 之前，否则会被当成程序参数而失效
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC"
ENV PARAMS=""

EXPOSE 8091

# 就绪探测走 /readyz：数据库不可用时返回 503
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
    CMD sh -c 'curl -fsS http://127.0.0.1:8091/readyz >/dev/null || exit 1'

ENTRYPOINT ["sh","-c","exec java $JAVA_OPTS -jar /app/ai-edi-app.jar $PARAMS"]
