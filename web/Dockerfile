# Client Dofus 1.29.1 jouable dans un navigateur. Contexte : racine du dépôt, après préparation de dist/ (voir la CI).
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS build
COPY web/*.java /src/
RUN javac --release 25 -d /classes /src/*.java

FROM eclipse-temurin:25-jre
COPY --from=build /classes /opt/emu129
COPY dist/client /site/client
COPY dist/ruffle /site/ruffle
COPY dist/game /site/game
COPY dist/images /site/images
COPY web/index.html web/chat.js web/chat.css dist/icons/dofus.ico dist/icons/dofus.png /site/

ENV EMU_HOST=host.docker.internal \
    EMU_LOGIN_PORT=450 \
    EMU_GAME_PORT=5555 \
    EMU_HTTP_PORT=8080 \
    EMU_PUBLIC_ADDRESS=127.0.0.1 \
    BIND_ADDRESS=0.0.0.0 \
    PORT=8000 \
    TRUSTED_PROXIES=10.0.1.0/24
EXPOSE 8000
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-Dstdout.encoding=UTF-8", "-cp", "/opt/emu129", "web.WebServer", "/site"]
