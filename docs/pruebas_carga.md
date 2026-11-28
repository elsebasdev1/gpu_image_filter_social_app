# Pruebas de carga, estrés y recuperación — resultados en local

Plan, escenario y herramientas: [loadtest/README.md](../loadtest/README.md). Evidencias (informes automáticos, CSV por nivel, recursos y entorno): [docs/evidencia/carga-local/](evidencia/carga-local/).
Los registros por procesamiento (`jobrec_*.log`, ~30 000 líneas por corrida), los volcados de la base (`db_jobs.csv`), los logs del servicio GPU y las gráficas se generan en `loadtest/results/<corrida>/` y no se versionan (son grandes o imágenes).

## 1. Resumen

- **Corrección:** 29 855 procesamientos completados en la corrida oficial (`local-2`), todos descargados y comparados con su hash pre-validado: **0 resultados distintos**, **0 errores**, **0 timeouts** y **0 rechazos 429**. Las métricas GPU guardadas en PostgreSQL coincidieron con el log del servicio GPU en **29 855 de 29 855** casos (kernel, bloque, grid, hilos totales).
- **Capacidad:** el sistema completo se aplana en **≈ 30 procesamientos/s** de 1920×1080 (máximo medido: 31,2/s con 80–100 usuarios). Hasta ~20 usuarios el tiempo completo es ≈ 135 ms; con 60 usuarios, ≈ 0,9–1,1 s (mediana); con 120, 2,7 s; con 160, p95 de 6,2 s.
- **Degradación y fin del estrés:** al aumentar los usuarios no suben los errores, sube la **espera**: el sistema es cerrado (cada usuario espera su resultado), así que a partir de ~60 usuarios el rendimiento ya no crece y el tiempo crece de forma lineal. El estrés terminó en el nivel de **160 usuarios** por la condición «p95 > 5 000 ms», declarada antes de la prueba.
- **Recuperación:** al bajar a 10 usuarios el sistema volvió a **133 ms de mediana, 152 ms de p95 y 8,8 procesamientos/s**, igual que al inicio (133 / 145 / 8,8), sin errores.
- **Dónde está el límite:** **no es la GPU.** El kernel dura 0,18–0,21 ms y la GPU no pasó del 21 % de utilización. El primer componente en saturarse es **Supabase Storage** (un solo hilo Node al 85–99 % de CPU): aislado, topa en 33–40 patrones/s, justo por encima del techo del sistema completo (28–31/s). El servicio GPU solo llega a 55/s.

## 2. Condiciones de la prueba

| | |
|---|---|
| Servidor | AMD Ryzen 9 6900HS (16 hilos), 30 GB RAM, Arch Linux, kernel 7.3.6 |
| GPU | NVIDIA GeForce RTX 3060 Laptop, 6 GB, driver 620.73.04, CUDA 13.5 (imagen con toolkit 13.4) |
| Software | Docker 29.10.1 / Compose 5.8.0; Python 3.12.3, PyCUDA 2026.1; OpenJDK 21, Spring Boot 3.5.16; nginx 1.27.5; PostgreSQL (Supabase 17.6) |
| Configuración efectiva | 2 réplicas del backend (pool de BD 15 c/u), 2 hilos de decodificación y 2 de codificación en el servicio GPU, cola GPU de 8, tiempo máximo en cola 120 s, 1 instancia de Storage, Postgres con 100 conexiones |
| Generador de carga | k6 2.4.0 **en la misma laptop** (compite por CPU con el sistema medido); red: loopback; RTT 0,03 ms; desfase de reloj generador–servidor: +5 ms |
| Escenario | efecto UPS, `intensity=0.8`, JPEG 1920×1080 (~300 KB), 4 imágenes distintas, 320 usuarios reales, pausa de 1 s entre fotos |
| Medición | desde el envío hasta tener el resultado **completo descargado y verificado**; consultas de estado a 100/150/250 ms y luego cada 500 ms |

Solo cuentan para latencia y procesamientos/s los procesamientos **exitosos** (estado `DONE`, descarga completa y hash idéntico al validado). Los rechazos 429 y los errores/timeouts se cuentan aparte y nunca como completados. Las métricas HTTP (por tipo de petición) y las del procesamiento completo se reportan por separado (`levels.csv`, `summary_*.json`).

