# agentesp3 — Práctica 3: Rescate Multiagente en Grid 2D (JADE + DBA Lab)

**Asignatura:** Desarrollo Basado en Agentes (DBA) · Universidad de Granada (UGR) · Curso 2026/2027

Sistema multiagente desarrollado en **Java 17 + Apache Maven + JADE 4.6.0** con interfaz gráfica **Swing** en tiempo real para resolver la misión de rescate de los 8 renos de Santa Claus y la entrega en la cabaña de Korvatunturi a través de la API oficial de **DBA Lab**.

---

## Arquitectura del Sistema

### 1. Agentes JADE (`com.mycompany.agentesp3.agents`)
| Agente | Rol en DBA Lab | Responsabilidad |
| :--- | :---: | :--- |
| **`SantaAgent`** | `SANTA` | Inicia la convocatoria (`CFP`), crea el `run` (`POST /api/v1/runs`), valida al voluntario (`grid.rescue.validate`), comunica el `runId` (`ACCEPT_PROPOSAL`/`REJECT_PROPOSAL`) y verifica la entrega final (`grid.rescue.deliver`) respondiendo exactamente `HoHoHo!`. |
| **`BuscadorAgent`** | `PRINCIPAL` | Se postula como voluntario (`PROPOSE`), usa siempre al Elfo para hablar con Santa, transmite el `runId` a Rudolph, navega por los 8 renos y la cabaña conservando su `MentalMap` y declara la entrega. Entiende `HoHoHo!` directamente sin traductor. |
| **`RudolphAgent`** | `RUDOLPH` | Recibe el `runId` del Buscador (sin traducción), activa el primer objetivo (`FIRST`), confirma cada recogida (`CONFIRM`) y entrega secuencialmente las coordenadas de los 8 renos y de la cabaña (`grid.rescue.objective`). |
| **`ElfoTraductorAgent`** | *(solo JADE)* | Traduce bidireccionalmente entre Generación Z y finlandés conservando íntegro el cuerpo del mensaje. No accede a DBA Lab. |

### 2. Reglas de Idioma FIPA ACL (`RescueProtocol`)
* **Generación Z (Buscador):** `Bro <cuerpo> En Plan`
* **Para Santa (Finlandés):** `Rakas Joulupukki <cuerpo> Kiitos`
* **De Santa (Finlandés):** `Hyvää joulua <cuerpo> Nähdään pian`
* **Despedida final de Santa:** `HoHoHo!` *(sin inicio ni fin, entendida directamente por el Buscador)*
* **Comunicación con Rudolph:** directa en JSON estructurado, sin traducción.

### 3. Diagrama de Secuencia FIPA ACL
```mermaid
sequenceDiagram
    participant S as SantaAgent (SANTA)
    participant B as BuscadorAgent (PRINCIPAL)
    participant E as ElfoTraductorAgent (JADE)
    participant R as RudolphAgent (RUDOLPH)
    participant D as DBA Lab API

    S->>B: CFP (Hyvää joulua Volunteer needed... Nähdään pian)
    B->>E: REQUEST (traducir CFP)
    E-->>B: INFORM (Bro Volunteer needed... En Plan)
    B->>E: REQUEST (Bro I volunteer. En Plan)
    E-->>B: INFORM (Rakas Joulupukki I volunteer. Kiitos)
    B->>S: PROPOSE (Rakas Joulupukki I volunteer. Kiitos)
    S->>D: POST /runs + grid.rescue.validate
    D-->>S: ACTIVE (runId)
    S->>B: ACCEPT_PROPOSAL (Hyvää joulua Accepted runId=X. Nähdään pian)
    B->>E: REQUEST (traducir ACCEPT_PROPOSAL)
    E-->>B: INFORM (Bro Accepted runId=X. En Plan)

    B->>R: REQUEST (START_MISSION, runId=X)
    R-->>B: AGREE
    R->>D: grid.rescue.next-objective(FIRST) + grid.rescue.objective
    R-->>B: INFORM (REINDEER #1)

    loop Renos 1..8
        B->>D: grid.position / grid.bumpers / grid.energy + grid.move.*
        B->>R: REQUEST (CONFIRM_REINDEER, objectiveId)
        R-->>B: AGREE
        R->>D: grid.rescue.next-objective(CONFIRM) + grid.rescue.objective
        R-->>B: INFORM (siguiente REINDEER o CABIN)
    end

    B->>D: Navegar hasta CABIN
    B->>E: REQUEST (Bro Arrived at cabin with all reindeer. En Plan)
    E-->>B: INFORM (Rakas Joulupukki Arrived at cabin... Kiitos)
    B->>S: REQUEST (Rakas Joulupukki Arrived at cabin... Kiitos)
    S->>D: grid.rescue.deliver
    D-->>S: SUCCEEDED (RESCUE_DELIVERED)
    S-->>B: INFORM (HoHoHo!)
    B->>R: CANCEL (cierre limpio)
    B->>E: CANCEL (cierre limpio)
```

### 4. Navegación Escalable (`MentalMap` + `PathPlanner`)
* El `MentalMap` persiste durante toda la misión (los 8 renos + la cabaña).
* `PathPlanner` aplica **heurística híbrida**:
  * **BFS cacheado** rodeando muros conocidos cuando el rectángulo de búsqueda cabe en memoria (ej. `M1 100×100`), evitando embudos y barreras en U.
  * **Cambio automático a Manhattan $O(1)$** en mapas masivos (`M2 1.000×1.000`, `M3 10.000×10.000`) con $A^*$ restringido exclusivamente a celdas conocidas `FREE` (Fronteras).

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

```bash
# 1. Compilar y ejecutar todos los tests unitarios + test de integración JADE
./run.sh test-unit

# 2. Probar el sistema completo de 4 agentes JADE + GUI en simulador offline (sin VPN)
./run.sh sim 1   # Escenario 15x15 (Rovaniemi)
./run.sh sim 2   # Escenario 25x25 (Laberinto Ártico)
./run.sh sim 3   # Escenario 100x100 (Escala M1)

# 3. Verificar conexión y listar retos RESCUE en DBA Lab (requiere red UGR / VPN)
./run.sh test

# 4. Ejecutar misión real contra DBA Lab (con GUI Swing en tiempo real)
./run.sh rescue 1

# (Opcional) Despliegue en 2 terminales con Main-Container JADE persistente:
./run.sh server     # Terminal 1
./run.sh rescue 1   # Terminal 2
```
