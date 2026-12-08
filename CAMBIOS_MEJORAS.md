# Resumen de mejoras aplicadas (`mejoras-velocidad-distbug`)

Este documento detalla las optimizaciones de rendimiento, robustez ante fallos de red, planificación en mapas grandes y ajustes de interfaz implementados en esta rama sobre la versión base de `main`.

> **Nota de compatibilidad:** No se ha modificado el protocolo FIPA ACL ni las reglas lingüísticas en `RescueProtocol` y `ElfoTraductorAgent`; la secuencia completa con Santa, Rudolph, Buscador y Elfo sigue cumpliendo íntegramente los guiones de la Práctica 3.

---

## 1. Aceleración de red (~2,5× más rápido: de 4 peticiones/paso a 1–2)

En mapas grandes (`M2` y `M3`), el cuello de botella real es la latencia de red por petición HTTP (~75–100 ms por petición). Consultar siempre los 3 sensores en cada paso más el movimiento suponía 4 peticiones síncronas (~485 ms/paso ≈ 2,06 pasos/s).

* **`RescueBackend`, `DbaRescueBackend` y `DbaClient`:**
  * Se añadió `principalReadSensorsSelective(...)` para leer únicamente los sensores necesarios en cada paso en lugar de consultar siempre `grid.position`, `grid.bumpers` y `grid.energy`.
  * Se configuró explícitamente `HttpClient.Version.HTTP_1_1` en `DbaClient` para reutilizar conexiones *keep-alive* de forma limpia con `orca.ugr.es:8080`.
* **`MentalMap`:**
  * Se añadió `getCachedBumpers(GridPosition pos)` para reconstruir los `bumpers` directamente desde el mapa mental cuando los 4 vecinos de la celda ya se conocen (`countUnknownNeighbors(pos) == 0`), evitando peticiones HTTP en zonas ya exploradas.
* **`BuscadorAgent`:**
  * Mantiene `cachedPosition` y `cachedEnergy` localmente tras cada movimiento confirmado como `APPLIED`.
  * Solo consulta `grid.position` y `grid.energy` al inicio del run, al alcanzar cada objetivo (confirmación oficial con el servidor antes de avisar a Rudolph o Santa, previniendo `RESCUE_WRONG_POSITION`) o cuando un movimiento no se aplica (`sensorResyncNeeded = true`).
  * Solo consulta `grid.bumpers` al entrar en una celda con vecinos aún desconocidos.

**Resultado:** se pasa de 4 peticiones/paso a **2 peticiones/paso** en celdas nuevas (`grid.bumpers` + `grid.move.*`) y **1 petición/paso** en celdas ya rodeadas (`grid.move.*`), alcanzando ~5 pasos/s.

---

## 2. Robustez ante errores HTTP y cierre limpio del protocolo FIPA

* **`RunControl`:**
  * Se añadieron `isApplied()` e `isRejected()` para distinguir respuestas HTTP `200` cuyo `actionStatus` es `"APPLIED"` frente a `"REJECTED"` aunque `runStatus` siga `ACTIVE`.
* **`DbaClient`:**
  * **Reintentos ante `409 RUN_BUSY`:** hasta 3 intentos con espera progresiva (`250 ms × intento`) cuando el servidor devuelve `409 RUN_BUSY`.
  * **Recuperación corregida ante `503 RESULT_UNCONFIRMED` (`recoverParticipantAction`):**
    * Comprueba también `objectiveId` en acciones `CONFIRM` para no confundir confirmaciones entre renos distintos.
    * Sondea `/actions/{actionId}` hasta 20 veces (pausas de 300 ms) si la acción sigue en `STARTED`, fallando de forma explícita si nunca concluye.
    * Gestiona respuestas `404` en `/actions/last` si el participante aún no tenía acciones registradas.
    * Si verifica que la acción **no llegó a registrarse** y el run sigue `ACTIVE`, ya no devuelve `getRunStatus()` como si hubiera tenido éxito: devuelve un `RunControl` marcado como `REJECTED` (`ACTION_NOT_REGISTERED`) para que el agente resincronice o aborte de forma segura.