## 3. Carga: tres niveles crecientes, repetida dos veces

Calentamiento aparte de 30 s con 5 usuarios (no se mezcla). Cada nivel: 10 s de subida y **120 s sostenidos**.

| Corrida | Usuarios | Iniciados | Completados | p50 ms | p95 ms | p99 ms | Proc./s | Errores | 429 |
|---|---|---|---|---|---|---|---|---|---|
| 1 | 10 | 1 056 | 1 056 | 133 | 145 | 290 | 8,8 | 0 | 0 |
| 1 | 30 | 2 557 | 2 557 | 344 | 736 | 1 057 | 21,3 | 0 | 0 |
| 1 | 60 | 3 429 | 3 429 | 1 129 | 2 067 | 2 399 | 28,4 | 0 | 0 |
| 2 | 10 | 1 050 | 1 050 | 135 | 235 | 312 | 8,7 | 0 | 0 |
| 2 | 30 | 2 681 | 2 681 | 322 | 704 | 771 | 22,2 | 0 | 0 |
| 2 | 60 | 3 612 | 3 612 | 911 | 1 715 | 1 823 | 30,0 | 0 | 0 |

**Consistencia entre repeticiones** (corrida 2 respecto a la 1): con 10 y 30 usuarios las medianas difieren +1,5 % y −6,4 % y los procesamientos/s −1,1 % y +4,2 %. Con 60 usuarios (zona de saturación) la mediana difiere −19 % (1 129 → 911 ms) y el rendimiento +5,6 %; en la primera campaña, descartada (ver §9), ese nivel dio 1 120 y 1 124 ms. Conclusión: los niveles bajos son reproducibles; **cerca de la saturación hay una variabilidad de hasta ~20 % en la mediana**, que hay que tener presente al interpretar ese nivel. El p95 con 10 usuarios (145 → 235 ms) refleja unos pocos valores atípicos de ~300 ms, no un cambio de tendencia.

Efecto de la carga: de 10 a 30 usuarios el rendimiento sube de 8,8 a ~22 procesamientos/s y la mediana de 133 a ~330 ms; de 30 a 60 el rendimiento sube solo a ~29 y la mediana se triplica.

## 4. Estrés: subida progresiva hasta la degradación

Niveles de 20 a 320 usuarios (10 s de subida y 60 s por nivel). **Condiciones de fin declaradas antes:** p95 del tiempo completo > 5 000 ms, o rechazos + errores + timeouts > 10 % (ambas evaluadas con 25 s de datos del nivel), o completar el último nivel (320, límite documentado: usuarios provisionados y capacidad del generador).

| Usuarios | Iniciados | Completados | p50 ms | p95 ms | p99 ms | Proc./s | Errores | 429 |
|---|---|---|---|---|---|---|---|---|
| 20 | 1 046 | 1 046 | 137 | 294 | 306 | 17,4 | 0 | 0 |
| 40 | 1 474 | 1 474 | 682 | 1 277 | 1 486 | 24,6 | 0 | 0 |
| 60 | 1 832 | 1 832 | 867 | 1 648 | 1 755 | 29,9 | 0 | 0 |
| 80 | 1 935 | 1 935 | 1 735 | 2 516 | 2 880 | 31,2 | 0 | 0 |
| 100 | 1 927 | 1 927 | 2 163 | 3 345 | 4 082 | 31,2 | 0 | 0 |
| 120 | 1 893 | 1 893 | 2 713 | 4 307 | 5 390 | 30,1 | 0 | 0 |
| 160 (cortado a los 25,8 s) | 645 | 638 | 4 424 | 6 221 | 6 550 | 24,7 | 0 | 0 |
| 200, 260, 320 | — | — | no alcanzados | | | | | |

