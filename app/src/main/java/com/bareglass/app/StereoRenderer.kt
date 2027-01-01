package com.bareglass.app

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Recibe los fotogramas del reproductor en una textura externa (OES) y dibuja la vista estéreo:
 * VR (dos ojos con corrección de lente), rojo/cian (anaglifo) o 2D (solo un ojo).
 */
class StereoRenderer(
    private val onSurfaceReady: (Surface) -> Unit,
    private val requestRender: () -> Unit
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    companion object {
        const val MODE_VR = 0
        const val MODE_ANAGLYPH = 1
        const val MODE_2D = 2
        /** Como VR, pero el fondo es la cámara trasera: la pantalla flota en tu habitación. */
        const val MODE_AR = 3
        fun stereo(mode: Int) = mode == MODE_VR || mode == MODE_AR

        /**
         * Paso de la vista (x derecha, y arriba de la pantalla apaisada) a la textura de la cámara, que llega
         * derecha para el móvil en vertical. [deg] = giro de la pantalla. Devuelve (a, b, c, d): n = (a·x + b·y, c·x + d·y).
         */
        fun camRotation(deg: Int): FloatArray = when (((deg % 360) + 360) % 360) {
            90 -> floatArrayOf(0f, 1f, -1f, 0f)
            180 -> floatArrayOf(-1f, 0f, 0f, -1f)
            270 -> floatArrayOf(0f, -1f, 1f, 0f)
            else -> floatArrayOf(1f, 0f, 0f, 1f)
        }

        private const val VS = """
attribute vec2 aPos;
varying vec2 vPos;
void main() {
  vPos = aPos;
  gl_Position = vec4(aPos, 0.0, 1.0);
}
"""
        private const val FS = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vPos;
uniform samplerExternalOES uTex;
uniform mat4 uTexMat;
uniform vec4 uRectA;
uniform vec4 uRectB;
uniform vec2 uFit;
uniform vec2 uShifts;
uniform vec2 uK;
uniform int uMode;

vec3 fetchSafe(vec4 r, vec2 p) {
  if (abs(p.x) > 1.0 || abs(p.y) > 1.0) {
    return vec3(0.0);
  }
  vec2 uv = vec2(p.x * 0.5 + 0.5, 0.5 - p.y * 0.5);
  uv = clamp(uv, 0.0, 1.0);
  vec2 vu = r.xy + uv * r.zw;
  vec2 t = (uTexMat * vec4(vu.x, 1.0 - vu.y, 0.0, 1.0)).xy;
  return texture2D(uTex, t).rgb;
}

void main() {
  vec2 q = vPos;
  float r2 = dot(q, q);
  q = q * (1.0 + uK.x * r2 + uK.y * r2 * r2);
  vec2 p = q / uFit;
  vec2 pa = vec2(p.x + uShifts.x, p.y);
  vec2 pb = vec2(p.x + uShifts.y, p.y);
  vec3 a = fetchSafe(uRectA, pa);
  if (uMode == 1) {
    vec3 b = fetchSafe(uRectB, pb);
    gl_FragColor = vec4(a.r, b.g, b.b, 1.0);
  } else {
    gl_FragColor = vec4(a, 1.0);
  }
}
"""
        // Fuerza de la corrección de lente para cada nivel (0 = apagada)
        val LENS_LEVELS = floatArrayOf(0f, 0.6f, 1f, 1.6f)

        // Pantalla de cine virtual fija en el espacio + menú de controles que se activa con la mirada.
        private const val FS_SCENE = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vPos;
uniform samplerExternalOES uTex;
uniform sampler2D uPanel;
uniform mat4 uTexMat;
uniform vec4 uRect;
uniform mat3 uRot;
uniform vec2 uTan;
uniform vec2 uK;
uniform vec2 uScr;
uniform vec2 uCyl;
uniform float uCurved;
uniform vec4 uPan;
uniform vec2 uMenu;
uniform float uShowMenu;
uniform vec2 uAspect;
uniform float uPointer;
uniform float uShift;
uniform float uRoom;
uniform vec2 uHalfH;
#ifdef PASSTHROUGH
uniform float uPass;
uniform samplerExternalOES uCam;
uniform mat4 uCamMat;
uniform vec2 uCamTan;
uniform vec4 uCamRot;
uniform float uOpacity;
uniform float uCamGain;
uniform float uKey;
uniform vec3 uKeyP;
#endif


vec3 video(vec2 p) {
  vec2 uv = vec2(p.x * 0.5 + 0.5, 0.5 - p.y * 0.5);
  uv = clamp(uv, 0.0, 1.0);
  vec2 vu = uRect.xy + uv * uRect.zw;
  vec2 t = (uTexMat * vec4(vu.x, 1.0 - vu.y, 0.0, 1.0)).xy;
  return texture2D(uTex, t).rgb;
}

#ifdef PASSTHROUGH
vec3 ycc(vec3 c) {
  float y = dot(c, vec3(0.299, 0.587, 0.114));
  return vec3(y, (c.b - y) * 0.565, (c.r - y) * 0.713);
}

// Color del fondo: media robusta de puntos del borde (arriba y laterales), donde suele estar el croma.
// Todos los píxeles leen los mismos puntos, así que sale casi gratis.
vec3 keyColor() {
  vec3 s0 = video(vec2(-0.93, 0.93)); vec3 s1 = video(vec2(0.93, 0.93)); vec3 s2 = video(vec2(0.0, 0.95));
  vec3 s3 = video(vec2(-0.95, 0.35)); vec3 s4 = video(vec2(0.95, 0.35)); vec3 s5 = video(vec2(-0.95, -0.35));
  vec3 s6 = video(vec2(0.95, -0.35));
  vec3 m = (s0 + s1 + s2 + s3 + s4 + s5 + s6) / 7.0;
  vec3 acc = vec3(0.0); float wt = 0.0; float w;
  w = exp(-dot(s0 - m, s0 - m) * 40.0); acc += s0 * w; wt += w;
  w = exp(-dot(s1 - m, s1 - m) * 40.0); acc += s1 * w; wt += w;
  w = exp(-dot(s2 - m, s2 - m) * 40.0); acc += s2 * w; wt += w;
  w = exp(-dot(s3 - m, s3 - m) * 40.0); acc += s3 * w; wt += w;
  w = exp(-dot(s4 - m, s4 - m) * 40.0); acc += s4 * w; wt += w;
  w = exp(-dot(s5 - m, s5 - m) * 40.0); acc += s5 * w; wt += w;
  w = exp(-dot(s6 - m, s6 - m) * 40.0); acc += s6 * w; wt += w;
  return acc / max(wt, 0.0001);
}
#endif

void main() {
  vec2 q = vPos;
  float r2 = dot(q, q);
  vec2 d = q * (1.0 + uK.x * r2 + uK.y * r2 * r2);
  vec3 ray = uRot * vec3(d * uTan, -1.0);
  vec3 col = vec3(0.015, 0.015, 0.03);
#ifdef PASSTHROUGH
  if (uPass > 0.5) {
    // Passthrough: la cámara va pegada a la cabeza, así que se proyecta con la dirección de la vista (sin girar).
    vec2 c = (d * uTan) / uCamTan;
    if (abs(c.x) <= 1.0 && abs(c.y) <= 1.0) {
      // La textura de la cámara llega derecha para el móvil en vertical: se gira según cómo esté puesto.
      vec2 n = vec2(uCamRot.x * c.x + uCamRot.y * c.y, uCamRot.z * c.x + uCamRot.w * c.y);
      vec2 cuv = n * 0.5 + 0.5;
      col = texture2D(uCam, (uCamMat * vec4(cuv, 0.0, 1.0)).xy).rgb * uCamGain;
    } else {
      col = vec3(0.0);
    }
  }
#endif
  {
    vec2 p = vec2(2.0);
    float yy = 0.0;
    bool front = false;
    if (uCurved > 0.5) {
      // pantalla cóncava: un trozo de cilindro alrededor de ti (cada punto está a la misma distancia).
      // Con zoom alto la pantalla se abre más y te envuelve (hasta rodearte por los lados).
      float th = atan(ray.x, -ray.z);
      yy = ray.y / max(length(ray.xz), 0.0001);
      p = vec2(th / uCyl.x, yy / uCyl.y);
      front = abs(th) < 2.9;
    } else if (ray.z < -0.0001) {
      yy = ray.y / (-ray.z);
      p = (ray.xy / (-ray.z)) / uScr;
      front = true;
    }
    if (abs(p.x) <= 1.0 && abs(p.y) <= 1.0) {
      vec3 v = video(vec2(p.x + uShift, p.y));
#ifdef PASSTHROUGH
      float a = uOpacity;
      if (uKey > 0.5) {
        // Fondo del vídeo (croma verde o gris liso) → se ve la cámara. uKeyP: tolerancia, suavizado, quitar reflejo.
        vec3 k = keyColor();
        vec3 kc = ycc(k);
        bool grey = uKey > 2.5 || (uKey < 1.5 && length(kc.yz) < 0.06);
        vec3 vc = ycc(v);
        float lumaW = grey ? 1.0 : 0.3;
        float dist = length(vec3((vc.x - kc.x) * lumaW, vc.y - kc.y, vc.z - kc.z));
        float tol = grey ? uKeyP.x * 0.6 : uKeyP.x;   // el gris se parece más a la piel: más estricto
        float m = smoothstep(tol, tol + uKeyP.y, dist);
        if (!grey) {
          // quita el reflejo del color del fondo en los bordes de la persona
          float kmax = max(max(k.r, k.g), k.b);
          if (k.g >= kmax - 0.001) v.g = mix(v.g, min(v.g, max(v.r, v.b)), uKeyP.z);
          else if (k.b >= kmax - 0.001) v.b = mix(v.b, min(v.b, max(v.r, v.g)), uKeyP.z);
        }
        a *= m;
      }
      col = mix(col, v, a);
#else
      col = v;
#endif
    } else if (uRoom > 0.5) {
      // Sala de cine a oscuras: la pantalla ilumina lo que la rodea, el suelo y se refleja en él.
      vec3 room = vec3(0.006, 0.005, 0.008);
      vec3 light = (video(vec2(-0.6, -0.3)) + video(vec2(0.0, 0.1)) + video(vec2(0.6, -0.3))) / 3.0;
      float up = ray.y / max(length(ray), 0.0001);
      room += light * 0.035 * max(0.0, 1.0 - abs(up));
      if (front) {
        // halo: el color del borde más cercano de la pantalla, que se apaga al alejarse
        float dd = length(max(abs(p) - 1.0, 0.0));
        room += video(clamp(vec2(p.x + uShift, p.y), -1.0, 1.0)) * exp(-dd * 5.0) * 0.35;
        float fy = -uHalfH.x;                       // el suelo queda justo debajo de la pantalla
        if (yy < fy) {
          float far = fy - yy;
          // el suelo brilla con la luz de la pantalla
          room += light * 0.22 * exp(-far * 2.2) * (1.0 - smoothstep(0.9, 1.8, abs(p.x)));
          // y la refleja como un suelo pulido: imagen de la pantalla, invertida por debajo
          vec2 pr = vec2(p.x, (2.0 * fy - yy) / uHalfH.y);
          if (abs(pr.x) <= 1.0 && abs(pr.y) <= 1.0) room += video(vec2(pr.x + uShift, pr.y)) * 0.20 * exp(-far * 3.0);
        }
      }
      col = room;
    }
  }
  if (uShowMenu > 0.5) {
    // el menú vive en un marco que solo gira en horizontal hasta donde estabas mirando al bajar la vista
    vec3 rm = vec3(ray.x * uMenu.x + ray.z * uMenu.y, ray.y, -ray.x * uMenu.y + ray.z * uMenu.x);
    if (rm.z < -0.0001) {
      vec2 s2 = rm.xy / (-rm.z);
      vec2 pp = (s2 - uPan.xy) / uPan.zw;
      if (abs(pp.x) <= 1.0 && abs(pp.y) <= 1.0) {
        vec4 c = texture2D(uPanel, vec2(pp.x * 0.5 + 0.5, 0.5 - pp.y * 0.5));
        col = c.rgb + (1.0 - c.a) * col;
      }
    }
  }
  if (uPointer > 0.5) {
    float rr = length(vPos * uAspect);
    if (rr < 0.012) {
      col = vec3(0.13, 0.83, 0.93);
    } else if (rr < 0.018) {
      col = vec3(1.0);
    }
  }
  gl_FragColor = vec4(col, 1.0);
}
"""
        // Geometría de la escena (en unidades de tangente a distancia 1)
        private const val SCREEN_HALF_W = 1.05f
        private const val CURVE_HALF_ANGLE = 0.90f // medio ángulo de la pantalla curva, en radianes (~52°)
        private const val TAN_V = 0.95f
        private val PANEL = floatArrayOf(0f, -0.80f, 0.62f, 0.155f) // cx, cy, medio ancho, medio alto
        private const val DWELL_NS = 1_200_000_000L
        private const val MENU_NS = 900_000_000L
        private const val SEEK_NS = 800_000_000L
        private const val MENU_IDLE_NS = 5_000_000_000L
    }

    @Volatile var viewMode: Int = MODE_VR
    @Volatile var layout: Layout = Layout.MONO
    @Volatile var swapEyes: Boolean = false
    @Volatile var separation: Float = 0f
    @Volatile var zoom: Float = 1f
    @Volatile var lensLevel: Int = 2
    @Volatile var videoWidth: Int = 0
    @Volatile var videoHeight: Int = 0

    // --- seguimiento de cabeza y controles por mirada (modo VR)
    @Volatile var headTracker: HeadTracker? = null
    @Volatile var playing: Boolean = true
    @Volatile var posMs: Long = 0L
    @Volatile var durMs: Long = 0L
    @Volatile var recenterRequested: Boolean = true
    /** Pantalla cóncava (cilindro alrededor del espectador) en lugar de plana. */
    @Volatile var curved: Boolean = true
    /** Estira la pantalla en vertical (1 = proporción original del video) para que llene más el campo de visión. */
    @Volatile var heightScale: Float = 1.35f
    /** Se llama (desde el hilo de dibujo) cuando una mirada fija activa un control: (botón, fracción 0..1 si es la barra). */
    @Volatile var onGaze: ((Int, Float) -> Unit)? = null

    private val panel = GazePanel()
    /** Sala de cine a oscuras alrededor de la pantalla (solo en VR con seguimiento de cabeza). */
    @Volatile var room: Boolean = false
    /** Cuánto has girado la cabeza desde el centro (radianes, positivo = derecha). Lo usa el sonido que gira. */
    @Volatile var headYaw: Float = 0f
    // --- Passthrough AR
    /** Se llama (hilo de dibujo) cuando está lista la textura a la que debe mandar la cámara. */
    @Volatile var onCameraTexture: ((SurfaceTexture) -> Unit)? = null
    /** Campo de visión de la cámara (tangentes del medio ángulo) y si va girada 180°. */
    @Volatile var camTanX = 0.7f
    @Volatile var camTanY = 0.52f
    /** Giro de la pantalla (0/90/180/270) y giro extra de 180° elegido a mano. */
    @Volatile var displayRotation = 90
    @Volatile var camFlip = false
    /** Quitar el fondo del vídeo en AR: 0 no, 1 automático, 2 verde, 3 gris; tolerancia, suavizado, quitar reflejo. */
    @Volatile var keyMode = 1
    @Volatile var keyTol = 0.18f
    @Volatile var keySoft = 0.08f
    @Volatile var keySpill = 0.6f
    /** Tamaño del mundo real (1 = escala real), opacidad de la pantalla y brillo de la cámara. */
    @Volatile var worldScale = 1f
    @Volatile var screenOpacity = 1f
    @Volatile var camGain = 1f
    /** Fotogramas de cámara recibidos (diagnóstico y pruebas). */
    @Volatile var camFrames = 0L; private set
    private var camTexId = 0
    private var camTexture: SurfaceTexture? = null
    private val camFrame = AtomicBoolean(false)
    private val camMatrix = FloatArray(16)
    private var sPass = 0
    private var sCam = 0
    private var sCamMat = 0
    private var sCamTan = 0
    private var sCamRot = 0
    private var sKey = 0
    private var sKeyP = 0
    private var sOpacity = 0
    private var sCamGain = 0

    /** Botón de vibración del menú VR: 0 = no se usa, 1 = apagada, 2 = encendida. */
    @Volatile var hapticState: Int = 0
    private var drawnHaptic = 0
    private var sceneProgram = 0
    private var sAPos = 0
    private var sTex = 0
    private var sPanel = 0
    private var sTexMat = 0
    private var sRect = 0
    private var sRot = 0
    private var sTan = 0
    private var sK = 0
    private var sScr = 0
    private var sCyl = 0
    private var sCurved = 0
    private var sPan = 0
    private var sMenu = 0
    private var sShowMenu = 0
    private var sAspect = 0
    private var sPointer = 0
    private var sShift = 0
    private var sRoom = 0
    private var sHalfH = 0
    private var panelTex = 0
    private val rawM = FloatArray(16)
    private val rot = FloatArray(9)
    private var yaw0 = 0f
    private var hoverId = GazePanel.NONE
    private var hoverU = 0f
    private var hoverStart = 0L
    private var armed = true
    private var lastActivation = 0L
    private var dwellFrac = 0f
    private var drawnHover = -1
    private var drawnPlaying = false
    private var drawnPosSec = -1L
    private var drawnU = -100f
    private var drawnOpen = false
    private var drawnDwell = 0f
    private var lastDrawNs = 0L
    private var menuOpen = false
    private var menuActivity = 0L
    private var menuYaw = 0f
    private var menuVisible = false

    private var program = 0
    private var texId = 0
    private var aPos = 0
    private var uTexMat = 0
    private var uRectA = 0
    private var uRectB = 0
    private var uFit = 0
    private var uShifts = 0
    private var uK = 0
    private var uMode = 0
    private var uTex = 0

    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private val frameAvailable = AtomicBoolean(false)
    private val texMatrix = FloatArray(16)
    private var viewW = 1
    private var viewH = 1

    private val quad: FloatBuffer =
        ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    init {
        Matrix.setIdentityM(texMatrix, 0)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = buildProgram()
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        uTexMat = GLES20.glGetUniformLocation(program, "uTexMat")
        uRectA = GLES20.glGetUniformLocation(program, "uRectA")
        uRectB = GLES20.glGetUniformLocation(program, "uRectB")
        uFit = GLES20.glGetUniformLocation(program, "uFit")
        uShifts = GLES20.glGetUniformLocation(program, "uShifts")
        uK = GLES20.glGetUniformLocation(program, "uK")
        uMode = GLES20.glGetUniformLocation(program, "uMode")
        uTex = GLES20.glGetUniformLocation(program, "uTex")

        // Dos versiones de la escena: VR (ligera) y AR (con la cámara y el recorte del fondo).
        sceneProgram = buildProgram(FS_SCENE)
        arProgram = buildProgram(FS_SCENE.replaceFirst("precision highp float;", "#define PASSTHROUGH 1\nprecision highp float;"))
        vrProgram = sceneProgram
        boundScene = -1
        bindScene(vrProgram)
        initPanelAndVideo()
    }

    private var vrProgram = 0
    private var arProgram = 0
    private var boundScene = -1

    /** Lee las posiciones de los parámetros del programa de escena que se va a usar (solo al cambiar de modo). */
    private fun bindScene(prog: Int) {
        if (prog == boundScene) return
        boundScene = prog
        sceneProgram = prog
        sAPos = GLES20.glGetAttribLocation(sceneProgram, "aPos")
        sTex = GLES20.glGetUniformLocation(sceneProgram, "uTex")
        sPanel = GLES20.glGetUniformLocation(sceneProgram, "uPanel")
        sTexMat = GLES20.glGetUniformLocation(sceneProgram, "uTexMat")
        sRect = GLES20.glGetUniformLocation(sceneProgram, "uRect")
        sRot = GLES20.glGetUniformLocation(sceneProgram, "uRot")
        sTan = GLES20.glGetUniformLocation(sceneProgram, "uTan")
        sK = GLES20.glGetUniformLocation(sceneProgram, "uK")
        sScr = GLES20.glGetUniformLocation(sceneProgram, "uScr")
        sCyl = GLES20.glGetUniformLocation(sceneProgram, "uCyl")
        sCurved = GLES20.glGetUniformLocation(sceneProgram, "uCurved")
        sPan = GLES20.glGetUniformLocation(sceneProgram, "uPan")
        sMenu = GLES20.glGetUniformLocation(sceneProgram, "uMenu")
        sShowMenu = GLES20.glGetUniformLocation(sceneProgram, "uShowMenu")
        sAspect = GLES20.glGetUniformLocation(sceneProgram, "uAspect")
        sPointer = GLES20.glGetUniformLocation(sceneProgram, "uPointer")
        sShift = GLES20.glGetUniformLocation(sceneProgram, "uShift")
        sRoom = GLES20.glGetUniformLocation(sceneProgram, "uRoom")
        sHalfH = GLES20.glGetUniformLocation(sceneProgram, "uHalfH")
        sPass = GLES20.glGetUniformLocation(sceneProgram, "uPass")
        sCam = GLES20.glGetUniformLocation(sceneProgram, "uCam")
        sCamMat = GLES20.glGetUniformLocation(sceneProgram, "uCamMat")
        sCamTan = GLES20.glGetUniformLocation(sceneProgram, "uCamTan")
        sCamRot = GLES20.glGetUniformLocation(sceneProgram, "uCamRot")
        sKey = GLES20.glGetUniformLocation(sceneProgram, "uKey")
        sKeyP = GLES20.glGetUniformLocation(sceneProgram, "uKeyP")
        sOpacity = GLES20.glGetUniformLocation(sceneProgram, "uOpacity")
        sCamGain = GLES20.glGetUniformLocation(sceneProgram, "uCamGain")
    }

    private fun initPanelAndVideo() {

        val pt = IntArray(1)
        GLES20.glGenTextures(1, pt, 0)
        panelTex = pt[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, panelTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        drawnHover = -1 // fuerza a volver a subir el panel

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        texId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        surface?.release()
        surfaceTexture?.release()
        val st = SurfaceTexture(texId)
        st.setOnFrameAvailableListener(this)
        surfaceTexture = st
        val s = Surface(st)
        surface = s
        frameAvailable.set(false)
        onSurfaceReady(s)

        // Textura para la cámara (solo se usa en Passthrough AR).
        val ct = IntArray(1)
        GLES20.glGenTextures(1, ct, 0)
        camTexId = ct[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTexId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        camTexture?.release()
        Matrix.setIdentityM(camMatrix, 0)
        val cst = SurfaceTexture(camTexId)
        cst.setOnFrameAvailableListener { camFrame.set(true); requestRender() }
        camTexture = cst
        onCameraTexture?.invoke(cst)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = if (width > 0) width else 1
        viewH = if (height > 0) height else 1
    }

    override fun onFrameAvailable(st: SurfaceTexture?) {
        frameAvailable.set(true)
        requestRender()
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture
        if (st != null && frameAvailable.getAndSet(false)) {
            try {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
            } catch (e: Exception) {
                // se ignora: se reintenta con el siguiente fotograma
            }
        }
        val ct = camTexture
        if (ct != null && camFrame.getAndSet(false)) {
            try { ct.updateTexImage(); ct.getTransformMatrix(camMatrix); camFrames++ } catch (e: Exception) { }
        }
        GLES20.glViewport(0, 0, viewW, viewH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (program == 0 || videoWidth <= 0 || videoHeight <= 0) return

        val tracker = headTracker
        if (stereo(viewMode) && tracker != null && tracker.ready && sceneProgram != 0) {
            drawScene(tracker)
            return
        }

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniformMatrix4fv(uTexMat, 1, false, texMatrix, 0)

        val sep = separation
        val lensK = LENS_LEVELS[lensLevel.coerceIn(0, LENS_LEVELS.size - 1)]
        val leftIdx = if (swapEyes) 1 else 0
        val rightIdx = if (swapEyes) 0 else 1
        val lay = layout

        when (viewMode) {
            MODE_VR, MODE_AR -> {
                val half = viewW / 2
                drawEye(0, 0, half, viewH, rect(lay, leftIdx), rect(lay, leftIdx), sep, sep, 0, lensK)
                drawEye(half, 0, viewW - half, viewH, rect(lay, rightIdx), rect(lay, rightIdx), -sep, -sep, 0, lensK)
            }
            MODE_ANAGLYPH ->
                drawEye(0, 0, viewW, viewH, rect(lay, leftIdx), rect(lay, rightIdx), sep, -sep, 1, 0f)
            else ->
                drawEye(0, 0, viewW, viewH, rect(lay, leftIdx), rect(lay, leftIdx), 0f, 0f, 0, 0f)
        }
    }

    // ------------------------------------------------------------------ escena VR con seguimiento de cabeza

    private fun drawScene(tracker: HeadTracker) {
        if (!tracker.copyMatrix(rawM)) return

        // Recentrar: la dirección en la que miras ahora pasa a ser "el frente" de la pantalla.
        if (recenterRequested) {
            val fx = -rawM[2]
            val fy = -rawM[6]
            if (Math.hypot(fx.toDouble(), fy.toDouble()) > 0.2) {
                yaw0 = Math.atan2(fx.toDouble(), fy.toDouble()).toFloat()
                recenterRequested = false
                menuOpen = false // el menú está en el marco anterior; se cierra al centrar
            }
        }

        run {
            val fx = -rawM[2]; val fy = -rawM[6]
            if (Math.hypot(fx.toDouble(), fy.toDouble()) > 0.2) {
                var d = Math.atan2(fx.toDouble(), fy.toDouble()) - yaw0
                while (d > Math.PI) d -= 2 * Math.PI
                while (d < -Math.PI) d += 2 * Math.PI
                headYaw = d.toFloat()
            }
        }

        // rot = Ry(yaw0) * G * M  (guardada por columnas para OpenGL). G: este/norte/arriba -> x/y/-z.
        val c = Math.cos(yaw0.toDouble()).toFloat()
        val s = Math.sin(yaw0.toDouble()).toFloat()
        for (col in 0 until 3) {
            val wx = rawM[col]
            val wy = rawM[4 + col]
            val wz = rawM[8 + col]
            val gx = wx
            val gy = wz
            val gz = -wy
            rot[col * 3] = gx * c + gz * s
            rot[col * 3 + 1] = gy
            rot[col * 3 + 2] = -gx * s + gz * c
        }

        updateGaze()

        bindScene(if (viewMode == MODE_AR && arProgram != 0) arProgram else vrProgram)
        GLES20.glViewport(0, 0, viewW, viewH)
        GLES20.glUseProgram(sceneProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(sTex, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, panelTex)
        GLES20.glUniform1i(sPanel, 1)
        GLES20.glUniformMatrix4fv(sTexMat, 1, false, texMatrix, 0)
        GLES20.glUniformMatrix3fv(sRot, 1, false, rot, 0)

        val lay = layout
        val ea = StereoDetect.eyeAspect(lay, videoWidth, videoHeight)
        val z = zoom
        val hw = SCREEN_HALF_W * z
        val hh = hw / ea * heightScale
        val half = viewW / 2
        val lensK = LENS_LEVELS[lensLevel.coerceIn(0, LENS_LEVELS.size - 1)]
        val leftIdx = if (swapEyes) 1 else 0
        val rightIdx = if (swapEyes) 0 else 1

        GLES20.glUniform2f(sScr, hw, hh)
        val thMax = (CURVE_HALF_ANGLE * z).coerceAtMost(2.4f)
        GLES20.glUniform2f(sCyl, thMax, thMax / ea * heightScale)
        GLES20.glUniform1f(sCurved, if (curved) 1f else 0f)
        val screenH = if (curved) thMax / ea * heightScale else hh
        val ar = viewMode == MODE_AR
        GLES20.glUniform1f(sRoom, if (room && !ar) 1f else 0f)
        GLES20.glUniform1f(sPass, if (ar && camFrames > 0) 1f else 0f)
        GLES20.glUniform1f(sOpacity, if (ar) screenOpacity.coerceIn(0.2f, 1f) else 1f)
        GLES20.glUniform1f(sCamGain, camGain)
        val ws = worldScale.coerceIn(0.5f, 2f)
        GLES20.glUniform2f(sCamTan, camTanX / ws, camTanY / ws)   // mundo más grande = la cámara ocupa más
        val cr = camRotation(displayRotation + if (camFlip) 180 else 0)
        GLES20.glUniform4f(sCamRot, cr[0], cr[1], cr[2], cr[3])
        GLES20.glUniform1f(sKey, if (ar) keyMode.toFloat() else 0f)
        GLES20.glUniform3f(sKeyP, keyTol, keySoft, keySpill)
        GLES20.glUniformMatrix4fv(sCamMat, 1, false, camMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTexId)
        GLES20.glUniform1i(sCam, 2)
        GLES20.glUniform2f(sHalfH, screenH + 0.12f, screenH)
        GLES20.glUniform4f(sPan, PANEL[0], PANEL[1], PANEL[2], PANEL[3])
        GLES20.glUniform2f(sMenu, Math.cos(menuYaw.toDouble()).toFloat(), Math.sin(menuYaw.toDouble()).toFloat())
        GLES20.glUniform1f(sShowMenu, if (menuVisible) 1f else 0f)
        GLES20.glUniform1f(sPointer, if (menuOpen) 1f else 0f)
        GLES20.glUniform2f(sK, 0.12f * lensK, 0.06f * lensK)

        for (eye in 0..1) {
            val x = if (eye == 0) 0 else half
            val w = if (eye == 0) half else viewW - half
            val r = rect(lay, if (eye == 0) leftIdx else rightIdx)
            val va = w.toFloat() / viewH.toFloat()
            GLES20.glViewport(x, 0, w, viewH)
            GLES20.glUniform4f(sRect, r[0], r[1], r[2], r[3])
            GLES20.glUniform2f(sTan, TAN_V * va, TAN_V)
            GLES20.glUniform2f(sAspect, va, 1f)
            GLES20.glUniform1f(sShift, if (eye == 0) separation else -separation)
            GLES20.glEnableVertexAttribArray(sAPos)
            quad.position(0)
            GLES20.glVertexAttribPointer(sAPos, 2, GLES20.GL_FLOAT, false, 8, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    /** Calcula qué control está mirando el usuario, lleva la cuenta de la mirada fija y sube el menú a la GPU. */
    private fun updateGaze() {
        // rayo del centro de la vista en el espacio de la escena = A * (0, 0, -1)
        val rx = -rot[6]
        val ry = -rot[7]
        val rz = -rot[8]
        var hit = GazePanel.NONE
        var u = 0f

        // El menú aparece al bajar la vista, justo debajo de hacia donde mirabas (no depende de dónde esté el video).
        if (ry > -0.25f && !menuOpen) {
            menuYaw = Math.atan2(rx.toDouble(), (-rz).toDouble()).toFloat()
        }
        menuVisible = menuOpen || ry < -0.30f
        val cs = Math.cos(menuYaw.toDouble()).toFloat()
        val sn = Math.sin(menuYaw.toDouble()).toFloat()
        val mx = rx * cs + rz * sn
        val mz = -rx * sn + rz * cs
        if (menuVisible && mz < -0.0001f) {
            val sx = mx / -mz
            val sy = ry / -mz
            val px = (sx - PANEL[0]) / PANEL[2]
            val py = (sy - PANEL[1]) / PANEL[3]
            if (Math.abs(px) <= 1f && Math.abs(py) <= 1f) {
                u = (px * 0.5f + 0.5f) * GazePanel.W
                val v = (0.5f - py * 0.5f) * GazePanel.H
                hit = panel.hit(u, v, menuOpen)
            }
        }

        val now = System.nanoTime()
        if (hit != hoverId) {
            hoverId = hit
            hoverStart = now
            armed = true
            dwellFrac = 0f
        }
        hoverU = u
        if (hit != GazePanel.NONE) menuActivity = now

        if (hit == GazePanel.NONE) {
            dwellFrac = 0f
        } else if (!armed) {
            dwellFrac = 0f
        } else {
            val need = when (hit) {
                GazePanel.SEEK -> SEEK_NS
                GazePanel.MENU -> MENU_NS
                else -> DWELL_NS
            }
            val since = now - maxOf(hoverStart, lastActivation)
            dwellFrac = (since.toFloat() / need.toFloat()).coerceIn(0f, 1f)
            if (since >= need) {
                lastActivation = now
                dwellFrac = 0f
                // -10 s / +10 s se repiten mientras sigas mirándolos; el resto exige apartar la vista
                armed = hit == GazePanel.BACK || hit == GazePanel.FWD
                when (hit) {
                    GazePanel.MENU -> {
                        menuOpen = true
                        menuActivity = now
                    }
                    GazePanel.CLOSE -> menuOpen = false
                    else -> {
                        val frac = if (hit == GazePanel.SEEK) panel.seekFraction(u) else 0f
                        onGaze?.invoke(hit, frac)
                    }
                }
            }
        }

        // El menú se cierra solo tras 5 s sin mirarlo
        if (menuOpen && now - menuActivity > MENU_IDLE_NS) {
            menuOpen = false
            hoverId = GazePanel.NONE
            dwellFrac = 0f
        }

        // Volver a dibujar el menú solo cuando algo cambia (con un máximo de ~20 por segundo para el progreso)
        val posSec = posMs / 1000L
        val p = playing
        var changed = hoverId != drawnHover || p != drawnPlaying || posSec != drawnPosSec || menuOpen != drawnOpen || hapticState != drawnHaptic
        if (!changed && now - lastDrawNs > 50_000_000L) {
            if (Math.abs(dwellFrac - drawnDwell) > 0.01f) changed = true
            if (hoverId == GazePanel.SEEK && Math.abs(hoverU - drawnU) > 6f) changed = true
        }
        if (changed) {
            panel.haptic = hapticState
            drawnHaptic = panel.haptic
            panel.draw(menuOpen, hoverId, hoverU, dwellFrac, p, posMs, durMs)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, panelTex)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, panel.bitmap, 0)
            drawnHover = hoverId
            drawnPlaying = p
            drawnPosSec = posSec
            drawnU = hoverU
            drawnOpen = menuOpen
            drawnDwell = dwellFrac
            lastDrawNs = now
        }
    }

    private fun drawEye(
        x: Int, y: Int, w: Int, h: Int,
        a: FloatArray, b: FloatArray,
        shiftA: Float, shiftB: Float, mode: Int, lensK: Float
    ) {
        GLES20.glViewport(x, y, w, h)
        val ea = StereoDetect.eyeAspect(layout, videoWidth, videoHeight)
        val va = w.toFloat() / h.toFloat()
        var fx: Float
        var fy: Float
        if (ea > va) {
            fx = 1f
            fy = va / ea
        } else {
            fx = ea / va
            fy = 1f
        }
        fx *= zoom
        fy *= zoom
        GLES20.glUniform4f(uRectA, a[0], a[1], a[2], a[3])
        GLES20.glUniform4f(uRectB, b[0], b[1], b[2], b[3])
        GLES20.glUniform2f(uFit, fx, fy)
        GLES20.glUniform2f(uShifts, shiftA, shiftB)
        GLES20.glUniform2f(uK, 0.12f * lensK, 0.06f * lensK)
        GLES20.glUniform1i(uMode, mode)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 8, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Zona del video (x, y, ancho, alto; origen arriba-izquierda, 0..1) que corresponde a un ojo. */
    private fun rect(l: Layout, eye: Int): FloatArray = when (l) {
        Layout.LR_FULL, Layout.LR_HALF ->
            if (eye == 0) floatArrayOf(0f, 0f, 0.5f, 1f) else floatArrayOf(0.5f, 0f, 0.5f, 1f)
        Layout.TB ->
            if (eye == 0) floatArrayOf(0f, 0f, 1f, 0.5f) else floatArrayOf(0f, 0.5f, 1f, 0.5f)
        else -> floatArrayOf(0f, 0f, 1f, 1f)
    }

    fun release() {
        surface?.release()
        surfaceTexture?.release()
        surface = null
        surfaceTexture = null
        camTexture?.release()
        camTexture = null
    }

    private fun buildProgram(fragment: String = FS): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, VS)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(p)
            GLES20.glDeleteProgram(p)
            throw RuntimeException("No se pudo enlazar el shader: $log")
        }
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(s)
            GLES20.glDeleteShader(s)
            throw RuntimeException("No se pudo compilar el shader: $log")
        }
        return s
    }
}
