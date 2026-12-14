# Justificación del Protocolo FIPA ACL y Cambios Realizados

Este documento explica **por qué el protocolo de comunicación implementado es el correcto** según la especificación **FIPA ACL**, las diapositivas de **`Tema3-comunicacion.pdf`**, el tutorial **`Pr3.tutorialComunicacion.pdf`** y las correcciones indicadas en clase sobre la Práctica 3.

---

## 1. Resumen comparativo: Qué estaba mal antes vs. Qué se ha implementado ahora

| Aspecto | Implementación anterior (incorrecta) | Implementación actual (correcta) | Base teórica (`Tema 3` / Tutorial) |
| :--- | :--- | :--- | :--- |
| **Performativas usadas** | Se usaba `REQUEST` casi para todo (Elfo, Rudolph, entrega a Santa). | Se distingue la intención: `FIPA Contract Net` (`CFP` → `PROPOSE` → `ACCEPT_PROPOSAL` → `INFORM`) con Santa, `REQUEST`→`AGREE` único + `QUERY-REF`→`INFORM-REF` con el Elfo, y `FIPA Query` (`QUERY-REF`→`INFORM-REF`) con Rudolph. | **Tema 3, diaps. 12–13, 24, 39–42, 56–62, 68**: cada performativa expresa una intención comunicativa distinta. |
| **Continuación de conversaciones (`createReply`)** | Se creaban `new ACLMessage(...)` nuevos en cada turno con el Elfo, en cada reno con Rudolph y para hablar con Santa al final. | Se crea **un único `new ACLMessage` raíz por conversación**; todos los mensajes posteriores se crean con **`createReply()`** heredando `conversation-id`, `protocol`, `ontology`, `language` y enlazando `reply-with` ↔ `in-reply-to`. | **Pr3.tutorialComunicacion.pdf §3** y **Tema 3, diap. 22**: los mensajes deben ir en la misma secuencia, no como mensajes sueltos. |
| **Segunda charla con Santa (entrega en cabaña)** | Se abría una conversación artificial nueva (`conv-santa-delivery`) enviando un `REQUEST` nuevo a Santa. | Desaparece `conv-santa-delivery`. Al llegar a la cabaña, el Buscador **replica directamente al `ACCEPT_PROPOSAL` guardado** con `lastSantaMsg.createReply(INFORM)` dentro de `conv-santa-mission`. | **Tema 3, diaps. 58 y 61**: en Contract Net, tras `ACCEPT-PROPOSAL` el participante ejecuta la tarea y devuelve `INFORM` o `FAILURE` en la misma conversación. |
| **Conversación con el Elfo Traductor** | Se enviaba un `REQUEST` nuevo por cada frase traducida y, al final, un `CANCEL` al que el Elfo contestaba con `INFORM`. | **Un único `REQUEST` inicial** abre el servicio de traducción (Elfo responde `AGREE`); las 4 traducciones encadenan `QUERY-REF` → `INFORM-REF` con `createReply()`. | **Pr3.tutorialComunicacion.pdf §4** y **Tema 3, diaps. 26–27 y 39–42**: un `REQUEST` inicia el servicio; las consultas piden el texto traducido. |
| **Conversación con Rudolph** | 9 `REQUEST` nuevos con 9 `AGREE` + 9 `INFORM`, y estado extra esperando un `CANCEL` final tras `"HoHoHo!"`. | Protocolo **`FIPA_QUERY`**: `QUERY-REF` raíz (`START_MISSION`) seguido de 8 réplicas `createReply(QUERY-REF)` (`CONFIRM_REINDEER`), respondidos directamente con `INFORM_REF`. Al entregar la cabaña (`CABIN`), Rudolph finaliza solo. | **Tema 3, diaps. 39–42 y 68**: consultar coordenadas es una consulta de valor (`QUERY-REF` → `INFORM-REF`), sin `AGREE` repetidos. |
| **Uso de `CANCEL` y cierre de misión** | Se enviaba `CANCEL` también cuando la misión acababa con éxito (`"HoHoHo!"`), y los receptores contestaban mensajes extra. | **0 `CANCEL` en misiones exitosas.** `CANCEL` solo se envía si Santa rechaza la propuesta (`REJECT_PROPOSAL`) o hay un fallo/aborto en ruta, y el receptor cierra en silencio sin devolver mensajes extra. | **Tema 3, diap. 50** (y diap. 28 para `INFORM`): `CANCEL` solo anula acciones solicitadas que no deben continuar; `INFORM` final no exige acuse de recibo. |
| **Metadatos ACL** | Faltaban `ontology` y `language` en los mensajes. | Todos los mensajes raíz fijan `ontology = "dba-rescue-ontology"` y `language` (`"finnish-genz"` o `"application/json"`), propagados automáticamente por `createReply()`. | **Tema 3, diaps. 19–22**: parámetros obligatorios/contextuales de un mensaje FIPA ACL. |

---

## 2. Por qué se ha realizado cada decisión en detalle