- **Límite observado:** el rendimiento máximo es **31,2 procesamientos/s con 80–100 usuarios**; a partir de ahí cada usuario adicional solo añade espera (la mediana pasa de 1,7 s a 4,4 s entre 80 y 160 usuarios). El nivel 160 terminó por la condición de p95 (6,2 s > 5 s). Los 7 procesamientos «interrumpidos» de ese nivel son iteraciones que k6 cortó al abortar la prueba, no fallos del sistema (nginx no registró ningún 5xx y el backend, ningún aviso).
- **Rechazos controlados:** en la configuración por defecto **no hubo ningún 429**: la cola de la GPU nunca se llenó porque la admisión ya está limitada antes (2 decodificaciones simultáneas) y el sistema responde con **más espera, no con rechazos**. El mecanismo de 429 existe, se prueba en el e2e y se activó en el experimento con 6 hilos (§7.2).
- **Efecto del equipo generador:** no se aisló (mismo equipo). La CPU del anfitrión llegó al 58 % de media con 120 usuarios, así que el generador no saturó la máquina, pero comparte recursos con el sistema medido.

## 5. Recuperación

Después del estrés (15 s de pausa), 10 usuarios durante 180 s con el mismo escenario:

| Fase | Usuarios | p50 ms | p95 ms | Proc./s | Errores | 429 |
|---|---|---|---|---|---|---|
| Carga 1 (inicial) | 10 | 133 | 145 | 8,8 | 0 | 0 |
| Carga 2 (inicial) | 10 | 135 | 235 | 8,7 | 0 | 0 |
| **Recuperación** | 10 | **133** | **152** | **8,8** | **0** | **0** |

El sistema vuelve al comportamiento inicial y entrega a cada usuario su propio resultado (0 hashes distintos; 1 575 procesamientos en la ventana).

## 6. Dónde se va el tiempo

Medianas por nivel, unidas por `jobId` con las métricas GPU guardadas en PostgreSQL (tabla `gpu_metrics`):

| Escenario | Total (k6) | Servidor total | Cola GPU | GPU (copias+kernels) | Solo kernel | Codificar | Resto del servidor | Cliente (sondeo+descarga) |
|---|---|---|---|---|---|---|---|---|
| Carga 10 usuarios | 133 ms | 56 | 0,2 | 1,84 | **0,177** | 7,0 | 47 | 78 |
| Carga 30 usuarios | 344 ms | 231 | 0,2 | 2,52 | 0,178 | 10,3 | 214 | 138 |
| Carga 60 usuarios | 1 129 ms | 743 | 0,3 | 3,15 | 0,207 | 11,9 | 724 | 291 |
| Estrés 120 usuarios | 2 713 ms | 1 920 | 0,3 | 3,30 | 0,211 | 12,3 | 1 905 | 706 |

El tiempo de GPU (copias + kernel) es de 2–3 ms en todos los niveles y **no crece con la carga**; la espera en la cola de la GPU es de décimas de milisegundo. Todo el crecimiento está en «resto del servidor» (decodificar, subir/firmar/descargar en Storage, base de datos, backend y espera por esos recursos) y, en menor medida, en el cliente (más consultas y descargas concurrentes). **Limitación:** hoy no se mide por separado la decodificación, Storage y la base de datos dentro de ese «resto»; la atribución a Storage se apoya en CPU y sondas aisladas (§7), no en un cronometraje por etapa.

## 7. Identificación del cuello de botella

### 7.1 Evidencia de recursos (corrida oficial)

CPU media/pico por contenedor (100 % = un núcleo), en los niveles de carga y de estrés:

| Escenario | gpu-service | backend (c/réplica) | supabase-storage | supabase-db | GPU | Conexiones PG máx. | CPU del anfitrión |
|---|---|---|---|---|---|---|---|
| Carga 10 | 28/40 | 4/10 | 28/41 | 11/17 | 3 %/7 % | 62 | 10 % |
| Carga 60 | 107/176 | 21/39 | 75/107 | 35/78 | 10 %/20 % | 76 | 42 % |
| Estrés 100 | 125/183 | 28/42 | 76/106 | 43/73 | 10 %/19 % | 77 | 54 % |
| Estrés 120 | 132/184 | 31/44 | 75/111 | 44/56 | 10 %/20 % | 77 | 58 % |

