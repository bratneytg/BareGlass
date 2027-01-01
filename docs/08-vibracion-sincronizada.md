# Vibración sincronizada

Mueve un aparato compatible con [Intiface Central](https://intiface.com/central) al ritmo del video. Está **apagada por defecto**: apagada no analiza, no conecta y no gasta datos.

## Uso
1. *Inicio → Vibración sincronizada* y activar «Usar la vibración».
2. En el mismo móvil, abrir Intiface Central, encender el aparato y pulsar iniciar. Volver y pulsar «Conectar».
3. Ver cualquier video como siempre. En el menú VR aparece el botón «Vibra»; en los ajustes del visor está el resto (adelanto, usar o guardar un funscript).
4. «Preparar la vibración sin verlo» analiza el enlace entero en segundo plano.

## Pausa
Al pausar (o si el vídeo se queda cargando) el aparato se para al momento: se borra lo que estuviera en cola, se le manda quedarse **en la posición en la que está** (algunos aparatos de vaivén terminan el recorrido aunque reciban «parar») y después la orden de paro. Al reanudar se recoloca despacio.

## Registro en pantalla
*Vibración → Registro* o *⚙ en el visor → Registro en pantalla*. Cuenta en frases qué hace la app, con colores: · información, ✓ bien, ⚠ aviso, ✗ error, 💡 consejo (cada consejo sale una sola vez).
- **Aparato**: conexión con Intiface, qué aparato y qué sabe hacer (vaivén, vibración, lo que BareGlass aún no usa), cortes.
- **Análisis**: si se reutiliza un análisis guardado, calidad a la que se lee el vídeo, por dónde va, velocidad (× tiempo real), tiempo restante, pausas para ahorrar datos, reintentos y errores.
- **Script**: puntos generados, vaivenes por minuto, tiempo de cálculo; aviso si no hay movimiento repetido.
- **Vídeo / Sincronía**: reproducir, pausar, saltos y, cada 5 s, cuántas órdenes se han mandado o por qué no.

En VR se dibuja una copia por ojo para leerlo con las gafas puestas. Se guarda solo en memoria (últimas 800 líneas) y se puede ver entero, copiar o compartir.

## Progreso
Al preparar un script hay una barra con el porcentaje analizado, la velocidad y el tiempo que falta, en Inicio, en *Vibración*, en los ajustes del visor y en la notificación.

## Cómo funciona
| Pieza | Qué hace |
|---|---|
| `Media.kt` | Una sola forma de abrir el video (Referer, HLS, redirecciones) para el visor y el análisis |
| `haptics/ScoutRenderer` | Segundo ExoPlayer sin imagen que descodifica por delante del visor. En HLS/DASH pide la calidad más baja |
| `haptics/MotionField`, `MotionAnalyzer` | Movimiento por bloques → una señal de vaivén. Sin IA y sin filtros de contenido |
| `haptics/Scripter` | Señal → funscript, con velocidad máxima |
| `haptics/MotionLog`, `ScriptStore` | Tramos analizados, guardados en la zona privada (nombre = hash). Al volver a un video sigue donde iba |
| `haptics/Haptics` | Análisis, ajustes y conexión. Vive en el proceso, no en una pantalla |
| `haptics/HapticService` | Servicio en primer plano: análisis y reproducción con la pantalla apagada |

- Al ver un video, el análisis va como mucho 3 minutos por delante y cede la red si el visor se queda sin datos.
- Un salto a una zona sin analizar tarda unos segundos en tener vibración.
- En un `.mp4` directo no hay calidad baja: el análisis descarga el archivo otra vez.

## Límites
Emisiones en directo, videos con DRM y servidores que solo admiten una conexión. Detecta movimiento repetido, no entiende la escena.

## Pruebas
`gradle testDebugUnitTest` y `gradle connectedDebugAndroidTest` (el CI usa un emulador, un servidor web y un aparato simulados).
