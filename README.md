# agentesp3 — Práctica 3: Rescate Multiagente en Grid 2D (JADE + DBA Lab)

**Asignatura:** Desarrollo Basado en Agentes (DBA) · Universidad de Granada (UGR) · Curso 2026/2027

Sistema multiagente desarrollado en **Java 17 + Apache Maven + JADE 4.6.0** con interfaz gráfica **Swing** en tiempo real para resolver la misión de rescate de los 8 renos de Santa Claus y la entrega en la cabaña de Korvatunturi a través de la API oficial de **DBA Lab**.

> 📘 **Documentación y justificación FIPA ACL:**
> * [`docs/JUSTIFICACION_PROTOCOLO_FIPA.md`](docs/JUSTIFICACION_PROTOCOLO_FIPA.md) — Explicación paso a paso de por qué cada performativa, conversación y encadenamiento `createReply()` cumple con `Tema3-comunicacion.pdf` y `Pr3.tutorialComunicacion.pdf`.
> * [`docs/MEMORIA_PRACTICA3_DBA.docx`](docs/MEMORIA_PRACTICA3_DBA.docx) — Memoria completa de la práctica con diagramas visuales en alta resolución ([`docs/img/`](docs/img/)).

---

## Arquitectura del Sistema

### 1. Agentes JADE (`com.mycompany.agentesp3.agents`)
| Agente | Rol en DBA Lab | Responsabilidad |
| :--- | :---: | :--- |
| **`SantaAgent`** | `SANTA` | Inicia `conv-santa-mission` (`FIPA_CONTRACT_NET`) creando el `CFP` raíz, crea el `run` (`POST /api/v1/runs`), valida al voluntario (`grid.rescue.validate`), responde con `ACCEPT_PROPOSAL` / `REJECT_PROPOSAL` y verifica la entrega (`grid.rescue.deliver`) tras el `INFORM` final del Buscador respondiendo exactamente `HoHoHo!`. |
| **`BuscadorAgent`** | `PRINCIPAL` | Se postula con `PROPOSE`, usa siempre al Elfo para hablar con Santa (abriendo sesión con 1 único `REQUEST` y encadenando `QUERY-REF`), consulta los destinos a Rudolph (`QUERY-REF` → `INFORM-REF`), navega conservando su `MentalMap` y declara la entrega replicando al `ACCEPT_PROPOSAL` con `INFORM`. Entiende `HoHoHo!` sin traductor. |
| **`RudolphAgent`** | `RUDOLPH` | Atiende `conv-rudolph-rescue` (`FIPA_QUERY`): recibe `QUERY-REF` (`START_MISSION` con `runId` y 8 `CONFIRM_REINDEER`), consulta DBA Lab (`FIRST` / `CONFIRM` / `objective`) y responde `INFORM-REF` en JSON hasta entregar la cabaña (`CABIN`), finalizando autónomamente sin esperar `CANCEL`. |
| **`ElfoTraductorAgent`** | *(solo JADE)* | Acepta la apertura única del servicio (`REQUEST` → `AGREE`) y responde a consultas encadenadas (`QUERY-REF` → `INFORM-REF`) traduciendo entre Generación Z y finlandés conservando íntegro el cuerpo. No accede a DBA Lab. |

### 2. Reglas de Idioma FIPA ACL (`RescueProtocol`)
* **Generación Z (Buscador):** `Bro <cuerpo> En Plan`
* **Para Santa (Finlandés):** `Rakas Joulupukki <cuerpo> Kiitos`
* **De Santa (Finlandés):** `Hyvää joulua <cuerpo> Nähdään pian`
* **Despedida final de Santa:** `HoHoHo!` *(sin inicio ni fin, entendida directamente por el Buscador)*
* **Comunicación con Rudolph:** directa en JSON estructurado (`application/json`), sin traducción.

### 3. Diagrama de Secuencia FIPA ACL (3 conversaciones, `createReply()` y 0 `CANCEL` en éxito)
```mermaid
sequenceDiagram
    participant S as SantaAgent (SANTA)
    participant B as BuscadorAgent (PRINCIPAL)
    participant E as ElfoTraductorAgent (JADE)
    participant R as RudolphAgent (RUDOLPH)
    participant D as DBA Lab API

    Note over S,B: 1) conv-santa-mission (FIPA_CONTRACT_NET)
    S->>B: CFP [new ACLMessage] (Hyvää joulua Volunteer needed... Nähdään pian)

    Note over B,E: 2) conv-elf-translation (1 REQUEST inicial + QUERY-REF encadenados)
    B->>E: REQUEST [new ACLMessage] (Open translation session)
    E-->>B: AGREE [createReply] (Translation service ready.)

    B->>E: QUERY-REF [createReply] (traducir CFP)
    E-->>B: INFORM-REF [createReply] (Bro Volunteer needed... En Plan)
    B->>E: QUERY-REF [createReply] (Bro I volunteer. En Plan)
    E-->>B: INFORM-REF [createReply] (Rakas Joulupukki I volunteer. Kiitos)

    B->>S: PROPOSE [createReply] (Rakas Joulupukki I volunteer. Kiitos)
    S->>D: POST /runs + grid.rescue.validate
    D-->>S: ACTIVE (runId)
    S->>B: ACCEPT_PROPOSAL [createReply] (Hyvää joulua Accepted runId=X. Nähdään pian)
    B->>E: QUERY-REF [createReply] (traducir ACCEPT_PROPOSAL)
    E-->>B: INFORM-REF [createReply] (Bro Accepted runId=X. En Plan)

    Note over B,R: 3) conv-rudolph-rescue (FIPA_QUERY: QUERY-REF -> INFORM-REF)
    B->>R: QUERY-REF [new ACLMessage] (START_MISSION, runId=X)
    R->>D: grid.rescue.next-objective(FIRST) + grid.rescue.objective
    R-->>B: INFORM-REF [createReply] (REINDEER #1)

    loop Renos 1..8
        B->>D: grid.position / grid.bumpers / grid.energy + grid.move.*
        B->>R: QUERY-REF [createReply] (CONFIRM_REINDEER, objectiveId)
        R->>D: grid.rescue.next-objective(CONFIRM) + grid.rescue.objective
        R-->>B: INFORM-REF [createReply] (siguiente REINDEER o CABIN)
    end
    Note over R: Rudolph finaliza solo al entregar CABIN

    B->>D: Navegar hasta CABIN
    B->>E: QUERY-REF [createReply] (Bro Arrived at cabin with all reindeer. En Plan)
    E-->>B: INFORM-REF [createReply] (Rakas Joulupukki Arrived at cabin... Kiitos)

    Note over B,S: Entrega replicando directamente al ACCEPT_PROPOSAL (misma conv-santa-mission)
    B->>S: INFORM [acceptProposal.createReply] (Rakas Joulupukki Arrived at cabin... Kiitos)
    S->>D: grid.rescue.deliver
    D-->>S: SUCCEEDED (RESCUE_DELIVERED)
    S-->>B: INFORM [createReply] (HoHoHo!)
    Note over S,E: Fin limpio sin CANCEL (CANCEL solo se usa ante rechazo o fallo)
```