La GPU está casi ociosa (10 % de media, 21 % de pico) y los backends están lejos de saturarse. `supabase-storage` trabaja con un 75 % de media y picos de 100 % o más (es un proceso Node de un solo hilo); `gpu-service` llega a ~190 % (dos núcleos) pero con media de ~130 %.

### 7.2 Sondas aisladas y experimentos A/B

Para no atribuir el límite solo por CPU, se midió cada componente por separado (`loadtest/probes/probe.sh`, detalle en [sondas.txt](evidencia/carga-local/sondas.txt)):

| Componente medido solo | Techo | CPU del componente |
|---|---|---|
| Servicio GPU (decodificar + GPU + codificar + leer resultado) | **55 procesamientos/s** | 190 % (2 núcleos) |
| Supabase Storage (2 subidas + firma + descarga por procesamiento) | **33–40 procesamientos/s** | 85–99 % (1 núcleo) |
| Storage con 2 instancias | 42–43 procesamientos/s | 55–79 % c/u |
| **Sistema completo** | **28–31 procesamientos/s** | — |

Dos experimentos con la misma prueba de estrés (sin abortar), cambiando una cosa a la vez:

| Usuarios | Base (2 hilos, 1 Storage) | 6 hilos decod./codif., 1 Storage | 2 hilos, **2 Storage** |
|---|---|---|---|
| 60 | 29,9/s · p50 867 · p95 1 648 | 22,0/s · p50 1 876 · p95 2 462 | 28,2/s · p50 1 120 · p95 1 866 |
| 100 | 31,2/s · p50 2 163 · p95 3 345 | 26,3/s · p50 3 031 · p95 3 611 | 34,2/s · p50 1 821 · p95 3 037 |
| 120 | 30,1/s · p50 2 713 · p95 4 307 | 27,6/s · p50 3 495 · p95 4 219 | 32,0/s · p50 2 560 · p95 4 516 |
| 160 | 24,7/s* · p50 4 424 · p95 6 221 | 27,8/s · p50 4 668 · p95 5 772 | 35,0/s · p50 3 367 · p95 4 834 |

\* nivel cortado a los 25,8 s por la condición de fin; los demás duran 60 s.

- **Hipótesis refutada:** subir los hilos de decodificación/codificación de 2 a 6 **empeoró** el sistema (22–29 frente a 30–31 procesamientos/s) y el `gpu-service` siguió topando en ~200 % de CPU. No se midió por qué empeora; una explicación posible (no verificada) es que más decodificaciones simultáneas lancen más subidas a Storage a la vez y alarguen su cola. Es el único caso en que se llenó la cola de la GPU: **8 rechazos 429** controlados (0,2 % en los niveles de 160 y 200) en los instantes de subida de usuarios.
- **Storage ×2** mejora de forma moderada: +10–15 % de procesamientos/s con 100–160 usuarios y −22 % de p95 con 160 usuarios. **Riesgo observado:** las conexiones a Postgres llegaron a **97–98 de 100** (con 1 instancia eran 76–77), así que escalar Storage consume el presupuesto de conexiones y obligaría a subir `max_connections`. Por eso **no se dejó como configuración por defecto**.

**Conclusión (verificada / no verificada):**
- Verificado: la GPU no limita (0,2 ms de kernel, 10 % de utilización, 2–3 ms por procesamiento); el servicio GPU aislado soporta casi el doble que el sistema completo; Storage aislado se satura en un núcleo en un rango que coincide con el techo del sistema; escalar solo el servicio GPU no ayuda.
- No verificado del todo: que Storage sea el **único** límite. Al duplicarlo la mejora fue parcial (el límite se desplaza hacia Postgres/gateway/generador) y no se instrumentó el tiempo por etapa. Se trata de una causa principal sustentada con tres evidencias, no de una prueba aislada de causa única.

## 8. Respuestas a las preguntas del informe

