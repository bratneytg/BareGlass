# Vibración sincronizada

Mueve un aparato compatible con [Intiface Central](https://intiface.com/central) al ritmo del video. Está **apagada por defecto**: apagada no analiza, no conecta y no gasta datos.

## Uso
1. *Inicio → Vibración sincronizada* y activar «Usar la vibración».
2. En el mismo móvil, abrir Intiface Central, encender el aparato y pulsar iniciar. Volver y pulsar «Conectar».
3. Ver cualquier video como siempre. En el menú VR aparece el botón «Vibra»; en los ajustes del visor está el resto (adelanto, usar o guardar un funscript).
4. «Preparar la vibración sin verlo» analiza el enlace entero en segundo plano.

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