### 4. Navegación Escalable (`MentalMap` + `PathPlanner`) y Optimización HTTP
* El `MentalMap` persiste durante toda la misión (los 8 renos + la cabaña).
* `PathPlanner` aplica **planificación jerárquica en 2 niveles**:
  * **BFS exacto 1×1 sobre arrays primitivos `int[]`** cuando el rectángulo global cabe en `<= 160.000` celdas (ej. `M1 100×100`), evitando embudos y barreras en U.
  * **BFS jerárquico global en rejilla gruesa (`BFS-Coarse`)** en mapas masivos (`M2 1.000×1.000` con `S=5` → `250×250`; `M3 10.000×10.000` con `S=25` → `420×420`) + BFS fino local (`S×S`) hacia la frontera del siguiente macro-bloque óptimo. Bloquea aristas dirigidas selladas en el grafo global (~1–2 ms), nunca olvida muros lejanos y balancea todas las ramas del laberinto.
* **Reducción de tráfico HTTP (4 → 1–2 POSTs/paso):** `grid.position` y `grid.energy` se leen una vez y se actualizan localmente tras cada movimiento `APPLIED` (con verificación oficial antes de cada `CONFIRM` y `deliver`); `grid.bumpers` se omite cuando los 4 vecinos de la celda ya están en `MentalMap`. Incluye backoff ante `409 RUN_BUSY` y recuperación segura ante `503 RESULT_UNCONFIRMED`.
* **GUI escalable (`RescueMonitorGui`):** throttling de refresco (`>= 150 ms`), copia exclusiva del viewport `91×91` en mapas grandes y acotación de trayectoria/log para evitar $O(N^2)$.

---

## Configuración del Token de DBA Lab

Copia la plantilla a `config.properties` (archivo excluido en `.gitignore`) e introduce tu token personal:

```bash
cp config.properties.template config.properties
```

Edita `config.properties`:
```properties
DBA_LAB_URL=http://orca.ugr.es:8080
DBA_TOKEN=<INSERTAR_TOKEN_DBALAB>
DBA_REQUEST_DELAY_MS=500
```

También puedes definir las variables de entorno `DBA_LAB_URL`, `DBA_TOKEN` y `DBA_REQUEST_DELAY_MS`.

---

## Ejecución

### Linux / macOS (`run.sh`)
```bash
# 1. Compilar y ejecutar todos los tests unitarios + test de integración JADE
./run.sh test-unit

# 2. Probar el sistema completo de 4 agentes JADE + GUI en simulador offline (sin VPN)
./run.sh sim 1   # Escenario 15x15 (Rovaniemi)
./run.sh sim 2   # Escenario 25x25 (Laberinto Ártico)
./run.sh sim 3   # Escenario 100x100 (Escala M1, BFS exacto)
./run.sh sim 4   # Escenario 600x600 (Laberinto masivo, BFS-Coarse jerárquico)

# 3. Verificar conexión y listar retos RESCUE en DBA Lab (requiere red UGR / VPN)
./run.sh test

# 4. Ejecutar misión real contra DBA Lab (con GUI Swing en tiempo real)
./run.sh rescue 1

# (Opcional) Despliegue en 2 terminales con Main-Container JADE persistente:
./run.sh server     # Terminal 1
./run.sh rescue 1   # Terminal 2
```

### Windows PowerShell (`run.ps1`)
```powershell
.\run.ps1 --help                      # Muestra todas las opciones y ejemplos
.\run.ps1 test-unit                   # Tests unitarios, escalabilidad e integración JADE
.\run.ps1 sim 4                       # Demo visual offline 600x600 (BFS-Coarse + GUI)
.\run.ps1 test                        # Descubrimiento de retos RESCUE en DBA Lab
.\run.ps1 rescue 1                    # M1 (100x100) con GUI
.\run.ps1 rescue 2 -NoGui -DelayMs 0  # M2 (1.000x1.000) headless sin pausa artificial
.\run.ps1 rescue 3 -NoGui -DelayMs 0  # M3 (10.000x10.000) headless sin pausa artificial
```
