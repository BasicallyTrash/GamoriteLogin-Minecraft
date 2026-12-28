#!/bin/bash
# Builds the login, proxy and optional game-server plugins into dist/. Needs JDK 25 and these jars in libs/ (not in the repository):
#   libs/paper/     Paper API and its libraries, and LuckPerms-Bukkit
#   libs/velocity/  the Velocity server jar
set -e
cd "$(dirname "$0")"
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';';; *) S=':';; esac
rm -rf build; mkdir -p build/login build/gate build/roles build/test dist
LV=$(sed -nE "s/^version: '?([0-9.]+)'?/\1/p" login/res/plugin.yml)
GV=$(sed -nE 's/.*"version" *: *"([0-9.]+)".*/\1/p' gate/res/velocity-plugin.json)
RV=$(sed -nE "s/^version: '?([0-9.]+)'?/\1/p" roles/res/plugin.yml)
SHARED=common/src/dev/oceancraft/shared/RoleMessage.java
PAPER=common/paper/dev/oceancraft/shared/SessionGroups.java
javac -nowarn -Xlint:none -proc:none --release 25 -encoding UTF-8 -cp "libs/paper/*" -d build/login "$SHARED" "$PAPER" login/src/dev/oceancraft/gamoritelogin/*.java
cp -R login/res/web build/login/
cp login/res/*.yml build/login/; jar cf "dist/GamoriteLogin-$LV.jar" -C build/login .
javac -nowarn -Xlint:none -proc:none --release 21 -encoding UTF-8 -cp "libs/velocity/*" -d build/gate "$SHARED" gate/src/dev/oceancraft/gate/*.java
cp gate/res/velocity-plugin.json build/gate/; jar cf "dist/OceanCraftGate-$GV.jar" -C build/gate .
javac -nowarn -Xlint:none -proc:none --release 25 -encoding UTF-8 -cp "libs/paper/*" -d build/roles "$SHARED" "$PAPER" roles/src/dev/oceancraft/roles/*.java
cp roles/res/plugin.yml build/roles/; jar cf "dist/GamoriteRoles-$RV.jar" -C build/roles .
javac -nowarn -proc:none --release 25 -encoding UTF-8 -cp "build/login${S}libs/paper/*" -d build/test login/test/*.java
java -cp "build/test${S}build/login${S}libs/paper/*" dev.oceancraft.gamoritelogin.T build/test/data
ls -l dist