### A. No utilizar siempre `REQUEST` (elegir la performativa según el acto de habla)
En FIPA ACL (*Tema 3, diaps. 11–13 y 68*), una performativa no es un mero nombre técnico, sino el **acto ilocutivo** que realiza el agente:
- **`CFP` / `PROPOSE` / `ACCEPT_PROPOSAL` / `REJECT_PROPOSAL` / `INFORM`** (*Santa ↔ Buscador*): Santa no ordena a ciegas; busca un voluntario que cumpla el requisito de haberse portado bien, evalúa su candidatura en DBA Lab y, si la acepta, el Buscador ejecuta el rescate y comunica el resultado con `INFORM`. Eso es exactamente **FIPA Contract Net** (*Tema 3, diaps. 56–62*).
- **Un único `REQUEST` → `AGREE` + `QUERY-REF` → `INFORM-REF`** (*Buscador ↔ Elfo*): solo se solicita una vez mediante `REQUEST` la activación/apertura del servicio de traducción (*«al elfo un request»*). Una vez aceptado con `AGREE`, cada petición de traducción pregunta cuál es el texto equivalente en el otro idioma, por lo que encaja como consulta de valor **`QUERY-REF` → `INFORM-REF`** (*Tema 3, diaps. 39–42*).
- **`QUERY-REF` → `INFORM-REF`** (*Buscador ↔ Rudolph*): el Buscador no pide a Rudolph que ejecute el rescate, sino que **le pregunta las coordenadas del objetivo actual** y actualiza el progreso para obtener el siguiente punto. Responder directamente con `INFORM-REF` evita enviar 9 pares artificiales `REQUEST`/`AGREE` idénticos.

### B. Crear el mensaje previo una sola vez y continuar siempre con `createReply()`
El tutorial oficial (`Pr3.tutorialComunicacion.pdf §3`) lo deja explícito:
> *"El mensaje debe ir en la misma secuencia de mensajes, y no como un mensaje nuevo. Esto hace que se pueda seguir la traza de toda la conversación. Para ello, se puede hacer uso del método `createReply()` del mensaje."*

Por eso en nuestra arquitectura:
1. Solo existen **3 `new ACLMessage(...)`** en toda la ejecución de la misión:
   - El `CFP` inicial de `SantaAgent` en `conv-santa-mission`.
   - El `REQUEST` inicial de apertura de `BuscadorAgent` al Elfo en `conv-elf-translation`.
   - El `QUERY_REF` inicial (`START_MISSION`) de `BuscadorAgent` a Rudolph en `conv-rudolph-rescue`.
2. Todo mensaje posterior en cualquiera de esas 3 conversaciones nace de `ultimoMensajeRecibido.createReply(...)`. De ese modo JADE copia `conversation-id`, `protocol`, `ontology`, `language` y enlaza automáticamente `in-reply-to` con el `reply-with` anterior, haciendo trazable toda la cadena de diálogo en `AclLogger` y en el Sniffer de JADE.

### C. Réplica al último `ACCEPT_PROPOSAL` al volver a hablar con Santa
Cuando el Buscador completa los 8 renos y llega a la cabaña, vuelve a comunicarse con Santa. En vez de abrir otra conversación (`conv-santa-delivery`) con un `REQUEST` nuevo:
- `BuscadorAgent` conservó en `lastSantaMsg` el mensaje `ACCEPT_PROPOSAL` con el que Santa le adjudicó la misión (`runId`).
- Al llegar a la cabaña, envía **`lastSantaMsg.createReply(ACLMessage.INFORM)`** con el texto traducido `"Rakas Joulupukki Arrived at cabin with all reindeer. Kiitos"`.
- Así se mantiene **una única conversación `conv-santa-mission`** de principio a fin, encadenando `CFP → PROPOSE → ACCEPT_PROPOSAL → INFORM (entrega) → INFORM ("HoHoHo!")`, exactamente como muestra el diagrama de *Contract Net completo* en la diapositiva 61 de `Tema3-comunicacion.pdf`.

### D. `CANCEL` reservado exclusivamente para fallos, rechazos o abortos
Según la diapositiva 50 de `Tema3-comunicacion.pdf`, `CANCEL` significa que *"el emisor comunica que ya no desea la ejecución de una acción previamente solicitada"*.
- Cuando la misión **termina con éxito** (`"HoHoHo!"`):
  - **Rudolph** ya terminó su labor al enviar el `INFORM_REF` de la cabaña (`CABIN`), por lo que ejecuta `doDelete()` de forma autónoma.
  - **Santa** termina limpiamente tras enviar el `INFORM` final `"HoHoHo!"`.
  - **El Buscador** recibe `"HoHoHo!"` (que según *Tema 3, diap. 28* no requiere acuse de recibo) y finaliza sin enviar ningún `CANCEL`.
  - **El Elfo** no recibe ningún `CANCEL` en éxito (y no envía mensajes sobrantes).
- Cuando la misión **falla o es rechazada** (`REJECT_PROPOSAL`, falta de energía, error de red o `FAILURE` en la entrega):
  - Solo entonces el Buscador envía `CANCEL` (vía `createReply(ACLMessage.CANCEL)`) a los agentes que sigan activos, y estos cierran su `Behaviour` directamente con `doDelete()` **sin devolver mensajes innecesarios** de confirmación.

---

## 3. Cómo verificarlo automáticamente

Ejecutando `./run.sh test-unit`, la clase `RescueSquadIntegrationTest` comprueba sobre una plataforma JADE real en memoria que:
1. En el escenario de éxito (`testFullFourAgentJadeRescueMission`):
   - Se registran **0 mensajes `CANCEL`**.
   - Se envía **exactamente 1 `REQUEST`** y **1 `AGREE`** al Elfo, seguidos de 4 pares `QUERY-REF` / `INFORM-REF`.
   - Con Rudolph hay **9 pares `QUERY-REF` / `INFORM-REF`** y **0 `REQUEST` / `AGREE`**.
   - El Buscador declara la entrega a Santa con **`INFORM`** en `conv-santa-mission` (y 0 `REQUEST` a Santa).
   - Santa responde **`INFORM`** con `"HoHoHo!"` en `conv-santa-mission` y nunca se llama al Elfo para traducir `"HoHoHo!"`.
2. En el escenario de rechazo (`testCandidateRejectionCleanShutdown`):
   - Tras `REJECT-PROPOSAL`, el Buscador sí envía **`CANCEL`** a Rudolph y al Elfo.
   - El Elfo cierra sin devolver ningún `INFORM` adicional tras el `CANCEL`.