1. **¿Cómo cambian tiempos, p95, procesamientos/s y errores al aumentar la carga?** El tiempo mediano pasa de 133 ms (10 usuarios) a 0,9–1,1 s (60), 2,7 s (120) y 4,4 s (160); el p95 de 145 ms a 6,2 s. Los procesamientos/s suben de 8,8 a ~30 y se aplanan desde ~60–80 usuarios. **Los errores no aumentaron** (0 en todas las corridas oficiales): la degradación es de espera.
2. **¿Qué límite o degradación se observó y qué componente lo explica?** ≈ 30 procesamientos/s de 1920×1080; lo explica principalmente Supabase Storage (un solo hilo al 85–99 % de CPU y techo aislado de 33–40/s), con el servicio GPU como siguiente límite (55/s). La GPU no limita. Ver §7 para lo verificado y lo no verificado.
3. **¿Cómo se relaciona el tiempo GPU con el tiempo completo y la cola?** El tiempo GPU (2–3 ms) es ~2 % del tiempo completo con 10 usuarios y ~0,3 % con 60, y no crece con la carga; la espera en la cola de la GPU es de décimas de ms y no hubo cola llena en la configuración por defecto. Las demoras se deben al resto del servidor.
4. **¿Se recupera el servicio y mantiene la correspondencia usuario–solicitud–resultado?** Sí: tras el estrés vuelve a 133 ms de mediana y 8,8 procesamientos/s; en todas las corridas, 0 resultados distintos del hash validado de la imagen de cada usuario (4 imágenes distintas) y las métricas guardadas coinciden con los logs en el 100 % de los casos.
5. **¿Qué mejora concreta y qué limitaciones?** Mejora medida: 2 instancias de Storage (+10–15 % de rendimiento, −22 % de p95 con 160 usuarios) **junto con** subir `max_connections` de Postgres. Mejoras propuestas, no medidas: reducir operaciones de Storage por procesamiento (hoy 4 peticiones, 2 de ellas subidas de ~300–440 KB), medir el tiempo por etapa dentro de «resto del servidor» y probar un almacenamiento S3/MinIO. Limitaciones en §10.

## 9. Incidencias y corrección del método

- **Primera campaña (`local-1`), descartada para el estrés:** la regla de aborto usaba `delayAbortEval` de k6, que cuenta desde el inicio de la prueba y no del nivel. El estrés se abortó a los 8 s del nivel de 160 usuarios con solo 37 muestras, y k6 dejó 13 iteraciones a medias que parecían errores. nginx no registró 5xx y el backend ningún aviso: no eran fallos del sistema. Además k6 avisó de 200 000 series de métricas porque la URL con el `jobId` creaba una serie por trabajo. Se corrigió (el umbral se activa 25 s después de empezar cada nivel, las peticiones llevan una etiqueta `name` y las iteraciones interrumpidas se clasifican aparte) y se **repitió toda la campaña** (`local-2`) para mantener condiciones equivalentes. Los datos de `local-1` se conservan en la evidencia solo como referencia de los niveles de carga.
- **Sondeo inicial:** el primer piloto tenía un primer sondeo fijo a 500 ms que dominaba el tiempo medido (552 ms con carga casi nula). Se cambió a 100/150/250 ms y luego 500 ms.
- **Limpieza:** cada procesamiento deja ~0,7 MB en Storage; `loadtest/setup/cleanup.py` borra los archivos de los usuarios de prueba por la API de Storage (borrar filas por SQL está prohibido por Storage) y conserva el historial y las métricas.

## 10. Limitaciones

- El generador (k6) corrió en la misma laptop que el sistema: compite por CPU y la red es loopback. La ejecución en el home server (LAN) está preparada en el plan, pero no se ejecutó.
- Modelo de usuarios simultáneos con pausa (sistema cerrado): al saturarse, los usuarios esperan más y generan menos carga; no se midió una tasa de llegada fija.
- Una sola configuración de hardware y una imagen por usuario; un filtro (UPS) en 1920×1080. Los seis filtros se validan en las pruebas funcionales.
- Cerca de la saturación (60 usuarios) hay una variabilidad de ~20 % entre repeticiones.
- Las consultas de estado usan HTTP; la app real puede usar Realtime.
- No hay cronometraje por etapa dentro del servidor, por lo que la parte «resto del servidor» se atribuye con sondas y CPU, no con una medición directa.
