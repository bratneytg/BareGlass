# Inmersión

Opciones para ver sin quitarse las gafas ni tocar el móvil. **Todas vienen apagadas**: sin tocarlas, la app funciona exactamente igual que antes. Se activan en *⚙ del visor → ✨ Inmersión* o en *Vibración → ✨ Inmersión*.

## Control sin tocar el móvil
| Opción | Cómo se usa |
|---|---|
| 🎮 Mando Bluetooth o teclado | Play/Pausa, OK, Enter o espacio = pausa/sigue · ← → (o siguiente/anterior) = ±10 s · ↑ ↓ = intensidad · Menú/Select = centrar la pantalla. Vale para mandos de VR baratos, mandos de consola, teclados y los botones de unos auriculares Bluetooth (sesión multimedia). |
| 🔊 Botones de volumen = intensidad | Volumen + / − suben o bajan la intensidad del aparato en vez del volumen (muchos mandos de VR solo tienen esos botones). Mantener pulsado repite. |
| 🙆 Gestos con la cabeza (VR) | Dos asentimientos seguidos = pausa/sigue. Ladear la cabeza hacia el hombro derecho (o izquierdo) y mantener ~0,6 s = más (o menos) intensidad. La postura de reposo se adapta sola: tumbado o de lado no dispara nada, y mirar abajo un rato (para abrir el menú) no cuenta como asentimiento. |
| 🎙 Órdenes de voz | «pausa», «sigue», «más fuerte», «más suave», «adelante», «atrás», «centrar». Pide el permiso del micrófono al activarla. Usa el reconocimiento del propio móvil si lo tiene (sin internet). Solo acepta frases de hasta 3 palabras para que el diálogo del vídeo no cuele como orden; con auriculares funciona mejor. |
| 📳 Intensidad del aparato | 25–200 %. Escala la vibración y abre o cierra el recorrido alrededor del centro. Se cambia en marcha con el mando, la cabeza, la voz o la barra; la vibración en curso se reenvía al momento. |

Cada orden muestra un aviso grande en el centro (uno por ojo en VR) y queda en el registro (área «Control»).

## Vibración con el sonido
*🎵 Vibración con el sonido: no / 25 % / 50 % / 75 % / solo el sonido*. Mezcla el ritmo del audio (con más peso para los graves) con la vibración del script. Funciona también sin script, por ejemplo en directo. Solo cambia la vibración, no el vaivén.
- El audio del vídeo pasa por un medidor (`haptics/AudioMeter`) camino del altavoz, sin modificarlo. No usa el micrófono.
- Cada 20 ms guarda el nivel con su momento del vídeo. Como el audio se procesa un poco antes de oírse, el nivel ya está listo cuando toca (y se respeta el adelanto del aparato).
- Se ajusta solo al volumen de cada vídeo: cuentan los golpes, no lo alto que esté grabado.
- El medidor se engancha al abrir el visor si la vibración está activada.

## Zona automática
*Vibración → Zona a seguir: automática*. En cada tramo de 6 s mide cuánto se repite el movimiento de cada bloque de la imagen (parecido consigo mismo desplazado 0,3–2 s) y elige la zona (½ del ancho × 60 % del alto) más rítmica. El resto de la imagen cuenta muy poco. Solo cambia de zona si otra es claramente mejor (25 %), y el registro dice qué parte sigue («abajo, en el centro»…). Los análisis con zona automática se guardan aparte de los de otras zonas.

## Preparar al guardar un enlace
*Vibración → ✨ Inmersión → 📥 Preparar la vibración al guardar un enlace*. Al pulsar «Guardar» en Inicio, el enlace entra en una cola que prepara la vibración en segundo plano, de uno en uno. «Preparar ya todos mis enlaces guardados» mete en la cola todos los que tengas.
- La cola se para mientras el visor está abierto (la red es para ver) y sigue al cerrarlo.
- Si otro vídeo pasa delante, lo que se estaba preparando se retoma después sin perder lo analizado.
- Sobrevive a cerrar la app. «Cancelar la preparación» la vacía.

## Sala de cine y sonido (VR)
| Opción | Qué hace |
|---|---|
| 🌌 Sala de cine oscura | Alrededor de la pantalla, en vez de negro: un halo con el color del borde más cercano, el suelo iluminado por la pantalla y su reflejo en un suelo pulido (invertido, como en un cine). Todo se calcula en el shader de la escena, sin coste cuando está apagada. |
| 🎧 Sonido que gira con la cabeza | Al girar la cabeza a la derecha la pantalla queda a la izquierda y se oye más por el oído izquierdo (+3 dB / −12 dB a 90°), y algo más bajo de espaldas. Usa `DynamicsProcessing` de Android (9+) sobre el sonido del propio vídeo, aplicado justo antes del altavoz: responde al momento y no pide permisos. Con auriculares se nota mucho más. |

## Piezas
| Archivo | Qué hace |
|---|---|
| `Immersion.kt` | Ajustes (todo apagado por defecto) |
| `ImmersionUi.kt` | El bloque de ajustes, igual en el visor y en Vibración; permiso del micrófono |
| `HeadGestures.kt` | Reconoce asentimientos y ladeos a partir del giroscopio |
| `VoiceCommands.kt`, `VoiceControl.kt` | Órdenes de voz y escucha continua |
| `SpatialAudio.kt` | Reparto del sonido entre oídos según el giro de cabeza |
| `PrepQueue.kt` | Cola de preparación en segundo plano |
| `haptics/AudioEnvelope.kt`, `haptics/AudioMeter.kt` | Nivel del sonido por tramos y medidor en la salida de audio |
| `haptics/AutoZone.kt` | Ritmo de cada bloque y elección de la zona |
| `PlayerActivity` | Teclas, sesión multimedia, gestos, voz, sonido y avisos en pantalla |
| `StereoRenderer` | Sala oscura en el shader y giro de cabeza para el sonido |
