<#
.SYNOPSIS
    Script de compilación, pruebas y ejecución para agentesp3 (Rescate Multiagente JADE + DBA Lab).
.DESCRIPTION
    Equivalente en PowerShell a run.sh. Permite lanzar los 4 agentes JADE contra DBA Lab,
    ejecutar simulaciones offline, verificar conectividad y pasar los tests unitarios.
.EXAMPLE
    .\run.ps1 rescue 1
    .\run.ps1 rescue 2 -NoGui -DelayMs 50
    .\run.ps1 sim 1
    .\run.ps1 test
    .\run.ps1 test-unit
#>

param(
    [string]$Action = "rescue",
    [string]$ChallengeArg = "",
    [switch]$NoGui,
    [int]$DelayMs = -1,
    [Alias("h")]
    [switch]$Help
)

function Show-Usage {
    Write-Host @"
Uso: .\run.ps1 <accion> [reto|escenario] [-NoGui] [-DelayMs <ms>]

Acciones:
  rescue [reto]   Lanza los 4 agentes contra DBA Lab (por defecto). Ej: 1, 2, 3, M1, M2, M3, 20, 21, 22
  sim [1|2|3|4]   Simulacion offline con 4 agentes JADE + GUI (1=15x15, 2=25x25, 3=100x100, 4=600x600 BFS-Coarse)
  test            Ejecuta TestConexion (lista retos RESCUE y roles en DBA Lab)
  test-unit       Compila y ejecuta tests unitarios y de integracion (mvn test)
  server          Levanta Main-Container JADE persistente en localhost:1099
  compile         Compila el proyecto (mvn compile)
  clean           Limpia target/ (mvn clean)
  main            Lanza Main en modo interactivo
  help            Muestra esta ayuda (tambien: -Help, -h, --help, -?)

Opciones:
  -NoGui          Desactiva la ventana Swing (RESCUE_GUI=false), recomendado para M2/M3
  -DelayMs <ms>   Sobrescribe DBA_REQUEST_DELAY_MS para esta ejecucion (ej. 0, 25, 50)

Ejemplos:
  .\run.ps1 rescue 1
  .\run.ps1 rescue 2 -NoGui -DelayMs 50
  .\run.ps1 rescue 3 -NoGui -DelayMs 0
  .\run.ps1 sim 1
"@
}

if ($Help -or $Action -in @("help", "-h", "--help", "/?")) {
    Show-Usage
    exit 0
}

$MVN = "mvn"
if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    $MVN = "C:\ProgramData\chocolatey\lib\maven\apache-maven-3.9.9\bin\mvn.cmd"
}

Set-Location $PSScriptRoot

if ($NoGui) {
    $env:RESCUE_GUI = "false"
}
if ($DelayMs -ge 0) {
    $env:DBA_REQUEST_DELAY_MS = "$DelayMs"
}

# exec.args lleva espacios ("rescue 1"), así que va entre comillas como un único argumento
function Invoke-Main([string]$mode) {
    $execArgs = if ($ChallengeArg) { "$mode $ChallengeArg" } else { $mode }
    & $MVN compile exec:java "-Dexec.args=$execArgs"
}

switch ($Action.ToLowerInvariant()) {
    { $_ -in "server", "platform" } {
        Write-Host "Iniciando contenedor principal JADE (Main-Container en localhost:1099)..."
        Write-Host "Déjalo abierto y lanza la misión desde otra terminal con: .\run.ps1 rescue 1"
        & $MVN compile exec:java "-Dexec.args=server"
    }
    { $_ -in "rescue", "run" } {
        Write-Host "Ejecutando misión de rescate multiagente en DBA Lab..."
        Invoke-Main "rescue"
    }
    { $_ -in "sim", "gui", "demo" } {
        Write-Host "Ejecutando simulación local offline de los 4 agentes JADE + GUI..."
        Invoke-Main "sim"
    }
    "test-unit" {
        Write-Host "Ejecutando tests unitarios y de protocolo offline..."
        & $MVN test
    }
    "test" {
        Write-Host "Ejecutando TestConexion (descubrimiento de retos RESCUE y roles en DBA Lab)..."
        # Entre comillas: PowerShell parte -D...=a.b.c por los puntos
        & $MVN compile exec:java "-Dexec.mainClass=com.mycompany.agentesp3.TestConexion"
    }
    "compile" {
        Write-Host "Compilando proyecto..."
        & $MVN compile
    }
    "main" {
        Write-Host "Ejecutando Main..."
        & $MVN compile exec:java
    }
    "clean" {
        Write-Host "Limpiando proyecto..."
        & $MVN clean
    }
    default {
        Write-Host "Accion desconocida: '$Action'" -ForegroundColor Red
        Write-Host ""
        Show-Usage
        exit 1
    }
}

exit $LASTEXITCODE
