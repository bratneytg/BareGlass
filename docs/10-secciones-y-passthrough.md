# Secciones de Inicio y Passthrough AR

## Tres tipos de vídeo
Arriba en Inicio eliges qué vas a ver. La app lo recuerda y abre el visor con los ajustes ideales para ese tipo:

| Sección | Modo | Ajustes ideales |
|---|---|---|
| 🎬 Normales | 2D en el móvil, sin gafas | Imagen entera, sin corrección de lente ni seguimiento de cabeza. El formato siempre es 2D (los archivos del móvil detectan solos si son 3D). |
| 🥽 VR | VR Cardboard con seguimiento de cabeza | Pantalla curva de cine, zoom 100 %, altura 135 %, corrección de lente normal. |
| 🪟 Passthrough AR | VR con la cámara trasera de fondo | Pantalla plana del tamaño de una tele grande (zoom 62 %), sin estirar, mundo a escala real, pantalla opaca. |

- Cada tipo guarda sus propios ajustes (`ViewProfile`, preferencias `player_normal`, `player_vr` y `player_ar`). Lo que cambies en el ⚙ del visor se queda para ese tipo y no afecta a los otros. «↺ Ajustes ideales» lo devuelve al principio.
- El modo del visor lo fija el tipo. Cambiarlo dentro del vídeo vale solo para esa vez.
- En VR y AR se elige el formato (2D, 3D lado a lado, arriba-abajo, comprimido o Auto). Cada sección recuerda el suyo.
- Los ajustes de antes (un solo perfil) pasan al perfil VR la primera vez.
- «Vídeos de mi móvil» (abrir un archivo y los recientes) está al final y abre con la sección elegida.
- ⚙ en la cabecera → **Ajustes generales**: mando, gestos, voz, sala oscura, sonido que gira, intensidad, vibración con el sonido y cola de preparación. Ya no están dentro del vídeo.

## Passthrough AR
Con el móvil en las gafas, la cámara trasera enseña tu habitación y la pantalla del vídeo flota en ella, quieta en su sitio cuando giras la cabeza. Está en la sección 🪟 y también como modo en el ⚙ del visor («Modo: Passthrough AR»).

**Cámara (`PassthroughCamera`)**
- Elige la cámara trasera con más campo de visión. En móviles con zoom por debajo de 1× (Pixel 8 Pro: 0,5×), pide ese zoom, que activa el ultra gran angular y llena mejor la vista de las gafas.
- Usa una resolución con la misma forma que el sensor (no recorta el encuadre), hasta ~1440 px de ancho, y la frecuencia fija más alta disponible (hasta 60 fps).
- Apaga la estabilización (añade retraso y recorta) y usa reducción de ruido y nitidez en modo rápido.
- Calcula el campo de visión real con el tamaño del sensor, la focal y el zoom, para que el mundo se vea a escala real.
- Pide el permiso de la cámara al entrar en AR. Si se deniega, el vídeo sigue en VR.
- Se apaga al salir del visor, al ir a otra app o al cambiar a otro modo.

**Dibujo (`StereoRenderer`, shader de escena)**
- La cámara va pegada a la cabeza. Su imagen se proyecta con la dirección de la vista de cada píxel, antes de girar con la cabeza: así el mundo queda a escala y en su sitio. La pantalla del vídeo, en cambio, gira con el seguimiento de cabeza y queda fija en la habitación.
- Fuera del campo de la cámara se ve negro.
- La textura de la cámara llega derecha para el móvil en vertical (Android aplica el giro del sensor). Se gira según el giro de la pantalla (90° o 270°); girar el móvil de un apaisado al otro se corrige solo (se comprueba cada 0,3 s). Por si algún móvil la entrega distinta, está «Girar la cámara 180°».
- La sala oscura no se usa en AR.

**Quitar el fondo del vídeo (croma)**
Los vídeos passthrough se graban sobre un fondo liso (verde, azul o gris). En AR ese fondo se sustituye por la cámara en cada fotograma, en la GPU, mientras se reproduce: sin preparar nada antes, sin retraso, y también en directo.
- Color del fondo: se mide en cada fotograma con 7 puntos del borde del vídeo (esquinas de arriba, centro de arriba y laterales), con una media robusta que ignora los puntos que caen sobre la persona. Si cambia la luz, se adapta sola.
- Distancia de color en YCbCr. En verde y azul pesa poco el brillo (las sombras del croma no estorban). En gris pesa todo y el umbral es más estricto, porque el gris se parece más a la piel.
- Borde suave (suavizado ajustable) y eliminación del reflejo verde o azul en la piel y el pelo.
- «Automático» decide si el fondo es de color o gris según la saturación del color medido. También se puede forzar verde o gris, o apagarlo.
- ¿Procesado previo o en directo? En directo: recortar un croma es una operación por píxel que la GPU hace sobrada, y da el mismo resultado que procesarlo antes, pero sin esperas, sin volver a codificar el vídeo y también con enlaces en streaming. Un procesado previo solo compensaría para quitar un fondo que NO es liso (una habitación real), con segmentación por IA, demasiado pesada para hacerla en directo a resolución VR.

**Ajustes del visor, solo en AR**
| Ajuste | Para qué |
|---|---|
| Opacidad de la pantalla (20–100 %) | Ver la habitación a través del vídeo. |
| Tamaño de la habitación (60–160 %) | Calibrar la escala con tus lentes: ajústalo hasta que tu mano parezca de su tamaño real. |
| Brillo de la cámara (50–160 %) | Habitaciones oscuras o con mucha luz. |
| Quitar el fondo del vídeo | Automático (por defecto), verde, gris o no. |
| Cuánto fondo se quita / suavidad del borde / quitar el reflejo verde | Si desaparece parte de la persona, baja «cuánto»; si queda fondo, súbelo. |
| Girar la cámara 180° | Por si algún móvil entrega la cámara al revés. |

**Límites**
- Es passthrough mono: los dos ojos ven la misma imagen de la cámara, así que la habitación no tiene profundidad 3D (como en las gafas Cardboard con cámara). El vídeo 3D sí se ve en 3D.
- El retraso de la cámara depende del móvil, normalmente 50–100 ms: la habitación va un poco por detrás de la cabeza, pero la pantalla no.
