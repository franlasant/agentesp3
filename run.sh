#!/bin/bash
# Script de compilación, pruebas y ejecución para agentesp3 (Rescate Multiagente en Grid 2D)

if command -v mvn &> /dev/null; then
    MVN="mvn"
elif [ -x "/usr/lib/netbeans/java/maven/bin/mvn" ]; then
    MVN="/usr/lib/netbeans/java/maven/bin/mvn"
elif [ -x "/snap/netbeans/current/netbeans/java/maven/bin/mvn" ]; then
    MVN="/snap/netbeans/current/netbeans/java/maven/bin/mvn"
else
    MVN="mvn"
fi

cd "$(dirname "$0")"

ACTION="${1:-rescue}"
ARG2="${2:-}"

case "$ACTION" in
    server|platform)
        echo "🖥️  Iniciando contenedor principal JADE (Main-Container en localhost:1099)..."
        echo "💡 Déjalo abierto en esta terminal y lanza la misión desde otra con: ./run.sh rescue 1"
        $MVN compile exec:java -Dexec.args="server"
        ;;
    rescue|run)
        echo "🎅 Ejecutando misión de rescate multiagente en DBA Lab..."
        if [ -n "$ARG2" ]; then
            $MVN compile exec:java -Dexec.args="rescue $ARG2"
        else
            $MVN compile exec:java -Dexec.args="rescue"
        fi
        ;;
    sim|gui|demo)
        echo "🧪 Ejecutando simulación local offline de los 4 agentes JADE + GUI..."
        if [ -n "$ARG2" ]; then
            $MVN compile exec:java -Dexec.args="sim $ARG2"
        else
            $MVN compile exec:java -Dexec.args="sim"
        fi
        ;;
    test-unit)
        echo "🧪 Ejecutando tests unitarios y de protocolo offline..."
        $MVN test
        ;;
    test)
        echo "🔌 Ejecutando TestConexion (descubrimiento de retos de rescate y roles en DBA Lab)..."
        $MVN compile exec:java -Dexec.mainClass="com.mycompany.agentesp3.TestConexion"
        ;;
    compile)
        echo "🔨 Compilando proyecto..."
        $MVN compile
        ;;
    clean)
        echo "🧹 Limpiando proyecto..."
        $MVN clean
        ;;
    *)
        echo "Uso: ./run.sh [rescue [reto] | sim [1..3] | server | test | test-unit | compile | clean]"
        exit 1
        ;;
esac
