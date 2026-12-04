# Multi-stage production container build for ProtoPool (Java 25 + Python 3 Pandas/NumPy Analytics)
FROM eclipse-temurin:25-jdk-jammy AS builder
WORKDIR /build
COPY backend/mvnw backend/mvnw.cmd backend/pom.xml ./backend/
COPY backend/.mvn ./backend/.mvn
RUN chmod +x ./backend/mvnw
COPY frontend ./frontend
COPY backend/src ./backend/src
RUN cd backend && ./mvnw -B -DskipTests package

FROM eclipse-temurin:25-jre-jammy AS runtime
RUN apt-get update && apt-get install -y --no-install-recommends python3 python3-pandas python3-numpy \
    && rm -rf /var/lib/apt/lists/* \
    && useradd -r -m -d /home/protopool protopool
WORKDIR /app
COPY --from=builder /build/backend/target/protopool-backend-0.1.0-SNAPSHOT.jar /app/protopool.jar
COPY analytics /app/analytics
RUN mkdir -p /home/protopool/.protopool/equipment-images && chown -R protopool:protopool /app /home/protopool
USER protopool
EXPOSE 8080
ENV SERVER_ADDRESS=0.0.0.0 \
    SERVER_PORT=8080 \
    SPRING_PROFILES_ACTIVE=mysql \
    JAVA_OPTS="-XX:+UseContainerSupport -XX:+UseSerialGC -XX:MaxRAMPercentage=45.0 -XX:MaxMetaspaceSize=96m -Xss512k -XX:ReservedCodeCacheSize=48m -XX:TieredStopAtLevel=1 -Djava.security.egd=file:/dev/./urandom" \
    PROTOPOOL_UPLOAD_DIRECTORY=/home/protopool/.protopool/equipment-images \
    PROTOPOOL_ANALYTICS_PYTHON_ENABLED=true \
    PROTOPOOL_ANALYTICS_PYTHON_BIN=/usr/bin/python3 \
    PROTOPOOL_ANALYTICS_SCRIPT_PATH=/app/analytics/protopool_analytics.py
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -jar /app/protopool.jar --server.address=${SERVER_ADDRESS:-0.0.0.0} --server.port=${PORT:-${SERVER_PORT:-8080}}"]