* **`SantaAgent`:**
  * Verifica `isApplied()` tanto al validar al candidato (`grid.rescue.validate`) como al confirmar la entrega (`grid.rescue.deliver`).
  * Acepta `CANCEL`/`FAILURE` mientras espera la propuesta (`step 1`) para evitar bloqueos si el Buscador aborta antes de enviar el `PROPOSE`.
* **`RudolphAgent`:**
  * Verifica `!ctrl.isApplied()` tras `FIRST` y `CONFIRM` para no incrementar `confirmedReindeer` ni avanzar de estado si DBA Lab rechaza una acción.
* **`BuscadorAgent`:**
  * Si un movimiento no devuelve `APPLIED`, resincroniza los sensores oficiales y replanifica sin contabilizar un paso falso.
  * Si aborta en `step 0`, envía el `CANCEL` a Santa dentro de `CONV_SANTA_MISSION` (en lugar de `CONV_SANTA_DELIVERY`) para garantizar un cierre limpio sin bloqueos.

---

## 3. Planificación escalable para mapas grandes (M2 y M3)

Durante las pruebas iniciales en `M2` (`1000 × 1000`) se detectó un "efecto cortacésped" en $A^*$ Manhattan frente a muros cóncavos o en U grandes (por ejemplo, en el Reno #6 pasó de 280 de distancia Manhattan a 1.664 pasos reales y 349.611 nodos expandidos): al descubrir fronteras internas con menor `h` que rodear el muro, el agente hacía barridos de punta a punta en $O(W^2)$.

* **`PathPlanner`:**
  * Se redujo `BFS_MAX_BOUNDING_AREA` de `160_000` a `40_000`: los mapas de escala `M1` (`100 × 100`) mantienen el BFS exacto, mientras que `M2` y `M3` entran directamente en modo Manhattan $O(1)$ sin realizar cálculos BFS enormes.
  * En modo Manhattan (`!bfsActive`):
    * Se ponderó la función de evaluación de $A^*$ como $f = 3g + 2h$ (admisible y consistente al equivaler a $g + \frac{2}{3}h$).
    * Se añadió un modo de escape **DistBug** (seguimiento de pared con mano fija): cuando todas las direcciones que reducen la distancia Manhattan están bloqueadas, el buscador bordea el obstáculo manteniendo la mano en la pared hasta encontrar una celda libre que reduzca estrictamente el mejor `h` observado (`h < wallFollowBestH`), con detección de vueltas completas de 360° en $O(1)$ como respaldo hacia $A^*$.

---

## 4. Optimizaciones de GUI, arranque y tests

* **`RescueMonitorGui`:**
  * Se añadió limitación de refresco (`GUI_MIN_REFRESH_MS = 200 ms`) en `onGridStep` para no bloquear el hilo del buscador.
  * En mapas grandes (`> 140` celdas de ancho o alto), solo copia para renderizar una ventana local de `±50` celdas alrededor del agente en lugar de clonar todo el `HashMap` del mapa en cada paso.
* **`Main` y `DbaClient`:**
  * `Main` pasa la lista `challenges` ya descubierta a `client.resolveRescueChallenge(challenges, arg2)`, evitando repetir todas las peticiones `GET /api/v1/challenges/{id}` al arrancar.
* **`PathPlannerScalabilityTest`:**
  * Se añadieron dos nuevos tests de muros cóncavos en U en un mundo `10.000 × 10.000` (`testLargeConcaveUWallNoPingPongInManhattanMode` y `testDoubleConcaveWallsInManhattanMode`).

---

## Resultados verificados

| Comprobación | Resultado |
| :--- | :--- |
| `./run.sh test-unit` | **10/10 tests en verde** (`Failures: 0, Errors: 0`) |
| **M2 (`1000 × 1000`) antes vs. después** | **`SUCCEEDED` (`RESCUE_DELIVERED`)** · Pasos totales: `6.750` → **`6.566`** · Reno #6: `1.664` → **`310`** pasos · Nodos A\* expandidos: `349.611` → **`16.115` (-95,4%)** · Velocidad de red: `~2,06` → **`~5,09 pasos/s` (~2,5×)** |
