# Separa para Android

App básica para separar la **voz** y el **instrumental** de una canción
directamente en el teléfono. Android 10 o superior.

- Elige una canción (MP3, M4A, WAV, FLAC, OGG… o un video) y toca **Separar**.
- Obtienes dos pistas WAV en la carpeta **Música/Separa**: `… - voz.wav` y `… - instrumental.wav`.
- Puedes escucharlas y compartirlas desde la app.
- Sin cuentas ni límites. Solo necesita internet la primera vez, para descargar el modelo de IA (64 MB).

Modelo: **UVR-MDX-NET Inst HQ 3** (Ultimate Vocal Remover), ejecutado con **ONNX Runtime**.

---

## Cómo obtener el APK (sin instalar nada en tu computadora)

GitHub compila la app gratis en sus servidores.

1. Crea una cuenta en https://github.com (si no tienes).
2. Arriba a la derecha: **+ → New repository**. Ponle de nombre `separa` y toca **Create repository**.
3. En la página del repositorio vacío, toca **uploading an existing file**.
4. Abre esta carpeta (`separa-android`), selecciona **todo su contenido** y arrástralo a la página.
   Incluye la carpeta `.github` (en Mac está oculta: presiona `Cmd + Shift + .` para verla).
   Toca **Commit changes**.
5. Ve a la pestaña **Actions**. Verás "Compilar APK" en proceso (tarda de 5 a 10 minutos).
6. Cuando tenga la palomita verde, entra a esa ejecución y, abajo en **Artifacts**,
   descarga **Separa-APK**. Es un .zip con `Separa.apk` adentro.
7. Pasa `Separa.apk` a tu teléfono (por cable, Drive, WhatsApp a ti mismo…), ábrelo y
   permite "instalar apps de origen desconocido" cuando Android lo pida.

> Si en Actions no aparece nada, es que la carpeta `.github` no se subió. En el repositorio:
> **Add file → Create new file**, nombre `.github/workflows/compilar-apk.yml`, pega el contenido
> de ese archivo de esta carpeta y toca **Commit changes**.

**Alternativa con Android Studio:** abre la carpeta `separa-android` y usa
**Build → Build App Bundle(s) / APK(s) → Build APK(s)**.

## Primer uso en el teléfono

1. Toca **Descargar modelo** (una sola vez, 64 MB; mejor con Wi-Fi).
   Si la descarga falla, baja el archivo `UVR-MDX-NET-Inst_HQ_3.onnx` desde
   https://github.com/TRvlvr/model_repo/releases/tag/all_public_uvr_models
   y cárgalo con "¿Ya tienes el archivo .onnx?". La app verifica que sea el archivo correcto.
2. **Elegir canción o video** → **Separar voz e instrumental**.
3. Deja la app abierta (la pantalla no se apaga mientras trabaja). Según el teléfono,
   tarda varios minutos por canción.

## Qué incluye y qué no (versión básica)

Incluye: separar voz e instrumental, progreso, cancelar, escuchar, compartir y guardar en Música.

No incluye (se puede agregar después): 4 pistas, MP3, mezclador de volúmenes,
historial y procesar con la app cerrada.

## Estructura

```
app/src/main/java/com/separa/app/
  Fft.java            FFT de 6144 puntos (radix 3 × 2048)
  MdxSeparator.java   STFT, trozos con traslape y reconstrucción, como UVR
  Modelo.kt           descarga y verificación del modelo, ejecución con ONNX Runtime
  Audio.kt            decodificar cualquier audio a 44.1 kHz, escribir WAV, guardar en Música
  MainViewModel.kt    el proceso en segundo plano
  MainActivity.kt     la pantalla
.github/workflows/compilar-apk.yml   compila el APK en GitHub
```

Las pistas de canciones con derechos de autor son para uso personal; para publicarlas
necesitas permiso de quien tiene los derechos.
